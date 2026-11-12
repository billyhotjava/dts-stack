package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryAction;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkbenchView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EvidenceState;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkspaceAction;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.authoring.ModelAuthoringContract.AuthoringContextView;
import com.yuzhi.dts.platform.service.modeling.authoring.ModelAuthoringDraftService;
import com.yuzhi.dts.platform.service.modeling.serving.CatalogModelSemanticSyncCommandService;
import com.yuzhi.dts.platform.service.modeling.serving.CatalogModelSemanticSyncCommandService.ServingSyncView;
import com.yuzhi.dts.platform.repository.modeling.ModelPublishedReleaseReadRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelPublishedReleaseReadRepository.PublishedRelease;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.Wait;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository.StructureBuild;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

/** Read-only, identity-bound projection for the modeling delivery wizard. */
@Service
public class ModelDeliveryStatusQueryService {
    private final ModelSpecApplicationService models;
    private final ModelReleaseCandidateApplicationService candidates;
    private final ModelAuthoringDraftService authoring;
    private final CatalogModelSemanticSyncCommandService serving;
    private final CandidateQualityRuleContextService qualityContexts;
    private final ModelPublishedReleaseReadRepository publishedReleases;
    private ModelReleaseProgressRepository structureBuilds;
    private ModelBuildWaitRepository buildWaits;
    @Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchPublicationScope publicationScope;
    private static final Logger LOG = LoggerFactory.getLogger(ModelDeliveryStatusQueryService.class);

    public ModelDeliveryStatusQueryService(
        ModelSpecApplicationService models,
        ModelReleaseCandidateApplicationService candidates,
        ModelAuthoringDraftService authoring,
        CatalogModelSemanticSyncCommandService serving,
        CandidateQualityRuleContextService qualityContexts
    ) {
        this(models, candidates, authoring, serving, qualityContexts, null);
    }

    @Autowired
    public ModelDeliveryStatusQueryService(
        ModelSpecApplicationService models,
        ModelReleaseCandidateApplicationService candidates,
        ModelAuthoringDraftService authoring,
        CatalogModelSemanticSyncCommandService serving,
        CandidateQualityRuleContextService qualityContexts,
        ModelPublishedReleaseReadRepository publishedReleases
    ) {
        this.models = models;
        this.candidates = candidates;
        this.authoring = authoring;
        this.serving = serving;
        this.qualityContexts = qualityContexts;
        this.publishedReleases = publishedReleases;
    }

    /** Lets the modeling list show structure builds and the ODS tables a model waits for. */
    @Autowired(required = false)
    void useStructureProgress(ModelReleaseProgressRepository structureBuilds, ModelBuildWaitRepository buildWaits) {
        this.structureBuilds = structureBuilds;
        this.buildWaits = buildWaits;
    }

    /**
     * F15 K1: build and publication summaries for one workbench page. Reads only the model, its implementation
     * and release-candidate ledgers plus the local release history; never quality contexts or serving sync, so a
     * quality or analysis outage cannot break the modeling list. A row that cannot be read fails alone.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public List<WorkbenchSummaryView> workbenchSummaries(String tenantId, String actorId, List<UUID> modelSpecIds, String environment) {
        if (modelSpecIds == null || modelSpecIds.isEmpty()) return List.of();
        List<UUID> ids = modelSpecIds.stream().distinct().toList();
        if (ids.size() > ModelPublishedReleaseReadRepository.MAX_MODELS) {
            throw new ModelSpecException("MODEL_WORKBENCH_SUMMARY_TOO_MANY", "At most " + ModelPublishedReleaseReadRepository.MAX_MODELS + " models per request", ModelSpecException.Kind.BAD_REQUEST);
        }
        Map<UUID, PublishedRelease> published = Map.of();
        String publishedReadState = "OK";
        if (publishedReleases != null) {
            try {
                published = publishedReleases.latestPublished(tenantId, ids);
            } catch (RuntimeException unavailable) {
                publishedReadState = "FAILED";
                LOG.warn("event=model_workbench_published_read_failed count={} failureType={}", ids.size(), unavailable.getClass().getSimpleName());
            }
        }
        List<WorkbenchSummaryView> rows = new ArrayList<>(ids.size());
        Map<UUID, List<Integer>> undecidedByPlan = new LinkedHashMap<>();
        for (UUID id : ids) {
            PublishedRelease release = published.get(id);
            PublishedReleaseView releaseView = release == null ? null
                : new PublishedReleaseView(release.releaseId(), release.modelRevision(), release.environment(), release.publishedAt());
            ModelSpecView readableModel = null;
            try {
                readableModel = models.get(tenantId, id);
                Selection selection = selectBuild(tenantId, actorId, readableModel, environment, null);
                ModelSpecView model = selection.model();
                ModelingResultView build = modelingResult(model, selection.authoringContext(), selection.candidate(),
                    selection.workspace(), selection.entry(), selection.current(), environment);
                if (build != null && STRUCTURE_OVERRIDABLE.contains(build.state())) {
                    undecidedByPlan.computeIfAbsent(model.planId(), plan -> new ArrayList<>()).add(rows.size());
                }
                rows.add(new WorkbenchSummaryView(model.id(), model.revision(), model.checksum(), "OK", null, build,
                    publishedReadState, releaseView, List.of()));
            } catch (ModelSpecException | ModelReleaseCandidateException failure) {
                String code = failure instanceof ModelSpecException spec ? spec.code() : ((ModelReleaseCandidateException) failure).code();
                // A model the actor cannot read must not reveal its release history either.
                boolean denied = failure instanceof ModelSpecException spec
                    ? spec.kind() == ModelSpecException.Kind.FORBIDDEN || spec.kind() == ModelSpecException.Kind.NOT_FOUND
                    : ((ModelReleaseCandidateException) failure).kind() == ModelReleaseCandidateException.Kind.FORBIDDEN ||
                        ((ModelReleaseCandidateException) failure).kind() == ModelReleaseCandidateException.Kind.NOT_FOUND;
                rows.add(new WorkbenchSummaryView(id, 0, null, "FAILED", code, null,
                    readableModel != null && !denied ? publishedReadState : "FAILED",
                    readableModel != null && !denied ? releaseView : null, List.of()));
            } catch (RuntimeException failure) {
                LOG.warn("event=model_workbench_summary_read_failed modelSpecId={} failureType={}", id, failure.getClass().getSimpleName());
                rows.add(new WorkbenchSummaryView(id, 0, null, "FAILED", "MODEL_WORKBENCH_SUMMARY_UNAVAILABLE", null,
                    readableModel == null ? "FAILED" : publishedReadState, readableModel == null ? null : releaseView, List.of()));
            }
        }
        undecidedByPlan.forEach((planId, indexes) -> applyStructureProgress(tenantId, planId, environment, rows, indexes));
        return List.copyOf(rows);
    }

    /** Data-side states that say nothing about a later structure build: never built, closed release, failed build. */
    private static final Set<String> STRUCTURE_OVERRIDABLE = Set.of("NOT_STARTED", "UNKNOWN", "FAILED");

