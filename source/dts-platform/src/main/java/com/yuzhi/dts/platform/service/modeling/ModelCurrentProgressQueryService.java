package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.Deployment;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.OdsTargetStatus;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.Root;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pure build-state read projection shared by the workbench list, build dialog, and detail header.
 * Queries only local platform modeling ledgers (zero remote dts-ingestion calls and zero operational run coupling).
 */
@Service
public class ModelCurrentProgressQueryService {
    private static final Logger LOG = LoggerFactory.getLogger(ModelCurrentProgressQueryService.class);
    private final ModelProgressObservationRepository observations;
    @SuppressWarnings("unused")
    private final ModelSpecApplicationService models;
    @SuppressWarnings("unused")
    private final com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository moduleFacts;
    private final com.yuzhi.dts.platform.config.ModelMaterializationProperties properties;

    public record Request(UUID modelSpecId, int revision, String checksum, String environment,
        String structure, String data, List<String> waitingFor) {
        public Request { waitingFor = List.copyOf(waitingFor == null ? List.of() : waitingFor); }
    }

    public ModelCurrentProgressQueryService(ModelProgressObservationRepository observations, ModelSpecApplicationService models,
        com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository moduleFacts,
        com.yuzhi.dts.platform.config.ModelMaterializationProperties properties) {
        this.observations = observations;
        this.models = models;
        this.moduleFacts = moduleFacts;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public Map<UUID, ModelCurrentProgress> current(String tenantId, String environment, List<Request> requests) {
        if (requests.isEmpty()) return Map.of();
        if (requests.size() > 100)
            throw new ModelSpecException("MODEL_PROGRESS_WINDOW_INVALID", "一次最多查询 100 个模型",
                ModelSpecException.Kind.BAD_REQUEST);
        try {
            return read(tenantId, environment, requests);
        } catch (DataAccessException unavailable) {
            LOG.warn("event=model_current_progress_read_failed count={} failureType={}",
                requests.size(), unavailable.getClass().getSimpleName(), unavailable);
            Map<UUID, ModelCurrentProgress> failures = new LinkedHashMap<>();
            for (Request request : requests) failures.put(request.modelSpecId(), ModelCurrentProgressResolver.readFailed());
            return Map.copyOf(failures);
        }
    }

    /** Returns local platform-recorded ODS target statuses keyed by modelSpecId (no remote HTTP calls). */
    @Transactional(readOnly = true)
    public Map<UUID, OdsTargetStatus> odsTargetStatuses(String tenantId, List<UUID> modelSpecIds) {
        if (modelSpecIds == null || modelSpecIds.isEmpty()) return Map.of();
        Map<UUID, OdsTargetStatus> statuses = observations.odsTargetStatuses(
            tenantId, properties.getExecutionTargetKey(), modelSpecIds.stream().distinct().toList());
        return statuses == null ? Map.of() : statuses;
    }

    private Map<UUID, ModelCurrentProgress> read(String tenantId, String environment, List<Request> requests) {
        List<UUID> requestedIds = requests.stream().map(Request::modelSpecId).distinct().toList();
        Map<UUID, Root> roots = observations.roots(tenantId, requestedIds);
        String target = properties.getExecutionTargetKey();
        List<UUID> odsIds = roots.values().stream().filter(Root::ods).map(Root::id).toList();
        Map<UUID, OdsTargetStatus> odsStatuses = odsIds.isEmpty()
            ? Map.of()
            : nullSafeMap(observations.odsTargetStatuses(tenantId, target, odsIds));

        Map<String, Map<UUID, Deployment>> deploymentsByEnv = new LinkedHashMap<>();
        for (Request request : requests) {
            String env = environment(request, environment);
            if (deploymentsByEnv.containsKey(env)) continue;
            List<UUID> envIds = requests.stream()
                .filter(row -> env.equals(environment(row, environment)))
                .map(Request::modelSpecId)
                .filter(roots::containsKey)
                .distinct()
                .toList();
            deploymentsByEnv.put(env, envIds.isEmpty()
                ? Map.of()
                : nullSafeMap(observations.deployments(tenantId, env, target, envIds)));
        }

        Map<UUID, ModelCurrentProgress> result = new LinkedHashMap<>();
        for (Request request : requests) {
            Root root = roots.get(request.modelSpecId());
            if (root == null || root.revision() != request.revision()
                || request.checksum() != null && !request.checksum().equals(root.checksum())) {
                result.put(request.modelSpecId(), new ModelCurrentProgress(ModelCurrentProgress.State.NEEDS_ATTENTION,
                    "MODEL_PROGRESS_VERSION_CHANGED", "模型版本已变化，请刷新", null, null, List.of(), null));
                continue;
            }
            String env = environment(request, environment);
            Deployment deployed = deploymentsByEnv.getOrDefault(env, Map.of()).get(root.id());
            OdsTargetStatus odsStatus = root.ods() ? odsStatuses.get(root.id()) : null;
            boolean odsSuspended = odsStatus != null && odsStatus.suspended();
            result.put(root.id(), ModelCurrentProgressResolver.pureBuild(
                root.revision(),
                root.structuralFingerprint(),
                root.activeImplementationChecksum(),
                request.structure(),
                deployed,
                odsSuspended
            ));
        }
        return Map.copyOf(result);
    }

    private static <K, V> Map<K, V> nullSafeMap(Map<K, V> value) {
        return value == null ? Map.of() : value;
    }

    static String runState(CurrentRuns facts) {
        if (facts == null || facts.latestAttempt() == null) return "NONE";
        var latest = facts.latestAttempt();
        if ("SUCCEEDED".equals(latest.status())) {
            if ("TRIAL".equals(latest.mode())) return "TRIAL_SUCCEEDED";
            return facts.lastCommitted() != null && latest.pipelineRunId().equals(facts.lastCommitted().pipelineRunId())
                ? "SUCCEEDED" : "UNVERIFIED";
        }
        return switch (latest.status()) {
            case "TRIAL_SUCCEEDED" -> "TRIAL_SUCCEEDED";
            case "FAILED", "TRIAL_FAILED", "FAILED_STALE", "SKIPPED_DEPENDENCY_FAILED" -> "FAILED";
            case "CANCELLED", "UNKNOWN" -> latest.status();
            case "QUEUED", "PENDING", "CLAIMED", "SUBMITTED", "RUNNING", "BUILT", "CANCEL_REQUESTED" -> "RUNNING";
            default -> "UNVERIFIED";
        };
    }

    private static String environment(Request request, String fallback) {
        String value = request.environment() == null || request.environment().isBlank() ? fallback : request.environment();
        return value == null || value.isBlank() ? "dev" : value;
    }

    public static Request workbenchRequest(ModelDeliveryStatusQueryService.WorkbenchSummaryView row) {
        var build = row.build();
        String state = build == null ? "NOT_STARTED" : build.state();
        String structure = switch (state) {
            case "SUCCEEDED", "STRUCTURE_READY", "WAITING_DATA" -> "READY";
            case "RUNNING" -> build != null && "SCHEMA_ONLY".equals(build.buildMode()) ? "BUILDING" : "READY";
            case "FAILED" -> build != null && "SCHEMA_ONLY".equals(build.buildMode()) ? "FAILED" : "NONE";
            default -> "NONE";
        };
        return new Request(row.modelSpecId(), row.modelRevision(), row.modelChecksum(),
            build == null ? null : build.environment(), structure,
            build != null && "SCHEMA_ONLY".equals(build.buildMode()) && "SUCCEEDED".equals(state) ? "NONE" : state, row.waitingFor());
    }

    public static Request releaseRequest(ModelReleaseProgressService.ModelProgress row, String environment) {
        return new Request(row.modelSpecId(), row.revision(), null, environment,
            row.structure().name(), row.data().name(), row.waitingFor());
    }
}
