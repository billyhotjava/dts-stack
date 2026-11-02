package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Blocker;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Preview;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.PreviewCommand;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.Strategy;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CreateCandidateCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.ScopeEntryCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateException.Kind;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs one "build the selected models" intent as a single transaction: close or refresh the old
 * candidate, check the materialization plan, create the candidate and start its build.
 *
 * <p>The browser used to chain these as separate requests with fresh idempotency keys, so a failure
 * between them left an old candidate cancelled without a new one, or a new candidate created but
 * never started. Here every step derives its key from the one intent key: a retried intent replays
 * the steps that already committed, and a failure rolls all of them back. Compilation stays a
 * separate, repeatable request before this call.
 */
@Service
public class ModelReleaseCandidateBuildService {

    public enum BuildAction {
        CREATE_CANDIDATE,
        CREATE_AFTER_TERMINAL,
        REFRESH_AND_CREATE,
        CANCEL_AND_CREATE,
        CREATE_REPLACEMENT,
        REFRESH_AND_REPLACE,
        REMATERIALIZE;

        boolean needsCandidate() {
            return this != CREATE_CANDIDATE;
        }
    }

    public record BuildCommand(
        BuildAction action,
        UUID candidateId,
        Integer candidateVersion,
        String environment,
        List<ScopeEntryCommand> entries,
        Strategy strategy,
        String reason
    ) {}

    static final String PLAN_BLOCKED_CODE = "MODEL_MATERIALIZATION_PLAN_BLOCKED";
    private static final String DEFAULT_REASON = "从模型工作台构建所选模型";

    private final ModelReleaseCandidateApplicationService candidates;
    private final ModelReleaseCandidateRepository repository;

    public ModelReleaseCandidateBuildService(
        ModelReleaseCandidateApplicationService candidates,
        ModelReleaseCandidateRepository repository
    ) {
        this.candidates = candidates;
        this.repository = repository;
    }

    @Transactional
    public CommandResult build(String tenantId, String actorId, UUID planId, String intentKey, BuildCommand command) {
        if (command == null || command.action() == null) throw invalid("action is required");
        if (command.entries() == null || command.entries().isEmpty()) throw invalid("entries are required");
        if (command.action().needsCandidate() && (command.candidateId() == null || command.candidateVersion() == null)) {
            throw invalid(command.action() + " requires the current candidate id and version");
        }
        String intent = intentKey == null ? "" : intentKey.trim();
        if (intent.isEmpty() || intent.length() > 128) throw invalid("Idempotency-Key is required and must not exceed 128 characters");
        String reason = command.reason() == null || command.reason().isBlank() ? DEFAULT_REASON : command.reason().trim();
        BuildAction action = command.action();
        UUID candidateId = command.candidateId();
        int version = command.candidateVersion() == null ? 0 : command.candidateVersion();

        if (action == BuildAction.REMATERIALIZE) {
            CreateCandidateCommand rebuild = create(planId, command, key(intent, "rematerialize"), reason);
            boolean replay = repository.findCommandByIdempotencyKey(tenantId, rebuild.idempotencyKey()).isPresent();
            String checksum = planChecksum(tenantId, actorId, planId, command, !replay);
            return candidates.rematerialize(tenantId, actorId, planId, candidateId, version, rebuild, checksum, command.strategy());
        }

        CandidateView source = null;
        if (action == BuildAction.REFRESH_AND_CREATE || action == BuildAction.REFRESH_AND_REPLACE) {
            source = candidates.refreshDrift(tenantId, actorId, planId, candidateId, version, key(intent, "refresh"), reason).candidate();
        } else if (action == BuildAction.CANCEL_AND_CREATE) {
            candidates.cancel(tenantId, actorId, planId, candidateId, version, key(intent, "cancel"), reason);
        }

        CreateCandidateCommand created = create(planId, command, key(intent, "create"), reason);
        boolean replay = repository.findByIdempotencyKey(tenantId, created.idempotencyKey()).isPresent();
        String checksum = planChecksum(tenantId, actorId, planId, command, !replay);
        CommandResult draft;
        if (action == BuildAction.CREATE_REPLACEMENT || action == BuildAction.REFRESH_AND_REPLACE) {
            UUID sourceId = source == null ? candidateId : source.id();
            int sourceVersion = source == null ? version : source.version();
            draft = candidates.createReplacement(tenantId, actorId, planId, sourceId, sourceVersion, created, checksum, command.strategy());
        } else {
            draft = candidates.create(tenantId, actorId, planId, created, checksum, command.strategy());
        }
        return candidates.lock(
            tenantId, actorId, planId, draft.candidate().id(), draft.candidate().version(), key(intent, "start"), reason
        );
    }

    /** The plan is computed inside this transaction, after any refresh or cancel above, and must allow a start. */
    private String planChecksum(String tenantId, String actorId, UUID planId, BuildCommand command, boolean enforce) {
        Preview preview = candidates.previewMaterializationPlan(
            tenantId,
            actorId,
            planId,
            new PreviewCommand(planId, command.environment(), command.entries().stream().map(ScopeEntryCommand::modelSpecId).toList(), command.strategy())
        );
        if (enforce && !preview.canStart()) {
            List<Blocker> blockers = preview.blockers() == null ? List.of() : preview.blockers();
            String message = blockers.isEmpty()
                ? "当前构建计划不允许开始，请刷新计划并核对加工配置"
                : blockers.stream().map(blocker -> blocker.code() + "：" + blocker.message()).collect(Collectors.joining("；"));
            throw new ModelReleaseCandidateException(
                PLAN_BLOCKED_CODE,
                message,
                Kind.UNPROCESSABLE,
                Map.of("planChecksum", String.valueOf(preview.planChecksum()), "blockerCodes",
                    blockers.stream().map(Blocker::code).distinct().toList())
            );
        }
        return preview.planChecksum();
    }

    private static CreateCandidateCommand create(UUID planId, BuildCommand command, String key, String reason) {
        return new CreateCandidateCommand(planId, command.environment(), command.entries(), key, reason);
    }

    /** One intent key, one stable key per step; never longer than the 128-character column. */
    static String key(String intent, String step) {
        return "build-run:" + step + ":" + sha256(intent);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static ModelReleaseCandidateException invalid(String message) {
        return new ModelReleaseCandidateException("MODEL_RELEASE_CANDIDATE_BUILD_REQUEST_INVALID", message, Kind.BAD_REQUEST);
    }

}