    private record Selection(ModelSpecView model, AuthoringContextView authoringContext, WorkbenchView workspace,
        CandidateView candidate, EntryView entry, boolean current) {}

    /**
     * Structure builds (tables created empty, then each model waits for its ODS data) are not data releases, so the
     * selection above never sees them and a model whose old release was closed reads as "unknown". As in the build
     * dialog: an open wait of the model's latest structure build shows WAITING_DATA with its tables; otherwise a model
     * the data side says nothing about shows that structure build as running, STRUCTURE_READY or failed. A failed data
     * build keeps its state unless the model now waits for data. Without these reads the rows stay as they are.
     */
    private void applyStructureProgress(String tenantId, UUID planId, String environment, List<WorkbenchSummaryView> rows,
        List<Integer> indexes) {
        if (structureBuilds == null || buildWaits == null) return;
        Map<UUID, StructureBuild> structures;
        Map<String, Wait> waits = new HashMap<>();
        try {
            structures = structureBuilds.latestStructureBuilds(tenantId, planId, environment,
                indexes.stream().map(index -> rows.get(index).modelSpecId()).toList());
            List<UUID> structureIds = structures.values().stream().map(StructureBuild::candidateId).distinct().toList();
            for (Wait wait : buildWaits.waitingAfter(tenantId, structureIds)) {
                waits.put(wait.structureCandidateId() + "/" + wait.modelSpecId(), wait);
            }
        } catch (RuntimeException unavailable) {
            LOG.warn("event=model_workbench_structure_read_failed plan={} failureType={}", planId, unavailable.getClass().getSimpleName(), unavailable);
            for (int index : indexes) {
                var row = rows.get(index);
                rows.set(index, new WorkbenchSummaryView(row.modelSpecId(), row.modelRevision(), row.modelChecksum(),
                    "FAILED", "MODEL_STRUCTURE_PROGRESS_READ_FAILED", row.build(), row.publishedReadState(), row.published(), row.waitingFor()));
            }
            return;
        }
        for (int index : indexes) {
            WorkbenchSummaryView row = rows.get(index);
            ModelingResultView build = row.build();
            StructureBuild structure = structures.get(row.modelSpecId());
            if (structure == null) continue;
            Wait wait = waits.get(structure.candidateId() + "/" + row.modelSpecId());
            String state;
            List<String> waitingFor = List.of();
            if (wait != null && wait.modelRevision() == row.modelRevision()) {
                state = "WAITING_DATA";
                waitingFor = wait.waitingFor() == null ? List.of()
                    : Arrays.stream(wait.waitingFor().split(",")).map(String::trim).filter(value -> !value.isEmpty()).toList();
            } else if ("FAILED".equals(build.state())) {
                continue;
            } else {
                state = switch (structure.status()) {
                    case "DRAFT", "BUILDING" -> "RUNNING";
                    case "STRUCTURE_READY" -> "STRUCTURE_READY";
                    case "STRUCTURE_FAILED", "SKIPPED_DEPENDENCY_FAILED" -> "FAILED";
                    default -> null;
                };
                if (state == null) continue;
            }
            rows.set(index, new WorkbenchSummaryView(row.modelSpecId(), row.modelRevision(), row.modelChecksum(), row.readState(),
                row.reasonCode(), new ModelingResultView(state, build.reasonCode(), build.modelSpecId(), build.modelRevision(),
                    build.modelChecksum(), build.implementationRevision(), build.implementationChecksum(), "SCHEMA_ONLY",
                    build.environment(), structure.candidateId(), null, null, false, null),
                row.publishedReadState(), row.published(), waitingFor));
        }
    }

