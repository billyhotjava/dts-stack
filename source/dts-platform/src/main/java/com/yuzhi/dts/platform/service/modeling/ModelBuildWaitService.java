package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Group;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Wait;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityException;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Blocker;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Preview;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.PreviewCommand;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateBuildService.BuildAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateBuildService.BuildCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.ScopeEntryCommand;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Stage 5 trial runs that wait for ODS data.
 *
 * <p>A build request records every selected model as waiting. This job starts one trial build for the models whose
 * ODS tables all have data, as the user who asked and only for the model revision they asked for; the others keep
 * waiting and show which ODS table they wait for. A wait ends when its trial build starts, when the model changes,
 * when the user cancels it, or when the build cannot start for a reason only the user can fix.
 */
@Service
public class ModelBuildWaitService {

    private static final Logger LOG = LoggerFactory.getLogger(ModelBuildWaitService.class);
    static final String REASON = "ODS 数据就绪后自动试算";
    static final String WAITING_CODE = "ODS_UPSTREAM_DATA_NOT_READY";
    static final int MAX_ATTEMPTS = 20;
    /** Failures that a later attempt can pass without anyone changing the model. */
    private static final Set<String> TEMPORARY_CODES = Set.of(
        WAITING_CODE,
        "ODS_SCHEMA_INSPECTION_UNAVAILABLE",
        "MODELING_IDENTITY_UNAVAILABLE"
    );
    private static final Set<String> STRUCTURE_RUNNING = Set.of("DRAFT", "BUILDING");

    public enum Outcome {
        NOTHING_WAITING,
        STRUCTURE_RUNNING,
        STILL_WAITING,
        STARTED,
        DROPPED,
    }

    public record AdvanceResult(Outcome outcome, List<UUID> startedCandidates) {}

    public record WaitView(
        UUID modelSpecId,
        String status,
        List<String> waitingFor,
        UUID candidateId,
        String outcomeCode,
        String outcomeMessage,
        Instant updatedAt
    ) {}

    private final ModelBuildWaitRepository waits;
    private final ModelImplementationDependencyService dependencies;
    private final ModelReleaseCandidateApplicationService candidates;
    private final ModelReleaseCandidateRepository repository;
    private final ModelReleaseCandidateBuildService builds;
    private final ModelingExecutionAuthorization authorization;
    private Group cursor;
    /** Plans whose user just asked to build; the next ticks look at them before the round-robin. */
    private final java.util.Queue<Group> urgent = new java.util.concurrent.ConcurrentLinkedQueue<>();

    public ModelBuildWaitService(
        ModelBuildWaitRepository waits,
        ModelImplementationDependencyService dependencies,
        ModelReleaseCandidateApplicationService candidates,
        ModelReleaseCandidateRepository repository,
        ModelReleaseCandidateBuildService builds,
        ModelingExecutionAuthorization authorization
    ) {
        this.waits = waits;
        this.dependencies = dependencies;
        this.candidates = candidates;
        this.repository = repository;
        this.builds = builds;
        this.authorization = authorization;
    }

    public List<WaitView> list(String tenantId, String actorId, UUID planId, String environment) {
        candidates.requireMaintainer(tenantId, actorId, planId);
        return waits.latest(tenantId, planId, requiredEnvironment(environment)).stream().map(ModelBuildWaitService::view).toList();
    }

    public int cancel(String tenantId, String actorId, UUID planId, String environment, List<UUID> modelSpecIds) {
        candidates.requireMaintainer(tenantId, actorId, planId);
        List<UUID> models = modelSpecIds == null ? List.of() : modelSpecIds.stream().filter(Objects::nonNull).distinct().toList();
        if (models.isEmpty()) throw invalid("modelSpecIds are required");
        int cancelled = waits.cancel(tenantId, planId, requiredEnvironment(environment), models, actorId);
        LOG.info("event=model_build_wait_cancelled plan={} models={} cancelled={}", planId, models.size(), cancelled);
        return cancelled;
    }

    /** Looks at this plan on the next tick instead of waiting for its round-robin turn. */
    public void prioritize(String tenantId, UUID planId, String environment) {
        Group group = new Group(tenantId, planId, environment);
        if (!urgent.contains(group)) urgent.add(group);
    }

    /** One plan per tick, round-robin, so one plan that cannot start never holds up the others. */
    @Scheduled(
        fixedDelayString = "${dts.modeling.build-wait-delay-ms:15000}",
        initialDelayString = "${dts.modeling.build-wait-initial-delay-ms:45000}"
    )
    public synchronized void reconcile() {
        Group first = urgent.poll();
        if (first != null) {
            try {
                advance(first);
            } catch (RuntimeException failure) {
                LOG.warn("event=model_build_wait_deferred plan={} environment={} reason={}", first.planId(),
                    first.environment(), failure.getClass().getSimpleName(), failure);
            }
            return;
        }
        var next = waits.nextGroup(cursor);
        if (next.isEmpty()) {
            cursor = null;
            return;
        }
        cursor = next.get();
        try {
            advance(cursor);
        } catch (RuntimeException failure) {
            LOG.warn("event=model_build_wait_deferred plan={} environment={} reason={}", cursor.planId(),
                cursor.environment(), failure.getClass().getSimpleName(), failure);
        }
    }

