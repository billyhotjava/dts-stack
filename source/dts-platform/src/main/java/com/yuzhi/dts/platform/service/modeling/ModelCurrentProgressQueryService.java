package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.Root;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelStatus;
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

    public record Request(UUID modelSpecId, int revision, String checksum, String environment,
        String structure, String data, List<String> waitingFor) {
        public Request { waitingFor = List.copyOf(waitingFor); }
    }

    public ModelCurrentProgressQueryService(ModelProgressObservationRepository observations, ModelSpecApplicationService models) {
        this.observations = observations;
        this.models = models;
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
        Set<UUID> unreadablePlans = new LinkedHashSet<>();
        for (Request request : requests) {
            Root root = roots.get(request.modelSpecId());
            if (root == null || root.ods() || request.waitingFor().isEmpty() || root.planId() == null
                || sourcesByPlan.containsKey(root.planId()) || unreadablePlans.contains(root.planId())) continue;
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
                unreadablePlans.add(root.planId());
                continue;
            }
            List<ModelSpecView> sources = graph.stream().filter(model -> model.modelType() == ModelType.SOURCE
                && model.layer() == Layer.ODS && model.status() != ModelStatus.ARCHIVED).toList();
            sourcesByPlan.put(root.planId(), sources);
            sources.stream().map(ModelSpecView::id).forEach(odsIds::add);
        }
        if (odsIds.size() > ModelProgressObservationRepository.MAX_MODELS) {
            Map<UUID, ModelCurrentProgress> failures = new LinkedHashMap<>();
            for (Request request : requests) failures.put(request.modelSpecId(), ModelCurrentProgressResolver.readFailed());
            return Map.copyOf(failures);
        }
        Map<String, Map<UUID, ModelOdsIngestionObservation>> byEnvironment = new LinkedHashMap<>();
        for (Request request : requests) {
            String env = environment(request, environment);
            if (!byEnvironment.containsKey(env))
                byEnvironment.put(env, observations.observations(tenantId, env, List.copyOf(odsIds)));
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
            Map<UUID, ModelOdsIngestionObservation> sourceFacts = byEnvironment.get(environment(request, environment));
            List<ModelOdsIngestionObservation> required = new ArrayList<>();
            boolean unreadable = false;
            if (root.ods()) {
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
            result.put(root.id(), ModelCurrentProgressResolver.model(
                request.structure(), request.data(), root.ods(), required, unreadable));
        }
        return Map.copyOf(result);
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