    private Selection selectBuild(String tenantId, String actorId, ModelSpecView model, String environment, UUID candidateId) {
        AuthoringContextView context = authoring.context(tenantId, actorId, model.id(), null, null, true);
        WorkbenchView workspace = candidateId != null ? candidates.buildWorkspaceForCandidate(tenantId, actorId, model.planId(), candidateId) : candidates.buildWorkspaceForCurrentModel(tenantId, actorId, model.planId(),
            model.id(), model.revision(), model.checksum(), environment);
        CandidateView candidate = workspace.candidate();
        EntryView entry = candidate == null ? null : (publicationScope == null ? candidate : publicationScope.selected(candidate)).entries().stream()
            .filter(item -> model.id().equals(item.modelSpecId())).findFirst().orElse(null);
        if (candidate != null && (entry == null || environment != null && !environment.isBlank() && !environment.equals(candidate.environment()))) {
            throw new ModelReleaseCandidateException("MODEL_BUILD_SCOPE_MISMATCH", "构建批次与请求模型或环境不一致", ModelReleaseCandidateException.Kind.NOT_FOUND);
        }
        boolean current = entry != null && entry.revision() == model.revision() && entry.checksum().equals(model.checksum()) &&
            entry.planId().equals(model.planId()) && implementationMatches(entry, workspace, context);
        return new Selection(model, context, workspace, candidate, entry, current);
    }

