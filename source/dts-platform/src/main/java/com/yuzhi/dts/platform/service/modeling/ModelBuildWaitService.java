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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
        "MODELING_IDENTITY_UNAVAILABLE",
        "MODEL_RELEASE_CANDIDATE_ACTIVE_EXISTS",
        "MODEL_MATERIALIZATION_TARGET_CLAIM_CONFLICT"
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
    private final TransactionTemplate transactions;
    private Group cursor;
    /** Plans whose user just asked to build; the next ticks look at them before the round-robin. */
    private final java.util.Queue<Group> urgent = new java.util.concurrent.ConcurrentLinkedQueue<>();

    public ModelBuildWaitService(
        ModelBuildWaitRepository waits,
        ModelImplementationDependencyService dependencies,
        ModelReleaseCandidateApplicationService candidates,
        ModelReleaseCandidateRepository repository,
        ModelReleaseCandidateBuildService builds,
        ModelingExecutionAuthorization authorization,
        PlatformTransactionManager transactionManager
    ) {
        this.waits = waits;
        this.dependencies = dependencies;
        this.candidates = candidates;
        this.repository = repository;
        this.builds = builds;
        this.authorization = authorization;
        this.transactions = new TransactionTemplate(transactionManager);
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
        cursor = next.orElseThrow();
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
        List<UUID> started = new ArrayList<>();
        boolean dropped = false;
        boolean structureRunning = false;
        // Independent roots get independent transactions and candidates. A bad model cannot cancel another trial.
        for (Wait row : rows) {
            Outcome outcome = advanceRequest(group, List.of(row), started);
            dropped |= outcome == Outcome.DROPPED;
            structureRunning |= outcome == Outcome.STRUCTURE_RUNNING;
        }
        if (!started.isEmpty()) return new AdvanceResult(Outcome.STARTED, List.copyOf(started));
        return new AdvanceResult(dropped ? Outcome.DROPPED : structureRunning ? Outcome.STRUCTURE_RUNNING : Outcome.STILL_WAITING, List.of());
    }

    private Outcome advanceRequest(Group group, List<Wait> rows, List<UUID> started) {
        Wait expected = rows.getFirst();
        try {
            AdvanceResult result = transactions.execute(transaction -> {
                // Structure requests lock the plan before registering waits. Keep the same lock order here.
                repository.lockPlanForCandidate(group.tenantId(), group.planId());
                Wait current = waits.lockWaiting(group, expected.id()).orElse(null);
                if (current == null) return new AdvanceResult(Outcome.NOTHING_WAITING, List.of());
                return advanceLocked(group, current);
            });
            if (result == null) throw new IllegalStateException("Trial-start transaction returned no result");
            started.addAll(result.startedCandidates());
            return result.outcome();
        } catch (ModelingIdentityException failure) {
            if (failure.status() == 503) return attempt(rows, failure.code(), failure.getMessage());
            waits.markDropped(rowIds(rows), failure.code(), "发起构建的用户已无权限，不再自动试算");
            return Outcome.DROPPED;
        } catch (ModelReleaseCandidateException failure) {
            if (temporary(failure)) return attempt(rows, failure.code(), failure.getMessage());
            waits.markDropped(rowIds(rows), failure.code(), failure.getMessage());
            LOG.info("event=model_build_wait_dropped plan={} model={} code={}", group.planId(), expected.modelSpecId(), failure.code());
            return Outcome.DROPPED;
        } catch (ModelSpecException failure) {
            waits.markDropped(rowIds(rows), failure.code(), failure.getMessage());
            return Outcome.DROPPED;
        } catch (RuntimeException failure) {
            LOG.warn("event=model_build_wait_start_failed plan={} model={} reason={}", group.planId(), expected.modelSpecId(),
                failure.getClass().getSimpleName(), failure);
            return attempt(rows, "MODEL_BUILD_WAIT_START_FAILED", "自动试算暂时无法开始，稍后自动重试");
        }
    }

    private AdvanceResult advanceLocked(Group group, Wait row) {
        List<Wait> rows = List.of(row);
        if (row.structureCandidateId() != null) {
            String status = Objects.toString(waits.structureStatus(group.tenantId(), row.structureCandidateId()), "");
            if (STRUCTURE_RUNNING.contains(status)) return new AdvanceResult(Outcome.STRUCTURE_RUNNING, List.of());
            if (!Set.of("STRUCTURE_READY", "STRUCTURE_FAILED").contains(status) || !waits.hasVerifiedStructure(row)) {
                waits.markDropped(rowIds(rows), "MODEL_STRUCTURE_BUILD_FAILED", "建表尚未成功或已取消，请处理后重新构建");
                return new AdvanceResult(Outcome.DROPPED, List.of());
            }
        }
        String actor = row.requestedBy();
        Strategy strategy = Strategy.valueOf(row.strategy());
        try (var identity = authorization.actor(group.tenantId(), actor, List.of(row.modelSpecId()))) {
            var resolution = dependencies.resolvePlan(group.tenantId(), group.planId(), List.of(row.modelSpecId()));
            var node = resolution.models().get(row.modelSpecId());
            if (node == null || node.implementation() == null || node.model().revision() != row.modelRevision() ||
                node.implementation().implementationRevision() != row.implementationRevision()) {
                waits.markDropped(rowIds(rows), "MODEL_CHANGED_WHILE_WAITING", "模型在等待期间被修改，请重新构建");
                return new AdvanceResult(Outcome.DROPPED, List.of());
            }
            for (CandidateView active : repository.listActiveForPlan(group.tenantId(), group.planId())) {
                if (!group.environment().equals(active.environment()) || active.entries().stream()
                    .noneMatch(entry -> row.modelSpecId().equals(entry.modelSpecId()))) continue;
                if (active.origin() != null && active.origin().structureBuild()) {
                    return new AdvanceResult(Outcome.STRUCTURE_RUNNING, List.of());
                }
                waits.markDropped(rowIds(rows), "MODEL_ALREADY_IN_RELEASE", "模型已在其他发布单中构建，不再自动试算");
                return new AdvanceResult(Outcome.DROPPED, List.of());
            }
            Preview preview = candidates.previewMaterializationPlan(group.tenantId(), actor, group.planId(),
                new PreviewCommand(group.planId(), group.environment(), List.of(row.modelSpecId()), strategy));
            List<Blocker> blockers = preview.blockers() == null ? List.of() : preview.blockers();
            List<Blocker> problems = blockers.stream().filter(blocker -> !WAITING_CODE.equals(blocker.code())).toList();
            if (!problems.isEmpty()) {
                Blocker problem = problems.getFirst();
                if (problems.stream().allMatch(blocker -> TEMPORARY_CODES.contains(blocker.code()))) {
                    return new AdvanceResult(attempt(rows, problem.code(), problem.message()), List.of());
                }
                waits.markDropped(rowIds(rows), problem.code(), problem.message());
                return new AdvanceResult(Outcome.DROPPED, List.of());
            }
            List<Blocker> pending = blockers.stream().filter(blocker -> WAITING_CODE.equals(blocker.code())).toList();
            if (!pending.isEmpty()) {
                String tables = pending.stream().map(ModelBuildWaitService::waitingFor).filter(Objects::nonNull)
                    .flatMap(value -> Arrays.stream(value.split(","))).distinct().sorted().collect(Collectors.joining(","));
                waits.noteWaiting(rowIds(rows), tables.isEmpty() ? null : tables.substring(0, Math.min(tables.length(), 2000)));
                return new AdvanceResult(Outcome.STILL_WAITING, List.of());
            }
            CommandResult build = builds.build(group.tenantId(), actor, group.planId(), intent(rows),
                new BuildCommand(BuildAction.CREATE_CANDIDATE, null, null, group.environment(),
                    List.of(new ScopeEntryCommand(row.modelSpecId(), 0, REASON)), strategy, REASON));
            if (!waits.matchesBuild(row, build.candidate().id())) {
                throw new ModelReleaseCandidateException("MODEL_CHANGED_WHILE_WAITING",
                    "模型在启动试算前被修改，请重新构建", ModelReleaseCandidateException.Kind.CONFLICT);
            }
            if (waits.markStarted(rowIds(rows), build.candidate().id()) != 1) {
                throw new IllegalStateException("The locked wait could not be marked started");
            }
            LOG.info("event=model_build_wait_started plan={} candidate={} model={}", group.planId(), build.candidate().id(), row.modelSpecId());
            return new AdvanceResult(Outcome.STARTED, List.of(build.candidate().id()));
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