    AdvanceResult advance(Group group) {
        List<Wait> rows = waits.waiting(group);
        if (rows.isEmpty()) return new AdvanceResult(Outcome.NOTHING_WAITING, List.of());

        // The trial waits for the tables to exist; a failed structure build needs the user first.
        List<Wait> live = new ArrayList<>();
        Map<UUID, String> structures = new HashMap<>();
        for (Wait row : rows) {
            if (row.structureCandidateId() == null) {
                live.add(row);
                continue;
            }
            String status = structures.computeIfAbsent(row.structureCandidateId(),
                id -> Objects.toString(waits.structureStatus(group.tenantId(), id), ""));
            if (STRUCTURE_RUNNING.contains(status)) return new AdvanceResult(Outcome.STRUCTURE_RUNNING, List.of());
            if ("STRUCTURE_FAILED".equals(status)) {
                waits.markDropped(List.of(row.id()), "MODEL_STRUCTURE_BUILD_FAILED", "建表失败，请处理后重新构建");
            } else {
                live.add(row);
            }
        }

        // Rows of one requester and strategy start together; others follow in the same tick.
        Map<String, List<Wait>> byRequest = new TreeMap<>();
        for (Wait row : live) byRequest.computeIfAbsent(row.requestedBy() + "\u0000" + row.strategy(), key -> new ArrayList<>()).add(row);
        List<UUID> started = new ArrayList<>();
        boolean dropped = live.size() < rows.size();
        for (List<Wait> request : byRequest.values()) {
            Outcome outcome = advanceRequest(group, request, started);
            dropped |= outcome == Outcome.DROPPED;
        }
        if (!started.isEmpty()) return new AdvanceResult(Outcome.STARTED, List.copyOf(started));
        return new AdvanceResult(dropped ? Outcome.DROPPED : Outcome.STILL_WAITING, List.of());
    }

    private Outcome advanceRequest(Group group, List<Wait> rows, List<UUID> started) {
        String actor = rows.getFirst().requestedBy();
        Strategy strategy = Strategy.valueOf(rows.getFirst().strategy());
        List<Wait> involved = rows;
        try (var identity = authorization.actor(group.tenantId(), actor, ids(rows))) {
            var resolution = dependencies.resolvePlan(group.tenantId(), group.planId(), ids(rows));
            List<Wait> changed = rows.stream().filter(row -> {
                var node = resolution.models().get(row.modelSpecId());
                return node == null || node.implementation() == null ||
                    node.model().revision() != row.modelRevision() ||
                    node.implementation().implementationRevision() != row.implementationRevision();
            }).toList();
            List<Wait> live = new ArrayList<>(rows);
            if (!changed.isEmpty()) {
                waits.markDropped(rowIds(changed), "MODEL_CHANGED_WHILE_WAITING", "模型在等待期间被修改，请重新构建");
                live.removeAll(changed);
            }

            // A structure build still holding one of the models finishes first; another release already builds it.
            Set<UUID> structureBusy = new HashSet<>();
            Map<UUID, UUID> claimed = new HashMap<>();
            for (CandidateView active : repository.listActiveForPlan(group.tenantId(), group.planId())) {
                if (!group.environment().equals(active.environment())) continue;
                for (var entry : active.entries()) {
                    if (active.origin() != null && active.origin().structureBuild()) structureBusy.add(entry.modelSpecId());
                    else claimed.put(entry.modelSpecId(), active.id());
                }
            }
            if (live.stream().anyMatch(row -> structureBusy.contains(row.modelSpecId()))) return Outcome.STRUCTURE_RUNNING;
            List<Wait> inRelease = live.stream().filter(row -> claimed.containsKey(row.modelSpecId())).toList();
            if (!inRelease.isEmpty()) {
                waits.markDropped(rowIds(inRelease), "MODEL_ALREADY_IN_RELEASE", "模型已在其他发布单中构建，不再自动试算");
                live.removeAll(inRelease);
            }
            if (live.isEmpty()) return Outcome.DROPPED;

            involved = live;
            Preview preview = candidates.previewMaterializationPlan(group.tenantId(), actor, group.planId(),
                new PreviewCommand(group.planId(), group.environment(), ids(live), strategy));
            Map<UUID, Blocker> waiting = new HashMap<>();
            for (Blocker blocker : preview.blockers() == null ? List.<Blocker>of() : preview.blockers()) {
                if (WAITING_CODE.equals(blocker.code()) && blocker.modelSpecId() != null) waiting.put(blocker.modelSpecId(), blocker);
            }
            List<Wait> ready = new ArrayList<>();
            for (Wait row : live) {
                Blocker blocker = waiting.get(row.modelSpecId());
                if (blocker == null) ready.add(row);
                else waits.noteWaiting(List.of(row.id()), waitingFor(blocker));
            }
            if (ready.isEmpty()) return Outcome.STILL_WAITING;

            involved = ready;
            List<UUID> readyModels = ids(ready);
            List<ScopeEntryCommand> entries = new ArrayList<>();
            for (int index = 0; index < readyModels.size(); index++) {
                entries.add(new ScopeEntryCommand(readyModels.get(index), index, REASON));
            }
            CommandResult build = builds.build(group.tenantId(), actor, group.planId(), intent(ready),
                new BuildCommand(BuildAction.CREATE_CANDIDATE, null, null, group.environment(), entries, strategy, REASON));
            waits.markStarted(rowIds(ready), build.candidate().id());
            started.add(build.candidate().id());
            LOG.info("event=model_build_wait_started plan={} candidate={} models={} stillWaiting={}", group.planId(),
                build.candidate().id(), ready.size(), live.size() - ready.size());
            return Outcome.STARTED;
        } catch (ModelingIdentityException failure) {
            if (failure.status() == 503) return attempt(involved, failure.code(), failure.getMessage());
            waits.markDropped(rowIds(involved), failure.code(), "发起构建的用户已无权限，不再自动试算");
            return Outcome.DROPPED;
        } catch (ModelReleaseCandidateException failure) {
            if (temporary(failure)) return attempt(involved, failure.code(), failure.getMessage());
            waits.markDropped(rowIds(involved), failure.code(), failure.getMessage());
            LOG.info("event=model_build_wait_dropped plan={} models={} code={}", group.planId(), involved.size(), failure.code());
            return Outcome.DROPPED;
        } catch (RuntimeException failure) {
            return attempt(involved, "MODEL_BUILD_WAIT_START_FAILED", "自动试算暂时无法开始，稍后自动重试");
        }
    }