    /** Same modeling DTO for the existing wizard, with only local build facts and actions. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DeliveryStatusView buildStatus(String tenantId, String actorId, UUID modelSpecId, String environment, UUID candidateId) {
        Selection selected = selectBuild(tenantId, actorId, models.get(tenantId, modelSpecId), environment, candidateId);
        ModelSpecView model = selected.model();
        CandidateView candidate = selected.candidate();
        List<ActionView> actions = java.util.stream.Stream.concat(
            nullSafe(selected.authoringContext().allowedActions()).stream().map(action ->
                new ActionView(action.name(), true, null, model.id(), model.revision())),
            nullSafe(selected.workspace().allowedActions()).stream().map(action -> workspaceAction(action, candidate))).toList();
        return new DeliveryStatusView(model.id(), model.revision(), model.checksum(), model.planId(), environment,
            candidate == null ? null : new CandidateSummary(candidate.id(), candidate.version(), candidate.status().name(),
                selected.entry().revision(), selected.entry().checksum(), selected.current(), candidate.lastModifiedAt()),
            Instant.now(), recommended(candidate, selected.current()), selected.workspace(),
            wizard(selected.authoringContext(), candidate, selected.workspace(), selected.current(), actions, null, model, selected.entry()),
            List.of(step("materialization", materialization(candidate, selected.current()), selected.current(), candidate)), actions,
            modelingResult(model, selected.authoringContext(), candidate, selected.workspace(), selected.entry(), selected.current(), environment), null);
    }

    private Selection select(String tenantId, String actorId, UUID modelSpecId, String environment, UUID candidateId) {
        ModelSpecView model = models.get(tenantId, modelSpecId);
        AuthoringContextView authoringContext = authoring.context(tenantId, actorId, modelSpecId, null, null, true);
        WorkbenchView workspace = candidateId == null ? candidates.workspaceForCurrentModel(
            tenantId, actorId, model.planId(), model.id(), model.revision(), model.checksum(), environment
        ) :
            candidates.workspaceForCandidate(tenantId, actorId, model.planId(), candidateId);
        CandidateView candidate = workspace.candidate();
        if (candidate != null && environment != null && !environment.isBlank() && !environment.trim().equals(candidate.environment())) {
            if (candidateId != null) throw new ModelReleaseCandidateException("MODEL_DELIVERY_STATUS_ENVIRONMENT_MISMATCH", "Release candidate environment does not match request", ModelReleaseCandidateException.Kind.NOT_FOUND);
            candidate = null;
            workspace = null;
        }
        EntryView entry = candidate == null ? null : (publicationScope == null ? candidate : publicationScope.selected(candidate)).entries().stream().filter(item -> item.modelSpecId().equals(model.id())).findFirst().orElse(null);
        if (candidateId != null && entry == null) {
            throw new ModelReleaseCandidateException("MODEL_DELIVERY_STATUS_CANDIDATE_SCOPE_NOT_FOUND", "Release candidate does not belong to this model", ModelReleaseCandidateException.Kind.NOT_FOUND);
        }
        if (candidateId == null && entry == null && candidate != null) { candidate = null; workspace = null; }
        boolean modelCurrent = entry != null && entry.revision() == model.revision() && entry.checksum().equals(model.checksum()) && entry.planId().equals(model.planId());
        boolean current = modelCurrent && implementationMatches(entry, workspace, authoringContext);
        return new Selection(model, authoringContext, workspace, candidate, entry, current);
    }

    // Readers own their short transactions. Holding one here while quality/default-lake
    // reads suspend it and acquire another connection can exhaust the pool per page.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DeliveryStatusView get(String tenantId, String actorId, UUID modelSpecId, String environment, UUID candidateId) {
        Selection selection = select(tenantId, actorId, modelSpecId, environment, candidateId);
        ModelSpecView model = selection.model();
        AuthoringContextView authoringContext = selection.authoringContext();
        WorkbenchView workspace = selection.workspace();
        EntryView entry = selection.entry();
        CandidateView selectedCandidate = selection.candidate();
        boolean current = selection.current();
        List<DeliveryAction> allowed = selectedCandidate == null ? List.of() : nullSafe(candidates.allowedActionsForRead(tenantId, actorId, model.planId(), selectedCandidate.id()));
        List<ActionView> deliveryActions = allowed.stream().map(action -> candidateAction(action, selectedCandidate)).toList();
        List<ActionView> workspaceActions = nullSafe(workspace == null ? null : workspace.allowedActions()).stream()
            .map(action -> workspaceAction(action, selectedCandidate)).toList();
        List<ActionView> authoringActions = nullSafe(authoringContext.allowedActions()).stream().map(action -> new ActionView(action.name(), true, null, model.id(), model.revision())).toList();
        List<ActionView> actions = java.util.stream.Stream.of(authoringActions, workspaceActions, deliveryActions)
            .flatMap(List::stream).collect(java.util.stream.Collectors.toMap(ActionView::code, action -> action, (first, ignored) -> first, java.util.LinkedHashMap::new))
            .values().stream().toList();
        boolean canMaintainDelivery = candidates.canMaintainForRead(tenantId, actorId, model.planId());
        CandidateQualityRuleContextService.CandidateQualityContextView qualityContext = selectedCandidate == null || !current || qualityContexts == null
            ? null : qualityContexts.context(selectedCandidate, null);
        actions = withQualityAction(actions, qualityContext, selectedCandidate, canMaintainDelivery);
        ServingSyncView servingView = serving.get(tenantId, model.id());
        List<StepView> steps = List.of(
            step("materialization", materialization(selectedCandidate, current), current, selectedCandidate),
            qualityStep(selectedCandidate, workspace, current),
            step("publication", publication(selectedCandidate, current), current, selectedCandidate),
            catalog(servingView, model, selectedCandidate, current, qualityContext),
            analysis(servingView, model, selectedCandidate, current)
        );
        return new DeliveryStatusView(model.id(), model.revision(), model.checksum(), model.planId(), selectedCandidate == null ? null : selectedCandidate.environment(),
            selectedCandidate == null ? null : new CandidateSummary(selectedCandidate.id(), selectedCandidate.version(), selectedCandidate.status().name(), entry.revision(), entry.checksum(), current, selectedCandidate.lastModifiedAt()),
            Instant.now(), recommended(selectedCandidate, current), workspace, wizard(authoringContext, selectedCandidate, workspace, current, actions, qualityContext, model, entry), steps, actions,
            modelingResult(model, authoringContext, selectedCandidate, workspace, entry, current, environment),
            current && canMaintainDelivery && qualityContext != null && qualityContext.assets().stream().anyMatch(asset -> model.id().equals(asset.modelSpecId()) && asset.datasetId() == null)
                ? new ActionView("REGISTER_DATA_ASSETS", true, null, selectedCandidate.id(), selectedCandidate.version())
                : current ? first(actions, "CONFIGURE_QUALITY_RULES", "RERUN_GOVERNANCE_QUALITY", "RUN_QUALITY", "SUBMIT_REVIEW", "APPROVE", "PUBLISH", "RETRY_PUBLICATION") : null);
    }

    private static String materialization(CandidateView candidate, boolean current) {
        if (candidate == null) return "NOT_STARTED";
        if (!current) return "UNKNOWN";
        return switch (candidate.status()) { case BUILDING -> "RUNNING"; case BUILD_FAILED -> "FAILED"; case BUILT, QUALITY_RUNNING, QUALITY_FAILED, QUALITY_PASSED, REVIEW_PENDING, APPROVED, PUBLISHING, PARTIAL, PUBLISHED -> "SUCCEEDED"; default -> "NOT_STARTED"; };
    }
    static StepView qualityStep(CandidateView candidate, WorkbenchView workspace, boolean current) {
        if (candidate == null) return step("quality", "NOT_STARTED", false, null);
        if (!current || workspace == null) return step("quality", "UNKNOWN", false, candidate);
        String state = switch (candidate.status()) { case QUALITY_RUNNING -> workspace.governanceQuality() != null && "MODEL_SPEC_GOVERNANCE_QUALITY_MISSING".equals(workspace.governanceQuality().code()) ? "WAITING_INPUT" : "RUNNING"; case QUALITY_FAILED -> "FAILED"; case QUALITY_PASSED, REVIEW_PENDING, APPROVED, PUBLISHING, PARTIAL, PUBLISHED -> governanceState(workspace); case BUILT -> "WAITING_INPUT"; default -> "NOT_STARTED"; };
        String reason = state.equals("SUCCEEDED") ? null : workspace.governanceQuality() == null ? "MODEL_DELIVERY_QUALITY_EVIDENCE_UNAVAILABLE" : workspace.governanceQuality().code();
        return new StepView("quality", state, reason, qualityMessage(state), candidate.version(), true, candidate.id().toString(), candidate.lastModifiedAt(), List.of());
    }
    static String governanceState(WorkbenchView workspace) {
        if (workspace == null) return "WAITING_INPUT";
        if (workspace.governanceQuality() == null || !workspace.governanceQuality().required()) return "SUCCEEDED";
        if (workspace.governanceQuality().passed()) return "SUCCEEDED";
        if ("MODEL_SPEC_GOVERNANCE_QUALITY_MISSING".equals(workspace.governanceQuality().code())) return "WAITING_INPUT";
        return switch (workspace.governanceQuality().state()) { case RUNNING -> "RUNNING"; case FAILED, STALE -> "FAILED"; default -> "WAITING_INPUT"; };
    }
    private static String publication(CandidateView candidate, boolean current) {
        if (candidate == null || !current) return candidate == null ? "NOT_STARTED" : "UNKNOWN";
        return switch (candidate.status()) { case PUBLISHING -> "RUNNING"; case PARTIAL -> "FAILED"; case PUBLISHED -> "SUCCEEDED"; case QUALITY_PASSED, REVIEW_PENDING, APPROVED -> "WAITING_INPUT"; default -> "NOT_STARTED"; };
    }
    private static StepView step(String key, String state, boolean current, CandidateView candidate) {
        String reason = current ? null : candidate == null ? "MODEL_DELIVERY_CANDIDATE_REQUIRED" : "MODEL_DELIVERY_EVIDENCE_STALE";
        String message = current ? stepMessage(key, state) : "当前模型版本没有匹配的交付证据";
        return new StepView(key, state, reason, message, candidate == null ? null : candidate.version(), current, candidate == null ? null : candidate.id().toString(), candidate == null ? null : candidate.lastModifiedAt(), List.of());
    }
    private static StepView catalog(
        ServingSyncView serving,
        ModelSpecView model,
        CandidateView candidate,
        boolean current,
        CandidateQualityRuleContextService.CandidateQualityContextView qualityContext
    ) {
        boolean published = current && matchesPublication(serving, model, candidate);
        List<CandidateQualityRuleContextService.QualityAssetView> assets = qualityContext == null ? List.of() : qualityContext.assets().stream()
            .filter(asset -> model.id().equals(asset.modelSpecId()) && model.revision() == asset.modelRevision())
            .toList();
        List<OutputView> outputs = assets.stream().map(asset -> {
            boolean registered = asset.configurationBlockerCode() == null || !"QUALITY_DATASET_REGISTRATION_MISSING".equals(asset.configurationBlockerCode());
            String state = registered ? "SUCCEEDED" : "NOT_STARTED";
            String code = registered ? null : asset.configurationBlockerCode();
            String resourceId = asset.datasetId() == null ? null : asset.datasetId().toString();
            return new OutputView(resourceId, state, code, registered ? "资产已登记" : "资产尚未登记", current, null);
        }).toList();
        if (outputs.isEmpty() && published) {
            String datasetId = physicalAssetId(serving);
            boolean registered = datasetId != null && serving.catalogAssetKey() != null;
            outputs = List.of(new OutputView(datasetId, registered ? "SUCCEEDED" : "NOT_STARTED", registered ? null : "MODEL_DELIVERY_CATALOG_NOT_REGISTERED", registered ? "资产已登记" : "资产尚未登记", true, serving.updatedAt()));
        }
        boolean matched = current && (!outputs.isEmpty());
        boolean registered = matched && outputs.stream().allMatch(output -> "SUCCEEDED".equals(output.state()));
        boolean stale = candidate != null && !current;
        String state = stale ? "UNKNOWN" : registered ? "SUCCEEDED" : "NOT_STARTED";
        String code = stale ? "MODEL_DELIVERY_EVIDENCE_STALE" : registered ? null : outputs.stream().map(OutputView::reasonCode).filter(java.util.Objects::nonNull).findFirst().orElse("MODEL_DELIVERY_CATALOG_NOT_REGISTERED");
        String datasetId = outputs.isEmpty() ? null : outputs.get(0).resourceId();
        return new StepView("catalog", state, code, registered ? "资产已登记" : "资产尚未登记", null, matched, datasetId, published ? serving.updatedAt() : null, outputs);
    }
    private static StepView analysis(ServingSyncView serving, ModelSpecView model, CandidateView candidate, boolean current) {
        boolean matched = current && matchesPublication(serving, model, candidate);
        var physical = serving.servingRef();
        var published = serving.latestPublishedRef();
        boolean ready = serving.servingReady() && physical != null && published != null
            && physical.modelSpecId().equals(published.modelSpecId())
            && physical.modelRevision() == published.modelRevision()
            && physical.modelChecksum().equals(published.modelChecksum())
            && physical.implementationRevision() == published.implementationRevision()
            && physical.implementationChecksum().equals(published.implementationChecksum())
            && physical.candidateId().equals(published.candidateId());
        // A serving relation is physical evidence; only a completed semantic sync proves analysis readiness.
        boolean stale = !matched && (published != null || (candidate != null && !current));
        String state = !matched ? (stale ? "UNKNOWN" : "NOT_STARTED") : switch (java.util.Objects.toString(serving.syncStatus(), "")) {
            case "SYNCED" -> ready ? "SUCCEEDED" : "WAITING_INPUT";
            case "SYNC_FAILED" -> "FAILED";
            case "SYNC_PENDING" -> "RUNNING";
            case "NOT_REGISTERED" -> "NOT_STARTED";
            default -> "UNKNOWN";
        };
        String code = !matched ? (stale ? "MODEL_DELIVERY_EVIDENCE_STALE" : "MODEL_DELIVERY_PUBLICATION_REQUIRED")
            : "SUCCEEDED".equals(state) ? null
            : "WAITING_INPUT".equals(state) ? "MODEL_DELIVERY_SERVING_RELATION_NOT_READY"
            : "UNKNOWN".equals(state) ? "MODEL_DELIVERY_ANALYSIS_STATUS_UNKNOWN"
            : serving.lastSyncError();
        String message = switch (state) {
            case "SUCCEEDED" -> "分析准备已完成";
            case "FAILED" -> "分析准备失败";
            case "RUNNING" -> "分析准备处理中";
            case "WAITING_INPUT" -> "等待物理关系就绪";
            case "NOT_STARTED" -> "尚未开始分析准备";
            default -> "暂无当前分析准备证据";
        };
        String datasetId = physicalAssetId(serving);
        return new StepView("analysis", state, code, message, null, matched, datasetId, serving.updatedAt(), List.of(new OutputView(datasetId, state, code, message, matched, serving.updatedAt())));
    }
    static boolean matchesPublication(ServingSyncView serving, ModelSpecView model, CandidateView candidate) {
        var published = serving.latestPublishedRef();
        return published != null && published.modelSpecId().equals(model.id()) && published.modelRevision() == model.revision() && published.modelChecksum().equals(model.checksum()) && (candidate == null || published.candidateId().equals(candidate.id()));
    }
    private static String physicalAssetId(ServingSyncView serving) {
        if (serving.latestPublishedRef() != null && serving.latestPublishedRef().physicalAssetId() != null) return serving.latestPublishedRef().physicalAssetId().toString();
        return serving.servingRef() == null || serving.servingRef().physicalAssetId() == null ? null : serving.servingRef().physicalAssetId().toString();
    }
    private static String qualityMessage(String state) { return switch (state) { case "SUCCEEDED" -> "质量检查已通过"; case "RUNNING" -> "质量检查处理中"; case "FAILED" -> "质量检查未通过"; case "WAITING_INPUT" -> "等待配置或执行质量检查"; default -> "尚未开始质量检查"; }; }
    private static String stepMessage(String key, String state) {
        String subject = switch (key) { case "materialization" -> "物化"; case "publication" -> "发布"; default -> "交付"; };
        return switch (state) { case "SUCCEEDED" -> subject + "已完成"; case "RUNNING" -> subject + "处理中"; case "FAILED" -> subject + "失败"; case "WAITING_INPUT" -> "等待" + subject; default -> "尚未开始" + subject; };
    }
    private static String recommended(CandidateView candidate, boolean current) {
        if (candidate == null || !current) return "implementation";
        return "verification";
    }
    private static List<WizardPageView> wizard(AuthoringContextView context, CandidateView candidate, WorkbenchView workspace, boolean current, List<ActionView> actions, CandidateQualityRuleContextService.CandidateQualityContextView qualityContext, ModelSpecView model, EntryView entry) {
        boolean editModel = nullSafe(context.allowedActions()).stream().anyMatch(action -> action.name().equals("EDIT_MODEL") || action.name().equals("FORK_DRAFT"));
        boolean editImplementation = nullSafe(context.allowedActions()).stream().anyMatch(action -> action.name().equals("EDIT_IMPLEMENTATION") || action.name().equals("SAVE") || action.name().equals("VALIDATE") || action.name().equals("COMMIT"));
        boolean forkRequired = context.publishedForkRequired() && nullSafe(context.allowedActions()).stream().anyMatch(action -> action.name().equals("FORK_DRAFT"));
        ActionView definition = !editModel ? null : forkRequired ? action("FORK_DRAFT", actions) : new ActionView("SAVE_DEFINITION", true, null, null, null);
        ActionView implementation = context.implementation() != null && context.openDraft() == null
            ? new ActionView("NEXT", true, null, null, null)
            : first(actions, "COMMIT", "VALIDATE", "EDIT_IMPLEMENTATION", "SAVE");
        ModelingResultView result = modelingResult(model, context, candidate, workspace, entry, current, null);
        ActionView releaseAction = first(actions, "PUBLISH", "APPROVE", "SUBMIT_REVIEW", "RETRY_PUBLICATION");
        ActionView verification = releaseAction != null ? releaseAction : "SUCCEEDED".equals(result.state())
            ? new ActionView("RETURN_TO_MODELS", true, null, null, null)
            : candidate == null ? first(actions, "CREATE_CANDIDATE")
            : !current ? first(actions, "REFRESH_CANDIDATE", "CREATE_REPLACEMENT_CANDIDATE", "REMATERIALIZE")
            : verificationAction(candidate, actions);
        boolean verificationEditable = current || verification != null;
        return List.of(
            new WizardPageView("definition", true, editModel, editModel ? null : "MODEL_AUTHORING_READONLY", definition),
            new WizardPageView("implementation", true, editImplementation, editImplementation ? null : "MODEL_AUTHORING_READONLY", implementation),
            new WizardPageView("verification", true, verificationEditable, verificationEditable ? null : candidate == null ? "MODEL_DELIVERY_CANDIDATE_REQUIRED" : "MODEL_DELIVERY_EVIDENCE_STALE", verification),
            new WizardPageView("delivery", true, false, "MODEL_DATA_MODULE_REQUIRED", null)
        );
    }

    private static List<ActionView> withQualityAction(
        List<ActionView> actions,
        CandidateQualityRuleContextService.CandidateQualityContextView qualityContext,
        CandidateView candidate,
        boolean canMaintainDelivery
    ) {
        if (qualityContext == null || candidate == null || qualityContext.primaryAction() == null) return actions;
        String code = qualityContext.primaryAction().code();
        if ("NONE".equals(code) || ("RUN_QUALITY".equals(code) && action(code, actions) == null)) return actions;
        if (("CONFIGURE_QUALITY_RULES".equals(code) || "RERUN_GOVERNANCE_QUALITY".equals(code)) && !canMaintainDelivery) return actions;
        if (action(code, actions) != null) return actions;
        return java.util.stream.Stream.concat(actions.stream(), java.util.stream.Stream.of(
            new ActionView(code, true, qualityContext.primaryAction().reasonCode(), candidate.id(), candidate.version())
        )).toList();
    }

    private static ActionView qualityPrimary(
        CandidateQualityRuleContextService.CandidateQualityContextView qualityContext,
        List<ActionView> actions,
        CandidateView candidate
    ) {
        if (qualityContext == null || qualityContext.primaryAction() == null) return null;
        String code = qualityContext.primaryAction().code();
        if ("CONFIGURE_QUALITY_RULES".equals(code) || "RERUN_GOVERNANCE_QUALITY".equals(code)) return action(code, actions);
        if ("RUN_QUALITY".equals(code) && action("RUN_QUALITY", actions) != null) return action("RUN_QUALITY", actions);
        return null;
    }

    private static ActionView verificationAction(CandidateView candidate, List<ActionView> actions) {
        return switch (candidate.status()) {
            case DRAFT -> first(actions, "START_BUILD", "REFRESH_CANDIDATE");
            case BUILD_FAILED -> first(actions, "RETRY_BUILD", "REFRESH_CANDIDATE");
            default -> null;
        };
    }

    private static ActionView first(List<ActionView> actions, String... codes) {
        for (String code : codes) {
            ActionView match = action(code, actions);
            if (match != null) return match;
        }
        return null;
    }

    private static ActionView action(String code, List<ActionView> actions) {
        return actions.stream().filter(action -> action.code().equals(code)).findFirst().orElse(null);
    }

    private static ActionView candidateAction(DeliveryAction action, CandidateView candidate) {
        return new ActionView(action.name(), true, null, candidate.id(), candidate.version());
    }

    private static ActionView workspaceAction(WorkspaceAction action, CandidateView candidate) {
        return new ActionView(action.name(), true, null, candidate == null ? null : candidate.id(), candidate == null ? null : candidate.version());
    }

    private static boolean implementationMatches(EntryView entry, WorkbenchView workspace, AuthoringContextView context) {
        if (entry.implementationId() == null) return true;
        if (context.implementation() == null || !entry.implementationId().equals(context.implementation().id())) return false;
        Integer pinnedRevision = nullSafe(workspace == null ? null : workspace.entryEvidence()).stream()
            .filter(evidence -> entry.id().equals(evidence.candidateEntryId()))
            .map(com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryEvidenceView::implementationRevision)
            .filter(java.util.Objects::nonNull).findFirst().orElse(null);
        return pinnedRevision == null || pinnedRevision == context.implementation().implementationRevision();
    }

    private static <T> List<T> nullSafe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static boolean selectedQualityPassed(CandidateView candidate) { return candidate != null && candidate.status() == DeliveryStatus.QUALITY_PASSED; }
    static ModelingResultView modelingResult(ModelSpecView model, AuthoringContextView context, CandidateView candidate,
        WorkbenchView workspace, EntryView entry, boolean current, String requestedEnvironment) {
        var implementation = context.implementation();
        var evidence = nullSafe(workspace == null ? null : workspace.entryEvidence()).stream()
            .filter(item -> model.id().equals(item.modelSpecId()) && entry != null && entry.id().equals(item.candidateEntryId()))
            .findFirst().orElse(null);
        boolean matches = current && implementation != null && evidence != null &&
            evidence.modelRevision() == model.revision() && evidence.implementationRevision() != null &&
            evidence.implementationRevision() == implementation.implementationRevision();
        boolean verified = matches && evidence.relationState() == ModelReleaseCandidateContract.RelationEvidenceState.VERIFIED &&
            "BUILT".equals(evidence.runStatus()) && evidence.pipelineRunGroupId() != null && evidence.targetRelation() != null;
        String state = verified ? "SUCCEEDED" : candidate == null ? "NOT_STARTED" : !current ? "UNKNOWN" :
            candidate.status() == DeliveryStatus.BUILDING ? "RUNNING" : candidate.status() == DeliveryStatus.BUILD_FAILED ? "FAILED" : "UNKNOWN";
        boolean schemaOnly = ModelSchemaOnlySupport.isSchemaOnly(implementation);
        return new ModelingResultView(state, verified ? null : "MODEL_MATERIALIZATION_EVIDENCE_REQUIRED", model.id(), model.revision(), model.checksum(),
            implementation == null ? null : implementation.implementationRevision(), implementation == null ? null : implementation.implementationChecksum(),
            schemaOnly ? "SCHEMA_ONLY" : "DATA_BUILD", candidate == null ? requestedEnvironment : candidate.environment(),
            candidate == null ? null : candidate.id(), evidence == null ? null : evidence.pipelineRunGroupId(),
            evidence == null ? null : evidence.targetRelation(), matches, evidence == null ? null : evidence.observedAt());
    }
    public record PublishedReleaseView(UUID releaseId, int modelRevision, String environment, Instant publishedAt) {}
    public record WorkbenchSummaryView(UUID modelSpecId, int modelRevision, String modelChecksum, String readState, String reasonCode,
        ModelingResultView build, String publishedReadState, PublishedReleaseView published, List<String> waitingFor,
        ModelCurrentProgress progress) {
        public WorkbenchSummaryView(UUID modelSpecId, int modelRevision, String modelChecksum, String readState, String reasonCode,
            ModelingResultView build, String publishedReadState, PublishedReleaseView published, List<String> waitingFor) {
            this(modelSpecId, modelRevision, modelChecksum, readState, reasonCode, build,
                publishedReadState, published, waitingFor, null);
        }
        public WorkbenchSummaryView withProgress(ModelCurrentProgress value) {
            return new WorkbenchSummaryView(modelSpecId, modelRevision, modelChecksum, readState, reasonCode,
                build, publishedReadState, published, waitingFor, value);
        }
        public WorkbenchSummaryView {
            waitingFor = waitingFor == null ? List.of() : List.copyOf(waitingFor);
        }
    }
    public record ModelingResultView(String state, String reasonCode, UUID modelSpecId, int modelRevision, String modelChecksum,
        Integer implementationRevision, String implementationChecksum, String buildMode, String environment, UUID candidateId,
        UUID runGroupId, String targetRelation, boolean matchesCurrentTarget, Instant observedAt) {}

    public record DeliveryStatusView(UUID modelSpecId, int modelRevision, String modelChecksum, UUID planId, String environment, CandidateSummary candidate, Instant observedAt, String recommendedStep, WorkbenchView workspace, List<WizardPageView> wizard, List<StepView> steps, List<ActionView> actions, ModelingResultView modelingResult, ActionView dataPrimaryAction) {}
    public record CandidateSummary(UUID id, int version, String status, int entryRevision, String entryChecksum, boolean matchesCurrentModel, Instant updatedAt) {}
    public record WizardPageView(String key, boolean canView, boolean canEdit, String reasonCode, ActionView primaryAction) {}
    public record StepView(String key, String state, String reasonCode, String message, Integer evidenceRevision, boolean matchesCurrentTarget, String resourceId, Instant updatedAt, List<OutputView> outputs) { public StepView { outputs = List.copyOf(outputs == null ? List.of() : outputs); } }
    public record OutputView(String resourceId, String state, String reasonCode, String message, boolean matchesCurrentTarget, Instant updatedAt) {}
    public record ActionView(String code, boolean enabled, String reasonCode, UUID targetId, Integer expectedVersion) {}
}
