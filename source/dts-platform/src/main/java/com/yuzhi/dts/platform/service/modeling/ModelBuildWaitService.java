package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Wait;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Reads historical trial requests and retires pending automatic requests without starting any data run. */
@Service
public class ModelBuildWaitService {
    private static final Logger LOG = LoggerFactory.getLogger(ModelBuildWaitService.class);
    static final String EXPLICIT_ACTION_CODE = "MODEL_TRIAL_REQUIRES_EXPLICIT_ACTION";
    static final String EXPLICIT_ACTION_MESSAGE = "旧自动试算等待已结束；数据运行需要单独规划并发起";
    static final int RETIRE_BATCH_SIZE = 100;

    public record WaitView(
        UUID modelSpecId, String status, List<String> waitingFor, UUID candidateId,
        String outcomeCode, String outcomeMessage, Instant updatedAt
    ) {}

    private final ModelBuildWaitRepository waits;
    private final ModelReleaseCandidateApplicationService candidates;

    public ModelBuildWaitService(ModelBuildWaitRepository waits, ModelReleaseCandidateApplicationService candidates) {
        this.waits = waits;
        this.candidates = candidates;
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

    /** A bounded metadata cleanup; STARTED requests and their running candidates remain untouched. */
    @Scheduled(
        fixedDelayString = "${dts.modeling.build-wait-delay-ms:15000}",
        initialDelayString = "${dts.modeling.build-wait-initial-delay-ms:45000}"
    )
    public void reconcile() {
        int retired = waits.retireAutomaticTrials(RETIRE_BATCH_SIZE, EXPLICIT_ACTION_CODE, EXPLICIT_ACTION_MESSAGE);
        if (retired > 0) LOG.info("event=model_automatic_trial_waits_retired count={} code={}", retired, EXPLICIT_ACTION_CODE);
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
