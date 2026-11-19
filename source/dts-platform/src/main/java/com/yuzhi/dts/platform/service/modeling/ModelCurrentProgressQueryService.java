package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.Root;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** One read-side decision shared by the list, build progress and detail. No command or readiness mutation. */
@Service
public class ModelCurrentProgressQueryService {
    private static final Logger LOG = LoggerFactory.getLogger(ModelCurrentProgressQueryService.class);
    private final ModelProgressObservationRepository observations;
    private final ModelSpecApplicationService models;
    private final com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository moduleFacts;
    private final com.yuzhi.dts.platform.config.ModelMaterializationProperties properties;

    public record Request(UUID modelSpecId, int revision, String checksum, String environment,
        String structure, String data, List<String> waitingFor) {
        public Request { waitingFor = List.copyOf(waitingFor); }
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
        // The owning endpoint has already authorized these roots. Upstreams below use the existing filtered graph reader.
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

    private Map<UUID, ModelCurrentProgress> read(String tenantId, String environment, List<Request> requests) {
        Map<UUID, Root> roots = observations.roots(tenantId,
            requests.stream().map(Request::modelSpecId).distinct().toList());
        Set<UUID> odsIds = new LinkedHashSet<>();
        roots.values().stream().filter(Root::ods).map(Root::id).forEach(odsIds::add);
        Map<UUID, List<ModelSpecView>> sourcesByPlan = new LinkedHashMap<>();
        Set<UUID> oversizedPlans = new LinkedHashSet<>();
        Set<UUID> unreadablePlans = new LinkedHashSet<>();
        for (Request request : requests) {
            Root root = roots.get(request.modelSpecId());
            if (root == null || root.ods() || request.waitingFor().isEmpty() || root.planId() == null
                || sourcesByPlan.containsKey(root.planId()) || oversizedPlans.contains(root.planId()) || unreadablePlans.contains(root.planId())) continue;
            List<ModelSpecView> graph;
            try {
                graph = models.listForRelationshipGraph(tenantId, root.planId(), 501);
            } catch (ModelSpecException denied) {
                if (denied.kind() != ModelSpecException.Kind.FORBIDDEN && denied.kind() != ModelSpecException.Kind.NOT_FOUND)
                    throw denied;
                unreadablePlans.add(root.planId());
                continue;
            }
            if (graph.size() >= 501) {
                oversizedPlans.add(root.planId());
                continue;
            }
            List<ModelSpecView> sources = graph.stream().filter(model -> model.modelType() == ModelType.SOURCE
                && model.layer() == Layer.ODS).toList();
            sourcesByPlan.put(root.planId(), sources);
            sources.stream().map(ModelSpecView::id).forEach(odsIds::add);
        }
        Map<String, Map<UUID, ModelOdsIngestionObservation>> byEnvironment = new LinkedHashMap<>();
        Set<String> unavailableEnvironments = new LinkedHashSet<>();
        Map<String, Set<UUID>> useDeployed = new LinkedHashMap<>();
        Map<String, Map<UUID, CurrentRuns>> runsByEnvironment = new LinkedHashMap<>();
        for (Request request : requests) {
            String env = environment(request, environment);
            if (byEnvironment.containsKey(env)) continue;
            Map<UUID, ModelOdsIngestionObservation> facts = Map.of();
            if (!odsIds.isEmpty() && odsIds.size() <= ModelProgressObservationRepository.MAX_MODELS) {
                try {
                    facts = observations.observations(tenantId, env, List.copyOf(odsIds));
                } catch (org.springframework.web.client.RestClientException unavailable) {
                    LOG.warn("event=model_ingestion_observations_unavailable environment={} odsCount={}", env, odsIds.size(), unavailable);
                    unavailableEnvironments.add(env);
                }
            }
            byEnvironment.put(env, facts);
            String target = properties.getExecutionTargetKey();
            var refs = roots.values().stream().filter(root -> !root.ods())
                .map(root -> new ModelModuleFactsContract.ModelRef(root.id(), root.revision(), root.checksum())).toList();
            var runs = new LinkedHashMap<>(moduleFacts.currentRuns(tenantId, env, target, refs));
            // Only drafts without a structure or run attempt can borrow facts from a verified deployment.
            List<UUID> drafts = requests.stream()
                .filter(row -> env.equals(environment(row, environment)) && "NONE".equals(row.structure()))
                .map(Request::modelSpecId).filter(id -> roots.containsKey(id) && !runs.containsKey(id)).distinct().toList();
            var active = observations.deployments(tenantId, env, target, drafts);
            var deployedRefs = refs.stream().filter(ref -> active.containsKey(ref.modelSpecId())).toList();
            if (!deployedRefs.isEmpty()) runs.putAll(moduleFacts.currentRuns(tenantId, env, target, deployedRefs, active));
            useDeployed.put(env, active.keySet());
            runsByEnvironment.put(env, runs);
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
            Map<UUID, ModelOdsIngestionObservation> sourceFacts = byEnvironment.get(env);
            boolean overLimit = odsIds.size() > ModelProgressObservationRepository.MAX_MODELS
                || (!root.ods() && oversizedPlans.contains(root.planId()));
            List<ModelOdsIngestionObservation> required = new ArrayList<>();
            boolean unreadable = false;
            if (root.ods()) {
                unreadable = overLimit || unavailableEnvironments.contains(env);
                var own = sourceFacts.get(root.id());
                if (own != null) required.add(own);
            } else if (!request.waitingFor().isEmpty()) {
                Map<String, ModelOdsIngestionObservation> byTable = new LinkedHashMap<>();
                for (ModelSpecView source : sourcesByPlan.getOrDefault(root.planId(), List.of())) {
                    var fact = sourceFacts.get(source.id());
                    if (fact != null) byTable.put(fact.tableName(), fact);
                }
                unreadable = unreadablePlans.contains(root.planId());
                for (String table : request.waitingFor()) {
                    var fact = byTable.get(table);
                    if (fact == null) unreadable = true;
                    else required.add(fact);
                }
            }
            String structure = useDeployed.get(env).contains(root.id()) ? "READY" : request.structure();
            var state = ModelCurrentProgressResolver.model(structure, runState(runsByEnvironment.get(env).get(root.id())),
                root.ods(), required, unreadable);
            if ("MODEL_PROGRESS_READ_FAILED".equals(state.reasonCode())) {
                if (overLimit) {
                    state = new ModelCurrentProgress(ModelCurrentProgress.State.NEEDS_ATTENTION, "MODEL_ODS_QUERY_LIMIT",
                        "上游查询范围超过 500 个模型，请缩小查询范围", null, null, List.of(), null);
                } else if (unavailableEnvironments.contains(env) && (root.ods() || sourcesByPlan.containsKey(root.planId()))) {
                    state = new ModelCurrentProgress(ModelCurrentProgress.State.NOT_READY, "MODEL_ODS_SOURCE_UNAVAILABLE",
                        "接入状态暂不可读，请稍后刷新", null, null, List.of(), null);
                }
            }
            result.put(root.id(), state);
        }
        return Map.copyOf(result);
    }

    static String runState(com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns facts) {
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