    private Outcome attempt(List<Wait> rows, String code, String message) {
        List<Wait> exhausted = rows.stream().filter(row -> row.attemptCount() + 1 >= MAX_ATTEMPTS).toList();
        List<Wait> retry = rows.stream().filter(row -> row.attemptCount() + 1 < MAX_ATTEMPTS).toList();
        if (!retry.isEmpty()) waits.noteAttempt(rowIds(retry), code, message);
        if (!exhausted.isEmpty()) {
            waits.markDropped(rowIds(exhausted), code, "多次自动试算都没能开始，请手动构建：" + Objects.toString(message, code));
            return Outcome.DROPPED;
        }
        return Outcome.STILL_WAITING;
    }

    private static boolean temporary(ModelReleaseCandidateException failure) {
        if (TEMPORARY_CODES.contains(failure.code())) return true;
        if (failure.details() instanceof Map<?, ?> details && details.get("blockerCodes") instanceof Collection<?> codes &&
            !codes.isEmpty()) {
            return codes.stream().allMatch(code -> TEMPORARY_CODES.contains(String.valueOf(code)));
        }
        return false;
    }

    private static String waitingFor(Blocker blocker) {
        Object tables = blocker.details() == null ? null : blocker.details().get("waitingFor");
        if (!(tables instanceof Collection<?> values) || values.isEmpty()) return null;
        String joined = values.stream().map(String::valueOf).collect(Collectors.joining(","));
        return joined.length() <= 2000 ? joined : joined.substring(0, 2000);
    }

    /** Same waiting rows, same intent: a retry after a crash between build and bookkeeping replays the build. */
    static String intent(List<Wait> rows) {
        String joined = rows.stream().map(row -> row.id().toString()).sorted().collect(Collectors.joining(","));
        try {
            return "build-wait:" + HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(joined.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static List<UUID> ids(List<Wait> rows) {
        return rows.stream().map(Wait::modelSpecId).distinct().sorted().toList();
    }

    private static List<UUID> rowIds(List<Wait> rows) {
        return rows.stream().map(Wait::id).toList();
    }

    private static WaitView view(Wait row) {
        List<String> tables = row.waitingFor() == null || row.waitingFor().isBlank() ? List.of()
            : Arrays.stream(row.waitingFor().split(",")).map(String::trim).filter(value -> !value.isEmpty()).toList();
        return new WaitView(row.modelSpecId(), row.status().name(), tables, row.candidateId(), row.outcomeCode(),
            row.outcomeMessage(), row.updatedAt());
    }

    private static String requiredEnvironment(String environment) {
        if (environment == null || environment.isBlank()) throw invalid("environment is required");
        return environment.trim();
    }

    private static ModelReleaseCandidateException invalid(String message) {
        return new ModelReleaseCandidateException("MODEL_BUILD_WAIT_REQUEST_INVALID", message,
            ModelReleaseCandidateException.Kind.BAD_REQUEST);
    }
}
