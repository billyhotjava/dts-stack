package com.yuzhi.dts.platform.service.modeling.imports.preview;

import com.yuzhi.dts.platform.service.modeling.ModelPhysicalWriterService;
import static com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Action.BLOCKED;
import static com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Action.CONFLICT;
import static com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind.BAD_REQUEST;
import static com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind.NOT_FOUND;
import static com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Kind.UNPROCESSABLE;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.platform.service.modeling.ModelExecutionTargetSourceFence;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector.CanonicalIssue;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector.DependencyTarget;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector.ProjectRequest;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector.Projection;
import com.yuzhi.dts.platform.service.modeling.ModelPackageCanonicalProjector.SourceTarget;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.CreateModelSpecCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.DimensionDefinitionRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.StandardBinding;
import com.yuzhi.dts.platform.service.modeling.ModelSpecSnapshotCodec;
import com.yuzhi.dts.platform.service.modeling.imports.ModelImportLimits;
import com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPayloadCodec;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPayloadCodec.SanitizedPayload;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.ApplyPlan;
import com.yuzhi.dts.platform.service.modeling.imports.apply.ModelSpecImportApplyPlanContract.Candidate;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.ModelPackage;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.PackageModel;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceNode;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceRef;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SqlArtifact;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.TechnicalNode;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Action;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ConversionMode;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.ModelSpecImportPreviewException;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewContext;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewIssue;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewItem;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewRequest;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.FieldResolution;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewResponse;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewRunResponse;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.PreviewSummary;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.RunStatus;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.Severity;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewContract.SemanticOverride;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewCommitPort.PreviewAuditOutcome;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewCommitPort.PreviewAuditFacts;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewCommitPort.PreviewFailureFact;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportSemanticOverrideResolver.ResolvedSemanticOverride;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.DomainBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.ModelOwnershipSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PersistedItem;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PersistedRun;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.PlanSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportPreviewRepository.SourceBindingSnapshot;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.DriftAction;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.DriftDecision;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.FieldConflict;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.DriftInput;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.MappingPin;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.RenameMapping;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportReconciliationContract.TechnicalPin;
import com.yuzhi.dts.platform.service.modeling.imports.reconciliation.ModelSpecImportThreeWayReconciler;
import com.yuzhi.dts.platform.service.modeling.imports.validator.ModelPackageValidator;
import com.yuzhi.dts.platform.service.modeling.imports.validator.ModelPackageValidator.ModelPackageValidationException;
import com.yuzhi.dts.platform.service.modeling.warehouse.CatalogDomainResolutionPort;
import com.yuzhi.dts.platform.service.modeling.warehouse.CatalogDomainResolutionPort.DomainResolution;
import com.yuzhi.dts.platform.service.modeling.warehouse.SourceReferenceResolver;
import com.yuzhi.dts.platform.service.modeling.warehouse.SourceReferenceResolver.AccessContext;
import com.yuzhi.dts.platform.service.modeling.warehouse.SourceReferenceResolver.ResolvedSource;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanAuthorizationGuard;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.LifecycleStatus;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceFreshness;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceLocator;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceType;
import com.yuzhi.dts.platform.service.modeling.dbtdraft.DbtImplementationDraftCorrelation;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Builds persisted, recoverable model-package previews without mutating modeling truth.
 *
 * <p>All target UUIDs, actor facts, plan permissions and source versions are resolved on
 * the server. The request mappings are comparison hints only.
 */
@Service
public class ModelSpecImportPreviewService {

    private static final Logger LOG = LoggerFactory.getLogger(ModelSpecImportPreviewService.class);

    @Autowired(required = false)
    private ModelImportDepartmentNames departmentNames;
    @Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.imports.ModelImportRetentionPolicy retention = new com.yuzhi.dts.platform.service.modeling.imports.ModelImportRetentionPolicy();
    private static final Set<LifecycleStatus> IMPORTABLE_LIFECYCLES = Set.of(
        LifecycleStatus.DRAFT,
        LifecycleStatus.BASELINE_READY,
        LifecycleStatus.DESIGNING,
        LifecycleStatus.VALIDATING,
        LifecycleStatus.READY_TO_PUBLISH
    );
    private static final Set<String> AUDIT_RECOVERY_ACTIONS = Set.of(
        "REUPLOAD",
        "COMPLETE_MAPPING",
        "INCLUDE_DEPENDENCY",
        "RESOLVE_CONFLICT",
        "REAUTHORIZE",
        "REFRESH_PREVIEW",
        "RETRY",
        "OPEN_MODEL",
        "CONTACT_ADMIN",
        "NONE"
    );
    private static final Set<String> MODEL_SPEC_SNAPSHOT_ENVELOPE_FIELDS = Set.of(
        "contractVersion",
        "id",
        "status",
        "revision",
        "checksum",
        "createdAt",
        "updatedAt",
        "compatibilityMode",
        "legacyRefs",
        "idempotencyKey"
    );
    private static final Comparator<PreviewIssue> ISSUE_ORDER = Comparator.comparing(
        PreviewIssue::severity
    )
        .thenComparing(PreviewIssue::code, Comparator.nullsFirst(String::compareTo))
        .thenComparing(PreviewIssue::fieldPath, Comparator.nullsFirst(String::compareTo))
        .thenComparing(PreviewIssue::modelUniqueId, Comparator.nullsFirst(String::compareTo));

    private final ModelSpecImportPreviewRepository repository;
    private final ModelSpecImportPreviewCommitPort commits;
    private final CatalogDomainResolutionPort domainResolver;
    private final SourceReferenceResolver sourceResolver;
    private final WarehousePlanActorProvider actorProvider;
    private final WarehousePlanAuthorizationGuard authorizationGuard;
    private final ObjectMapper objectMapper;
    private final ModelPackageCanonicalProjector canonicalProjector;
    private final ModelSpecImportApplyPayloadCodec applyPayloadCodec;
    private ModelPackageValidator packageValidator;
    private final ModelSpecImportThreeWayReconciler threeWayReconciler;
    private final ModelSpecSnapshotCodec modelSpecSnapshotCodec;

    @Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.ModelExecutionTargetSourceFence executionTargetFence;

    @Autowired(required = false)
    private ModelSpecImportKeyMappingService keyMappings;

    @Autowired(required = false)
    private ModelImportDownstreamAssets downstreamAssets;

    @Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.OdsTemplateService odsTemplates;

    /** Server-staged packages may exceed the 16 MiB browser default up to the configured package-bytes limit. */
    @Autowired(required = false)
    void setImportLimits(ModelImportLimits limits) {
        this.packageValidator = new ModelPackageValidator(
            objectMapper,
            limits.get(ModelImportLimits.Limit.PACKAGE_BYTES)
        );
    }
    private final ModelSpecImportSemanticOverrideResolver semanticOverrideResolver =
        new ModelSpecImportSemanticOverrideResolver();
    private final String serverTenantId;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.modeling.imports.proof.ModelSpecImportInspectionProofCodec inspectionProofCodec;

    @Autowired
    public ModelSpecImportPreviewService(
        ModelSpecImportPreviewRepository repository,
        ModelSpecImportPreviewCommitPort commits,
        CatalogDomainResolutionPort domainResolver,
        SourceReferenceResolver sourceResolver,
        WarehousePlanActorProvider actorProvider,
        WarehousePlanAuthorizationGuard authorizationGuard,
        ObjectMapper objectMapper,
        ModelPackageCanonicalProjector canonicalProjector,
        ModelSpecImportApplyPayloadCodec applyPayloadCodec,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String serverTenantId
    ) {
        this(
            repository,
            commits,
            domainResolver,
            sourceResolver,
            actorProvider,
            authorizationGuard,
            objectMapper,
            canonicalProjector,
            applyPayloadCodec,
            serverTenantId,
            Clock.systemUTC()
        );
    }

    ModelSpecImportPreviewService(
        ModelSpecImportPreviewRepository repository,
        CatalogDomainResolutionPort domainResolver,
        SourceReferenceResolver sourceResolver,
        WarehousePlanActorProvider actorProvider,
        WarehousePlanAuthorizationGuard authorizationGuard,
        ObjectMapper objectMapper,
        ModelPackageCanonicalProjector canonicalProjector,
        ModelSpecImportApplyPayloadCodec applyPayloadCodec,
        String serverTenantId,
        Clock clock
    ) {
        this(
            repository,
            (run, items, facts) -> repository.save(run, items),
            domainResolver,
            sourceResolver,
            actorProvider,
            authorizationGuard,
            objectMapper,
            canonicalProjector,
            applyPayloadCodec,
            serverTenantId,
            clock
        );
    }

    ModelSpecImportPreviewService(
        ModelSpecImportPreviewRepository repository,
        ModelSpecImportPreviewCommitPort commits,
        CatalogDomainResolutionPort domainResolver,
        SourceReferenceResolver sourceResolver,
        WarehousePlanActorProvider actorProvider,
        WarehousePlanAuthorizationGuard authorizationGuard,
        ObjectMapper objectMapper,
        ModelPackageCanonicalProjector canonicalProjector,
        ModelSpecImportApplyPayloadCodec applyPayloadCodec,
        String serverTenantId,
        Clock clock
    ) {
        this.repository = repository;
        this.commits = commits;
        this.domainResolver = domainResolver;
        this.sourceResolver = sourceResolver;
        this.actorProvider = actorProvider;
        this.authorizationGuard = authorizationGuard;
        this.objectMapper = objectMapper;
        this.canonicalProjector = canonicalProjector;
        this.applyPayloadCodec = applyPayloadCodec;
        this.packageValidator = new ModelPackageValidator(objectMapper);
        this.threeWayReconciler = new ModelSpecImportThreeWayReconciler(objectMapper);
        this.modelSpecSnapshotCodec = new ModelSpecSnapshotCodec(objectMapper);
        this.serverTenantId = requireText(serverTenantId, "MODEL_IMPORT_SERVER_TENANT_REQUIRED", "缺少租户信息，请重新登录后再试");
        this.clock = clock;
    }

    /** Restore only server-held inputs, then issue a current actor-bound inspection proof after plan authorization. */
    public PreviewRequest repreviewRequest(UUID runId, List<FieldResolution> choices) {
        var run = repository.findRun(serverTenantId, runId).orElseThrow(ModelSpecImportPreviewService::notFound);
        PlanSnapshot plan = repository.findPlan(serverTenantId, run.planId()).orElseThrow(ModelSpecImportPreviewService::notFound);
        authorizationGuard.requirePlanMaintenance(plan.header(), actorProvider.currentActor());
        var saved = repository.findRepreviewInput(serverTenantId, runId).orElseThrow(() ->
            new ModelSpecImportPreviewException("MODEL_IMPORT_PREVIEW_EXPIRED", "原预览已过期，请重新选择导入包", ModelSpecImportPreviewContract.Kind.UNPROCESSABLE, null));
        if (saved.settings() == null || !saved.settings().isObject()) {
            throw new ModelSpecImportPreviewException("MODEL_IMPORT_REPREVIEW_CONTEXT_UNAVAILABLE",
                "该历史预览没有保存完整配置，请重新选择原导入包生成预览", ModelSpecImportPreviewContract.Kind.UNPROCESSABLE, null);
        }
        if (inspectionProofCodec == null) throw new IllegalStateException("导入检查组件未配置，请联系管理员");
        try {
            PreviewRequest original = objectMapper.treeToValue(saved.settings(), PreviewRequest.class);
            if (original.context() == null || !run.planId().equals(original.context().planId())) {
                throw new IllegalStateException("保存的预览与数仓规划不一致，请重新预览");
            }
            ModelPackage modelPackage = packageValidator.parseAndValidate(objectMapper.writeValueAsBytes(saved.modelPackage()));
            var proof = inspectionProofCodec.issue(modelPackage);
            fieldResolutions(choices == null ? List.of() : choices);
            Map<List<String>, FieldResolution> merged = new LinkedHashMap<>();
            original.fieldResolutions().forEach(choice -> merged.put(List.of(choice.dbtUniqueId(), choice.path()), choice));
            if (choices != null) choices.forEach(choice -> merged.put(List.of(choice.dbtUniqueId(), choice.path()), choice));
            return new PreviewRequest(saved.modelPackage(), proof.inspectionProof(), original.context(), original.selectedUniqueIds(),
                original.semanticOverrides(), original.renameMappings(), null, List.copyOf(merged.values()));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("无法恢复之前的预览内容，请重新上传模型包", invalid);
        }
    }

    public PreviewResponse preview(PreviewRequest request) {
        ValidatedInput validated = validateRequest(request);
        WarehousePlanActor actor = actorProvider.currentActor();
        PlanSnapshot plan = repository
            .findPlan(serverTenantId, validated.planId())
            .orElseThrow(ModelSpecImportPreviewService::notFound);
        authorizationGuard.requirePlanMaintenance(plan.header(), actor);
        requireImportable(plan);
        requireRenameOwnership(validated, plan);
        ValidatedInput input = withDeclaredRenames(validated, plan);

        ResolvedContext context = resolveContext(input, plan, actor);
        PreviewBuild preview = buildPreview(input, plan, actor, context);
        persist(input, plan, actor, preview, request);
        rememberKeyMappings(input, request, actor);
        return new PreviewResponse(
            preview.runId(),
            preview.previewHash(),
            preview.applyPayload().checksum(),
            preview.status(),
            preview.expiresAt(),
            preview.summary(),
            preview.items()
        );
    }

    /** Models this project imported into the plan earlier that the package no longer carries (Q4 = A: report only). */
    private List<String> notIncluded(PlanSnapshot plan, ModelPackage modelPackage) {
        String projectKey = modelPackage.dbt() == null ? null : modelPackage.dbt().projectName();
        if (projectKey == null || projectKey.isBlank()) {
            return List.of();
        }
        Set<String> packaged = new HashSet<>();
        safe(modelPackage.models()).forEach(model -> packaged.add(model.dbtUniqueId()));
        safe(modelPackage.technicalNodes()).forEach(node -> packaged.add(node.dbtUniqueId()));
        return repository
            .findActiveImportedModelIds(serverTenantId, plan.id(), projectKey)
            .stream()
            .filter(id -> !packaged.contains(id))
            .sorted()
            .toList();
    }

    /** Remembering confirmed key mappings is a convenience for re-import; it never fails the preview. */
    private void rememberKeyMappings(ValidatedInput input, PreviewRequest request, WarehousePlanActor actor) {
        if (keyMappings == null) {
            return;
        }
        try {
            keyMappings.remember(
                input.planId(),
                input.modelPackage(),
                input.domainMappings(),
                request.context() == null ? null : request.context().keyMappings(),
                actor == null ? null : actor.ownerId()
            );
        } catch (RuntimeException exception) {
            LOG.warn("Model import key mappings could not be remembered: {}", exception.getClass().getSimpleName());
        }
    }

    /** Current and incoming SQL of one item, for a side-by-side comparison loaded on demand (S106 F5-T01). */
    public record SqlComparison(String dbtUniqueId, String currentSql, String incomingSql, boolean incomingAvailable) {}

    public SqlComparison sqlComparison(UUID runId, String dbtUniqueId) {
        get(runId);
        ModelSpecImportPreviewRepository.StoredApplyPlan stored = repository
            .findApplyPlan(serverTenantId, runId)
            .orElseThrow(ModelSpecImportPreviewService::notFound);
        Candidate candidate = stored.applyPlan() == null
            ? null
            : stored.applyPlan().candidates().stream().filter(item -> item.dbtUniqueId().equals(dbtUniqueId)).findFirst().orElse(null);
        if (candidate == null) throw notFound();
        String current = candidate.targetModelSpecId() == null || candidate.expectedModelRevision() <= 0
            ? null
            : repository.findCurrentModelSql(serverTenantId, candidate.targetModelSpecId()).orElse(null);
        String incoming = null;
        if (stored.applyPayloadJson() != null) {
            try {
                JsonNode payload = objectMapper.readTree(stored.applyPayloadJson());
                for (String collection : List.of("models", "technicalNodes")) {
                    for (JsonNode node : payload.path(collection)) {
                        if (dbtUniqueId.equals(node.path("dbtUniqueId").asText(null))) incoming = node.path("sql").path("effectiveSql").asText(null);
                    }
                }
            } catch (JsonProcessingException unreadable) {
                incoming = null;
            }
        }
        return new SqlComparison(dbtUniqueId, current, incoming, stored.applyPayloadJson() != null);
    }

    public PreviewRunResponse get(UUID runId) {
        if (runId == null) {
            throw notFound();
        }
        ModelSpecImportPreviewRepository.StoredRun run = repository.findRun(serverTenantId, runId).orElseThrow(
            ModelSpecImportPreviewService::notFound
        );
        PlanSnapshot plan = repository.findPlan(serverTenantId, run.planId()).orElseThrow(ModelSpecImportPreviewService::notFound);
        authorizationGuard.requirePlanRead(plan.header(), actorProvider.currentActor());
        RunStatus status = run.expiresAt() == null || !run.expiresAt().isAfter(clock.instant())
            ? RunStatus.EXPIRED
            : run.status();
        return new PreviewRunResponse(
            run.id(),
            run.planId(),
            run.previewHash(),
            run.applyPayloadChecksum(),
            status,
            run.expiresAt(),
            run.summary(),
            run.items()
        );
    }

    private ValidatedInput validateRequest(PreviewRequest request) {
        if (request == null || request.modelPackage() == null || !request.modelPackage().isObject()) {
            throw badRequest("MODEL_PACKAGE_SCHEMA_INVALID", "模型包格式不正确，请重新上传", null);
        }
        if (request.context() == null || request.context().planId() == null) {
            throw badRequest("MODEL_IMPORT_CONVERSION_BLOCKED", "缺少数仓规划，请先选择导入所属部门", null);
        }
        ModelPackage modelPackage;
        try {
            modelPackage = packageValidator.parseAndValidate(objectMapper.writeValueAsBytes(request.modelPackage()));
        } catch (ModelPackageValidationException exception) {
            List<PreviewIssue> details = exception
                .issues()
                .stream()
                .map(issue ->
                    new PreviewIssue(
                        issue.code(),
                        Severity.ERROR,
                        issue.fieldPath(),
                        null,
                        issue.message(),
                        issue.recoveryAction()
                    )
                )
                .sorted(ISSUE_ORDER)
                .toList();
            String code = details.isEmpty() ? "MODEL_PACKAGE_SCHEMA_INVALID" : details.getFirst().code();
            String message = details.isEmpty() ? "模型包校验未通过" : details.getFirst().message();
            throw badRequest(code, message, details);
        } catch (JsonProcessingException exception) {
            throw badRequest("MODEL_PACKAGE_SCHEMA_INVALID", "模型包内容无法读取，请重新上传", null);
        }

        Map<String, PackageModel> inspectedModels = new TreeMap<>();
        for (PackageModel model : safe(modelPackage.models())) {
            inspectedModels.put(model.dbtUniqueId(), model);
        }
        Map<String, SemanticOverride> semanticOverrides = semanticOverrideResolver.index(
            request.semanticOverrides(),
            inspectedModels
        );
        Map<String, PackageModel> models = new TreeMap<>();
        Map<String, List<StandardBinding>> standardBindings = new TreeMap<>();
        Map<String, ModelBusinessContext> businessContexts = new TreeMap<>();
        inspectedModels.forEach((uniqueId, inspected) -> {
            ResolvedSemanticOverride resolved = semanticOverrideResolver.resolve(
                inspected,
                ModelImportDimensionSelection.apply(inspected, semanticOverrides.get(uniqueId), request.context())
            );
            models.put(uniqueId, resolved.model());
            standardBindings.put(uniqueId, resolved.standardBindings());
            businessContexts.put(
                uniqueId,
                new ModelBusinessContext(resolved.businessProcessId(), resolved.dataMartId(), resolved.subjectDomainId(), resolved.domainId())
            );
        });
        TreeSet<String> selected = new TreeSet<>();
        for (String uniqueId : safe(request.selectedUniqueIds())) {
            if (uniqueId != null && !uniqueId.isBlank()) {
                selected.add(uniqueId.trim());
            }
        }
        if (selected.isEmpty()) {
            selected.addAll(models.keySet());
        }
        List<String> unknown = selected.stream().filter(uniqueId -> !models.containsKey(uniqueId)).toList();
        if (!unknown.isEmpty()) {
            throw badRequest(
                "MODEL_IMPORT_DEPENDENCY_MISSING",
                "所选模型不在模型包中",
                List.of(
                    issue(
                        "MODEL_IMPORT_DEPENDENCY_MISSING",
                        "$.selectedUniqueIds",
                        null,
                        "所选模型不在模型包中：" + String.join(", ", unknown),
                        "只选择模型包中已通过校验的模型"
                    )
                )
            );
        }
        Map<String, String> renameSourcesByTarget = validateRenameMappings(
            request.renameMappings(),
            inspectedModels,
            selected
        );
        PreviewContext context = request.context();
        return new ValidatedInput(
            modelPackage,
            context.planId(),
            List.copyOf(selected),
            normalizedHints(context.domainMappings()),
            normalizedHints(context.sourceMappings()),
            models,
            Map.copyOf(standardBindings),
            Map.copyOf(businessContexts),
            renameSourcesByTarget,
            Set.copyOf(semanticOverrides.keySet()),
            fieldResolutions(request.fieldResolutions())
        );
    }

    /** S106 F5-T02: per model, the governance field paths the operator resolved, KEEP_CURRENT or ACCEPT_INCOMING. */
    private static Map<String, Map<String, String>> fieldResolutions(List<FieldResolution> requested) {
        Map<String, Map<String, String>> result = new LinkedHashMap<>();
        for (FieldResolution resolution : safe(requested)) {
            if (resolution == null || resolution.dbtUniqueId() == null || resolution.path() == null) continue;
            String choice = trim(resolution.resolution());
            if (!ModelSpecImportThreeWayReconciler.ACCEPT_INCOMING.equals(choice) && !ModelSpecImportThreeWayReconciler.KEEP_CURRENT.equals(choice)) {
                throw badRequest("MODEL_IMPORT_FIELD_RESOLUTION_INVALID", "字段处理方式只能是“保留平台值”或“采用包值”", null);
            }
            result.computeIfAbsent(resolution.dbtUniqueId(), ignored -> new LinkedHashMap<>()).put(resolution.path(), choice);
        }
        Map<String, Map<String, String>> immutable = new LinkedHashMap<>();
        result.forEach((id, choices) -> immutable.put(id, Map.copyOf(choices)));
        return Map.copyOf(immutable);
    }

    private Map<String, String> validateRenameMappings(
        List<RenameMapping> requested,
        Map<String, PackageModel> packageModels,
        Set<String> selected
    ) {
        Map<String, String> oldToNew;
        try {
            oldToNew = threeWayReconciler.validateRenameMappings(requested);
        } catch (IllegalArgumentException invalid) {
            throw badRequest("MODEL_IMPORT_RENAME_MAPPING_INVALID", invalid.getMessage(), null);
        }
        if (oldToNew.isEmpty()) return Map.of();
        TreeMap<String, String> sourceByTarget = new TreeMap<>();
        for (Map.Entry<String, String> mapping : oldToNew.entrySet()) {
            String oldUniqueId = mapping.getKey();
            String newUniqueId = mapping.getValue();
            boolean valid = packageModels.containsKey(newUniqueId) &&
                !packageModels.containsKey(oldUniqueId) &&
                selected.contains(newUniqueId) &&
                Objects.equals(dbtPackageIdentity(oldUniqueId), dbtPackageIdentity(newUniqueId));
            if (!valid) {
                throw badRequest(
                    "MODEL_IMPORT_RENAME_IDENTITY_INVALID",
                    "改名对应关系必须指向同一个 dbt 包中已选择的新模型",
                    Map.of("oldUniqueId", oldUniqueId, "newUniqueId", newUniqueId)
                );
            }
            sourceByTarget.put(newUniqueId, oldUniqueId);
        }
        return Map.copyOf(sourceByTarget);
    }

    private void requireRenameOwnership(ValidatedInput input, PlanSnapshot plan) {
        if (input.renameSourcesByTarget().isEmpty()) return;
        String projectKey = input.modelPackage().dbt() == null ? null : input.modelPackage().dbt().projectName();
        for (Map.Entry<String, String> mapping : input.renameSourcesByTarget().entrySet()) {
            ModelOwnershipSnapshot source = repository
                .findOwnership(serverTenantId, projectKey, mapping.getValue())
                .orElseThrow(() ->
                    badRequest(
                        "MODEL_IMPORT_RENAME_IDENTITY_INVALID",
                        "改名前的模型不属于当前部门的数仓规划",
                        mapping
                    )
                );
            if (!plan.id().equals(source.planId()) || repository.findOwnership(serverTenantId, projectKey, mapping.getKey()).isPresent()) {
                throw badRequest(
                    "MODEL_IMPORT_RENAME_IDENTITY_INVALID",
                    "改名后的模型已被占用，或改名前的模型属于其他部门的数仓规划",
                    mapping
                );
            }
        }
    }

    /**
     * S106 F5-T03: renames a package declares (meta.dts.previousKeys) join the operator's explicit mappings only when
     * unambiguous: exactly one former id is owned in this plan by the same dbt project, the new id is selected and not
     * owned yet, and no explicit mapping covers either side. Anything else imports as a new model, as before.
     */
    private ValidatedInput withDeclaredRenames(ValidatedInput input, PlanSnapshot plan) {
        String projectKey = input.modelPackage().dbt() == null ? null : input.modelPackage().dbt().projectName();
        if (projectKey == null || projectKey.isBlank()) return input;
        Map<String, String> merged = new TreeMap<>(input.renameSourcesByTarget());
        Set<String> usedSources = new HashSet<>(merged.values());
        boolean added = false;
        for (String target : input.selectedUniqueIds()) {
            PackageModel model = input.models().get(target);
            if (merged.containsKey(target) || model == null || model.semantics() == null || model.semantics().previousKeys().isEmpty()) continue;
            List<String> owned = model
                .semantics()
                .previousKeys()
                .stream()
                .map(String::trim)
                .distinct()
                .filter(old ->
                    !old.equals(target) &&
                    !input.models().containsKey(old) &&
                    !usedSources.contains(old) &&
                    Objects.equals(dbtPackageIdentity(old), dbtPackageIdentity(target))
                )
                .filter(old ->
                    repository.findOwnership(serverTenantId, projectKey, old).filter(owner -> plan.id().equals(owner.planId())).isPresent()
                )
                .toList();
            if (owned.size() != 1 || repository.findOwnership(serverTenantId, projectKey, target).isPresent()) continue;
            merged.put(target, owned.getFirst());
            usedSources.add(owned.getFirst());
            added = true;
        }
        if (!added) return input;
        return new ValidatedInput(
            input.modelPackage(),
            input.planId(),
            input.selectedUniqueIds(),
            input.domainMappings(),
            input.sourceMappings(),
            input.models(),
            input.standardBindings(),
            input.businessContexts(),
            Map.copyOf(merged),
            input.semanticOverrideIds(),
            input.fieldResolutions()
        );
    }

    private static String dbtPackageIdentity(String uniqueId) {
        if (uniqueId == null) return null;
        int first = uniqueId.indexOf('.');
        int second = first < 0 ? -1 : uniqueId.indexOf('.', first + 1);
        return second < 0 ? null : uniqueId.substring(0, second);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.service.modeling.ModelingSourceScopeGuard sourceScope;

    private ResolvedContext resolveContext(ValidatedInput input, PlanSnapshot plan, WarehousePlanActor actor) {
        List<ResolvedDomain> domains = repository
            .findPlatformDomainBindings()
            .stream()
            .map(this::resolveDomain)
            .sorted(Comparator.comparing(domain -> domain.domainId().toString()))
            .toList();
        AccessContext accessContext = new AccessContext(
            serverTenantId,
            actor == null ? null : actor.ownerId(),
            actor == null ? null : actor.ownerDepartmentId()
        );
        List<ResolvedBinding> sources = repository
            .findSourceBindings(serverTenantId, plan.id())
            .stream()
            .map(binding -> {
                sourceScope.requireSource(serverTenantId, plan.id(), parseSourceType(binding.sourceType()), parseLocator(binding.locatorJson()));
                return resolveSource(binding, accessContext);
            })
            .sorted(
                Comparator.comparing(ResolvedBinding::sourceType, Comparator.nullsLast(String::compareTo))
                    .thenComparing(ResolvedBinding::sourceId, Comparator.nullsLast(String::compareTo))
                    .thenComparing(binding -> binding.bindingId().toString())
            )
            .toList();
        // S106 F3-T03: platform columns of every bound catalog table, read once per preview.
        List<UUID> catalogTables = sources
            .stream()
            .filter(binding -> "CATALOG_TABLE".equals(binding.sourceType()))
            .map(binding -> uuidOrNull(binding.sourceId()))
            .filter(Objects::nonNull)
            .distinct()
            .toList();
        return new ResolvedContext(domains, sources, repository.findCatalogTableColumns(catalogTables));
    }

    private static UUID uuidOrNull(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private ResolvedDomain resolveDomain(DomainBindingSnapshot binding) {
        DomainResolution resolution = domainResolver.resolve(binding.domainId());
        return new ResolvedDomain(
            binding.domainId(),
            binding.confirmationStatus(),
            resolution == null || resolution.status() == null ? "MISSING" : resolution.status().name(),
            resolution == null ? null : resolution.code(),
            resolution == null ? null : resolution.name(),
            binding.lastValidatedAt()
        );
    }

    private ResolvedBinding resolveSource(SourceBindingSnapshot binding, AccessContext accessContext) {
        SourceType sourceType = parseSourceType(binding.sourceType());
        SourceLocator locator = parseLocator(binding.locatorJson());
        ResolvedSource resolution = sourceType == null
            ? ResolvedSource.providerError()
            : sourceResolver.resolve(sourceType, locator, accessContext);
        SourceReferenceResolver.ResolutionStatus status = resolution == null || resolution.status() == null
            ? SourceReferenceResolver.ResolutionStatus.PROVIDER_ERROR
            : resolution.status();
        String resolvedVersion = resolution == null ? null : resolution.resolvedVersion();
        SourceFreshness freshness;
        if (status != SourceReferenceResolver.ResolutionStatus.AVAILABLE || isBlank(resolvedVersion) || isBlank(binding.sourceVersion())) {
            freshness = SourceFreshness.UNKNOWN;
        } else if (binding.sourceVersion().equals(resolvedVersion)) {
            freshness = SourceFreshness.CURRENT;
        } else {
            freshness = SourceFreshness.STALE;
        }
        return new ResolvedBinding(
            binding.id(),
            binding.sourceType(),
            binding.sourceId(),
            locator == null ? null : locator.namespace(),
            locator == null ? null : locator.objectName(),
            locator == null ? null : locator.uniqueId(),
            binding.sourceVersion(),
            resolvedVersion,
            binding.confirmationStatus(),
            status.name(),
            freshness,
            status == SourceReferenceResolver.ResolutionStatus.AVAILABLE && resolution != null ? resolution.displayName() : null,
            binding.lastValidatedAt()
        );
    }

    private PreviewBuild buildPreview(
        ValidatedInput input,
        PlanSnapshot plan,
        WarehousePlanActor actor,
        ResolvedContext context
    ) {
        PackageGraph graph = PackageGraph.from(input.modelPackage());
        var assetLookup = downstreamAssets == null ? null : downstreamAssets.lookup(actor.ownerDepartmentId());
        Set<String> cycleNodes = graph.cycleNodes();
        Set<String> odsTemplateIds = input
            .models()
            .values()
            .stream()
            .filter(com.yuzhi.dts.platform.service.modeling.imports.OdsTemplatePackageImportSupport::isOdsTemplateModel)
            .map(PackageModel::dbtUniqueId)
            .collect(java.util.stream.Collectors.toSet());
        Map<String, TreeSet<String>> canonicalDependencies = new TreeMap<>();
        Map<String, TreeSet<String>> reachableSources = new TreeMap<>();
        for (String uniqueId : input.selectedUniqueIds()) {
            TreeSet<String> deps = new TreeSet<>(graph.canonicalDependencies(uniqueId, input.selectedUniqueIds()));
            deps.removeAll(odsTemplateIds);
            canonicalDependencies.put(uniqueId, deps);
            reachableSources.put(uniqueId, graph.reachableSources(uniqueId));
        }
        List<String> order = stableTopologicalOrder(input.selectedUniqueIds(), canonicalDependencies);

        Map<String, Long> outputCounts = order.stream().filter(id -> !odsTemplateIds.contains(id))
            .map(input.models()::get).filter(model -> !"ephemeral".equalsIgnoreCase(model.materialization()))
            .collect(java.util.stream.Collectors.groupingBy(ModelPackageCanonicalProjector::targetPhysicalName,
                java.util.stream.Collectors.counting()));
        var writers = repository.physicalWriters(List.copyOf(outputCounts.keySet()));
        List<PendingItem> pending = new ArrayList<>();
        Map<String, PendingItem> projectedDependencies = new HashMap<>();
        ModelSpecImportPreviewProgress.report(0, order.size());
        for (String uniqueId : order) {
            PackageModel model = input.models().get(uniqueId);
            PendingItem item = odsTemplateIds.contains(uniqueId)
                ? evaluateOdsTemplateItem(input, plan, context, model)
                : evaluateItem(
                    input,
                    plan,
                    context,
                    graph,
                    cycleNodes,
                    model,
                    canonicalDependencies.getOrDefault(uniqueId, new TreeSet<>()),
                    reachableSources.getOrDefault(uniqueId, new TreeSet<>()),
                    projectedDependencies,
                    assetLookup,
                    outputCounts,writers,
                    odsTemplateIds
                );
            pending.add(item);
            projectedDependencies.put(uniqueId, item);
            ModelSpecImportPreviewProgress.report(pending.size(), order.size());
        }
        List<String> absent = notIncluded(plan, input.modelPackage());
        Set<String> declared = new HashSet<>();
        safe(input.modelPackage().retirements()).forEach(retirement -> declared.add(retirement.dbtUniqueId()));
        PreviewSummary summary = summarize(pending).withPackageAbsences(
            absent.stream().filter(id -> !declared.contains(id)).toList(),
            absent.stream().filter(declared::contains).toList()
        );
        RunStatus status = summary.ready() > 0 ? RunStatus.PREVIEWED : RunStatus.BLOCKED;
        Instant createdAt = clock.instant();
        Instant expiresAt = createdAt.plus(retention.ttl());
        UUID runId = UUID.randomUUID();
        JsonNode contextSnapshot = contextSnapshot(plan, actor, context, pending);
        SanitizedPayload applyPayload = applyPayloadCodec.sanitize(input.modelPackage());
        List<Candidate> candidates = applyPlanCandidates(pending);
        String previewHash = previewHash(
            input,
            plan,
            actor,
            contextSnapshot,
            pending,
            applyPayload.checksum(),
            candidates
        );
        ApplyPlan applyPlan = buildApplyPlan(
            runId,
            plan.id(),
            previewHash,
            input.modelPackage().packageChecksum(),
            applyPayload.checksum(),
            pending,
            candidates
        );
        String applyPlanChecksum = applyPayloadCodec.checksum(objectMapper.valueToTree(applyPlan));
        List<PreviewItem> responseItems = pending
            .stream()
            .map(item ->
                new PreviewItem(
                    item.dbtUniqueId(),
                    item.action(),
                    item.conversionMode(),
                    item.proposedModelSpec(),
                    item.proposedImplementation(),
                    item.issues(),
                    item.changeSummary()
                )
            )
            .toList();
        return new PreviewBuild(
            runId,
            previewHash,
            status,
            createdAt,
            expiresAt,
            summary,
            responseItems,
            pending,
            contextSnapshot,
            applyPayload,
            applyPlan,
            applyPlanChecksum
        );
    }

    private PendingItem evaluateOdsTemplateItem(
        ValidatedInput input,
        PlanSnapshot plan,
        ResolvedContext context,
        PackageModel model
    ) {
        String projectKey = input.modelPackage().dbt() == null ? "default" : input.modelPackage().dbt().projectName();
        List<PreviewIssue> domainIssues = new ArrayList<>();
        ResolvedDomain domain = resolveDomainForModel(input, context.domains(), model, domainIssues);
        UUID domainId = domain == null ? null : domain.domainId();
        String ownerDept = plan == null || plan.header() == null ? null : plan.header().ownerDepartmentId();
        String packageChecksum = input.modelPackage().packageChecksum();
        Action action = Action.CREATE;
        int currentRevision = 0;
        int targetRevision = 1;
        com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.UpsertCommand extracted = null;
        com.yuzhi.dts.platform.service.modeling.OdsTemplateContract.OdsTemplateDiff diff = null;
        if (odsTemplates != null) {
            extracted = odsTemplates.extractCommand(
                serverTenantId,
                model,
                projectKey,
                packageChecksum,
                null,
                plan == null ? null : plan.id(),
                domainId,
                ownerDept,
                "preview"
            );
            diff = odsTemplates.previewDiffAgainstStored(
                serverTenantId,
                model,
                projectKey,
                plan == null ? null : plan.id(),
                domainId,
                ownerDept
            );
            if (diff.fromRevision() > 0) {
                currentRevision = diff.fromRevision();
                if (diff.toRevision() == diff.fromRevision()) {
                    action = Action.SKIP;
                    targetRevision = currentRevision;
                } else {
                    action = Action.UPDATE;
                    targetRevision = diff.toRevision();
                }
            }
        }
        String tableName = extracted != null ? extracted.tableName() : model.name();
        String schemaName = extracted != null ? extracted.schemaName() : "public";
        ObjectNode proposedSpec = objectMapper.createObjectNode();
        proposedSpec.put("kind", "ODS_TEMPLATE");
        proposedSpec.put("packageKey", projectKey);
        proposedSpec.put("tableName", tableName);
        proposedSpec.put("schemaName", schemaName);
        if (domainId != null) proposedSpec.put("domainId", domainId.toString());
        if (extracted != null) {
            proposedSpec.put("displayName", extracted.displayName());
            if (extracted.description() != null) proposedSpec.put("description", extracted.description());
            proposedSpec.set("columns", objectMapper.valueToTree(extracted.columns()));
            proposedSpec.set("primaryKeys", objectMapper.valueToTree(extracted.primaryKeys()));
        }
        ObjectNode proposedImpl = objectMapper.createObjectNode();
        proposedImpl.put("mode", "ODS_TEMPLATE");
        proposedImpl.put("noWarehouseDdl", true);
        ObjectNode dependencyProjection = objectMapper.createObjectNode();
        dependencyProjection.set("canonicalDependencies", objectMapper.createArrayNode());
        dependencyProjection.set("technicalPathNodes", objectMapper.createArrayNode());
        dependencyProjection.set("sourceNodes", objectMapper.createArrayNode());
        dependencyProjection.set("sourceNodeBindings", objectMapper.createObjectNode());
        ObjectNode evidence = objectMapper.createObjectNode();
        evidence.put(com.yuzhi.dts.platform.service.modeling.imports.OdsTemplatePackageImportSupport.EVIDENCE_ODS_TEMPLATE_KEY, true);
        evidence.put("packageKey", projectKey);
        evidence.put("tableName", tableName);
        evidence.put("schemaName", schemaName);
        if (plan != null && plan.id() != null) evidence.put("planId", plan.id().toString());
        if (domainId != null) evidence.put("domainId", domainId.toString());
        if (ownerDept != null) evidence.put("ownerDept", ownerDept);
        if (packageChecksum != null) evidence.put("packageChecksum", packageChecksum);
        String checksum = checksumModelSpecProjection(proposedSpec);
        ObjectNode changeSummary = diff == null ? null : objectMapper.valueToTree(diff);
        UUID templateTargetId = UUID.nameUUIDFromBytes(
            ("ods-template:" + serverTenantId + ":" + projectKey + ":" + tableName).getBytes(java.nio.charset.StandardCharsets.UTF_8)
        );
        return new PendingItem(
            model.dbtUniqueId(),
            action,
            ConversionMode.DBT_BACKED,
            proposedSpec,
            proposedImpl,
            List.of(),
            checksum,
            null,
            currentRevision == 0 ? null : currentRevision,
            dependencyProjection,
            objectMapper.createArrayNode(),
            "ods-template:" + projectKey + ":" + tableName,
            checksum,
            model.sql() == null ? checksum : model.sql().effectiveSqlChecksum(),
            templateTargetId,
            targetRevision,
            targetRevision,
            currentRevision,
            null,
            null,
            currentRevision,
            null,
            ModelType.SOURCE,
            objectMapper.createObjectNode(),
            evidence,
            changeSummary
        );
    }

    private PendingItem evaluateItem(
        ValidatedInput input,
        PlanSnapshot plan,
        ResolvedContext context,
        PackageGraph graph,
        Set<String> cycleNodes,
        PackageModel model,
        TreeSet<String> dependencies,
        TreeSet<String> sourceNodeIds,
        Map<String, PendingItem> projectedDependencies,
        ModelImportDownstreamAssets.Lookup assetLookup,
        Map<String,Long> outputCounts, Map<String,ModelPhysicalWriterService.Owners> writers,
        Set<String> odsTemplateIds
    ) {
        List<PreviewIssue> issues = new ArrayList<>();
        // S106 F5-T03: a rename keeps the model; its identity moves from the former id to this one at apply.
        String renameSourceUniqueId = input.renameSourcesByTarget().get(model.dbtUniqueId());
        boolean renamed = renameSourceUniqueId != null;
        if (renamed) {
            issues.add(
                new PreviewIssue(
                    "MODEL_IMPORT_RENAMED",
                    Severity.WARNING,
                    "$.renameMappings",
                    model.dbtUniqueId(),
                    "将把 " + renameSourceUniqueId + " 的模型身份迁移到 " + model.dbtUniqueId() + "，模型及其历史保持不变",
                    "确认这是同一个模型改名；如不是，请移除该改名声明（previousKeys）或映射"
                )
            );
        }
        ConversionMode conversionMode = conversionMode(model);
        if (conversionMode == ConversionMode.BLOCKED) {
            issues.add(
                issue(
                    "MODEL_IMPORT_CONVERSION_BLOCKED",
                    "$.package.models[" + model.dbtUniqueId() + "].conversion",
                    model.dbtUniqueId(),
                    "模型包把这个模型标记为无法转换",
                    "补全模型的业务说明信息，或把它只作为技术节点保留"
                )
            );
        }

        ResolvedDomain domain = resolveDomainForModel(input, context.domains(), model, issues);
        TreeMap<String, UUID> sourceNodeBindings = new TreeMap<>();
        List<ResolvedBinding> bindings = resolveSourcesForModel(
            input,
            context.sources(),
            graph,
            model,
            sourceNodeIds,
            issues,
            sourceNodeBindings
        );
        addExecutionTargetIssues(plan, model, bindings, issues);
        addSourceColumnIssues(input, context, graph, model, bindings, sourceNodeBindings, issues);

        Set<String> selected = new HashSet<>(input.selectedUniqueIds());
        List<String> unselectedDependencies = graph
            .canonicalDependencies(model.dbtUniqueId(), input.models().keySet())
            .stream()
            .filter(dependency -> !odsTemplateIds.contains(dependency))
            .filter(dependency -> !selected.contains(dependency))
            .toList();
        if (!unselectedDependencies.isEmpty()) {
            issues.add(
                issue(
                    "MODEL_IMPORT_DEPENDENCY_MISSING",
                    "$.selectedUniqueIds",
                    model.dbtUniqueId(),
                    "依赖的上游模型没有一起选择：" + String.join(", ", unselectedDependencies),
                    "请把依赖的上游模型一起选上"
                )
            );
        }
        Set<String> reachable = graph.reachableNodes(model.dbtUniqueId());
        List<String> reachableCycles = cycleNodes.stream().filter(reachable::contains).sorted().toList();
        if (!reachableCycles.isEmpty()) {
            issues.add(
                issue(
                    "MODEL_IMPORT_DEPENDENCY_CYCLE",
                    "$.package.models[" + model.dbtUniqueId() + "].dependencies",
                    model.dbtUniqueId(),
                    "模型之间存在循环依赖：" + String.join(" -> ", reachableCycles),
                    "去掉 dbt 模型之间的循环依赖后重新生成模型包"
                )
            );
        }
        addReverseLayerIssues(model, dependencies, input.models(), issues);
        addPackageIssues(input.modelPackage(), model.dbtUniqueId(), issues);
        List<String> blockedDependencies = dependencies
            .stream()
            .filter(dependency -> {
                PendingItem upstream = projectedDependencies.get(dependency);
                return upstream != null && (upstream.action() == BLOCKED || upstream.action() == CONFLICT);
            })
            .sorted()
            .toList();
        if (!blockedDependencies.isEmpty()) {
            issues.add(
                issue(
                    "MODEL_IMPORT_DEPENDENCY_BLOCKED",
                    "$.package.models[" + model.dbtUniqueId() + "].dependencies",
                    model.dbtUniqueId(),
                    "依赖的上游模型无法导入：" + String.join(", ", blockedDependencies),
                    "先解决上游模型的问题，再导入这个模型"
                )
            );
        }

        ArrayNode sourceProjection = sourceProjection(bindings);
        String projectKey = input.modelPackage().dbt() == null ? null : input.modelPackage().dbt().projectName();
        String expectedOwnerIdentity = "dbt:" + projectKey + ":" + model.dbtUniqueId();
        String ownedUniqueId = renamed ? renameSourceUniqueId : model.dbtUniqueId();
        ModelOwnershipSnapshot current = repository
            .findOwnership(serverTenantId, projectKey, ownedUniqueId)
            .orElse(null);
        String output = ModelPackageCanonicalProjector.targetPhysicalName(model);
        var owner = writers.get(output);
        boolean physicalConflict = !"ephemeral".equalsIgnoreCase(model.materialization()) &&
            (outputCounts.getOrDefault(output,0L)>1 || (owner!=null && owner.occupiedByOther(current==null ? null : current.modelSpecId())));
        if (physicalConflict) {
            issues.add(issue(ModelPhysicalWriterService.CONFLICT, "config.alias", model.dbtUniqueId(),
                "输出名 " + output + " 与其他写入方冲突", ModelPhysicalWriterService.RECOVERY));
        }
        // Preserve an existing model's immutable historical pin without resolving the definition head.
        DimensionDefinitionRef dimensionDefinitionRef = current != null && current.currentDimensionDefinitionId() != null
            ? new DimensionDefinitionRef(current.currentDimensionDefinitionId(), current.currentDimensionDefinitionRevision())
            : null;
        // Count once: the generation keys both the target model id and the create idempotency key.
        int retiredGenerations = retiredGenerations(serverTenantId, input.modelPackage(), model);
        Projection canonical = canonicalProjector.project(
            new ProjectRequest(
                plan.id(),
                domain == null ? null : domain.domainId(),
                input.modelPackage().dbt() == null ? null : input.modelPackage().dbt().projectName(),
                model,
                true,
                canonicalSources(model, bindings, input.sourceMappings()),
                canonicalDependencies(dependencies, projectedDependencies, input.models()),
                dimensionDefinitionRef,
                input.standardBindings().getOrDefault(model.dbtUniqueId(), List.of()),
                input.businessContexts().getOrDefault(model.dbtUniqueId(), ModelBusinessContext.EMPTY).businessProcessId(),
                input.businessContexts().getOrDefault(model.dbtUniqueId(), ModelBusinessContext.EMPTY).dataMartId(),
                input.businessContexts().getOrDefault(model.dbtUniqueId(), ModelBusinessContext.EMPTY).subjectDomainId(),
                technicalClosureChecksum(input.modelPackage(), graph.technicalPathNodes(model.dbtUniqueId())),
                retiredGenerations
            )
        );
        String expectedOwnership = canonical.modelSpecCommand().implementationMode().name();
        // A node owned by another warehouse plan (another department's public layer) cannot be settled by a
        // conflict choice: apply rejects both keeping and replacing it. Block it and name the owning department.
        boolean ownedByOtherPlan = current != null && !plan.id().equals(current.planId());
        boolean ownershipConflict = current != null &&
            (ownedByOtherPlan || !expectedOwnership.equals(current.ownership()));
        addCanonicalIssues(model, canonical.issues(), issues);
        JsonNode proposedModelSpec = ModelImportClassificationFloor.incomingProjection(model, canonical.modelSpecProjection());
        JsonNode incomingModelSpec = proposedModelSpec;
        JsonNode proposedImplementation = canonical.implementationProjection();
        String modelSpecChecksum = canonical.modelSpecChecksum();
        DriftDecision reconciliation = null;
        JsonNode currentModelSpec = null;
        if (current != null && !ownershipConflict && canonical.implementationChecksum() != null) {
            currentModelSpec = repository
                .findCurrentModelSpecSnapshot(serverTenantId, current.modelSpecId(), current.currentRevision())
                .orElse(null);
            if (currentModelSpec == null) {
                issues.add(
                    issue(
                        "MODEL_IMPORT_CURRENT_SNAPSHOT_MISSING",
                        "$.package.models[" + model.dbtUniqueId() + "]",
                        model.dbtUniqueId(),
                        "找不到该模型当前版本的记录",
                        "打开对应模型修复版本记录后再重新导入"
                    )
                );
            } else {
                reconciliation = threeWayReconciler.evaluate(
                    new DriftInput(
                        repository
                            .findLatestMergeCheckpoint(
                                serverTenantId,
                                plan.id(),
                                current.modelSpecId(),
                                current.implementationId(),
                                projectKey,
                                ownedUniqueId
                            )
                            .orElse(null),
                        new TechnicalPin(current.implementationRevision(), current.currentImplementationChecksum()),
                        canonical.implementationChecksum(),
                        new MappingPin(current.currentRevision(), current.currentChecksum()),
                        currentModelSpec,
                        proposedModelSpec,
                        input.semanticOverrideIds().contains(model.dbtUniqueId()),
                        input.fieldResolutions().getOrDefault(model.dbtUniqueId(), Map.of())
                    )
                );
                proposedModelSpec = reconciliation.proposedModelSpec();
                if (reconciliation.action() == DriftAction.CONFLICT) {
                    issues.add(
                        issue(
                            "MODEL_IMPORT_" + reconciliation.reasonCode(),
                            "$.package.models[" + model.dbtUniqueId() + "]",
                            model.dbtUniqueId(),
                            "平台上的模型已经改过，和导入包不一致，不能直接覆盖",
                            "请在“冲突处理”中选择：保留当前、采用导入版本或取消该对象"
                        )
                    );
                } else if (reconciliation.action() == DriftAction.BLOCKED_REMAP) {
                    issues.add(
                        issue(
                            "MODEL_IMPORT_BLOCKED_REMAP",
                            "$.package.models[" + model.dbtUniqueId() + "]",
                            model.dbtUniqueId(),
                            "上次导入之后，平台上的模型版本又有变化",
                            "重新核对模型的对应关系后再导入"
                        )
                    );
                }
            }
        }
        proposedModelSpec = restoreDraftDimensionPins(current, proposedModelSpec, incomingModelSpec);
        proposedModelSpec = completeUnboundDimensionBinding(current, proposedModelSpec, incomingModelSpec);
        proposedModelSpec = preserveUpdateCoalescedFields(currentModelSpec, proposedModelSpec);
        issues.addAll(ModelImportClassificationFloor.projectionIssues(model, proposedModelSpec));
        if (current != null) {
            addCanonicalIssues(model, canonicalProjector.validateModelSpecProjection(proposedModelSpec), issues);
        }
        if (modelSpecChecksum != null) {
            modelSpecChecksum = checksumModelSpecProjection(proposedModelSpec);
            if (
                current != null &&
                currentModelSpec != null &&
                equivalentIgnoringFieldOrder(currentModelSpec, proposedModelSpec)
            ) {
                modelSpecChecksum = current.currentChecksum();
            }
        }
        // Editing model semantics leaves the imported implementation pinned to the prior model
        // revision. Reconciliation owns mapping revalidation; this is not a change of ownership.
        boolean implementationMappingChanged = current != null &&
        (
            current.implementationModelRevision() != current.currentRevision() ||
            !Objects.equals(current.implementationModelChecksum(), current.currentChecksum())
        );
        boolean modelChanged = current != null && !Objects.equals(current.currentChecksum(), modelSpecChecksum);
        boolean implementationChanged = current != null &&
        !Objects.equals(current.currentImplementationChecksum(), canonical.implementationChecksum());
        boolean effectiveSqlChanged = current != null &&
        conversionMode == ConversionMode.DBT_BACKED &&
        !Objects.equals(current.effectiveSqlChecksum(), canonical.effectiveSqlChecksum());
        // PUBLISHED models take the import as a new DRAFT revision (see ModelSpecApplicationService.reviseImportedPublished).
        boolean archived = current != null && "ARCHIVED".equals(current.currentModelStatus());
        if (archived) {
            issues.add(issue("MODEL_IMPORT_MODEL_ARCHIVED", "$.package.models[" + model.dbtUniqueId() + "]",
                model.dbtUniqueId(), "该模型已归档，无法导入", "请从本次导入范围移除该模型"));
        }
        boolean modelStatusConflict = current != null &&
        !archived &&
        !"DRAFT".equals(current.currentModelStatus()) &&
        !("PUBLISHED".equals(current.currentModelStatus()) && "DBT_MANAGED".equals(current.ownership())) &&
        (modelChanged || implementationChanged || effectiveSqlChanged || implementationMappingChanged);
        if (ownershipConflict) {
            issues.add(ownershipIssue(serverTenantId, model, plan, current, expectedOwnership, ownedByOtherPlan));
        }

        if (modelStatusConflict) {
            issues.add(
                issue(
                    "MODEL_IMPORT_MODEL_STATUS_READONLY",
                    "$.package.models[" + model.dbtUniqueId() + "]",
                    model.dbtUniqueId(),
                    "已有模型不是草稿状态，导入不能直接修改它",
                    "先为该模型新建草稿版本，或删除已有模型，再导入修改"
                )
            );
        }

        // S106 Q1: a model the operator transferred to platform maintenance is never overwritten by
        // re-import; it surfaces as a conflict (KEEP_CURRENT by default, ACCEPT_INCOMING restores offline).
        boolean platformMaintainedConflict = current != null && current.platformMaintained();
        if (platformMaintainedConflict) {
            issues.add(
                issue(
                    "MODEL_IMPORT_PLATFORM_MAINTAINED",
                    "$.package.models[" + model.dbtUniqueId() + "]",
                    model.dbtUniqueId(),
                    "该模型已转为平台维护，重导不会自动覆盖",
                    "选择“保留当前”跳过；选择“采用导入版本”将以包内容覆盖并恢复为离线维护"
                )
            );
        }
        List<PreviewIssue> orderedIssues = issues.stream().distinct().sorted(ISSUE_ORDER).toList();
        Action action;
        if (archived || physicalConflict || ownedByOtherPlan || (renamed && current == null)) {
            action = BLOCKED;
        } else if (
            platformMaintainedConflict ||
            ownershipConflict ||
            modelStatusConflict ||
            (reconciliation != null && reconciliation.action() == DriftAction.CONFLICT)
        ) {
            action = CONFLICT;
        } else if (reconciliation != null && reconciliation.action() == DriftAction.BLOCKED_REMAP) {
            action = BLOCKED;
        } else if (orderedIssues.stream().anyMatch(issue -> issue.severity() == Severity.ERROR)) {
            action = BLOCKED;
        } else if (current == null) {
            action = Action.CREATE;
        } else if (reconciliation != null) {
            action = switch (reconciliation.action()) {
                case SKIP -> modelChanged || implementationChanged || effectiveSqlChanged || implementationMappingChanged
                    ? Action.UPDATE
                    : Action.SKIP;
                case UPDATE -> Action.UPDATE;
                case CONFLICT -> CONFLICT;
                case BLOCKED_REMAP -> BLOCKED;
            };
        } else if (
            !implementationMappingChanged &&
            Objects.equals(current.currentChecksum(), modelSpecChecksum) &&
            Objects.equals(current.currentImplementationChecksum(), canonical.implementationChecksum()) &&
            (
                conversionMode != ConversionMode.DBT_BACKED ||
                Objects.equals(current.effectiveSqlChecksum(), canonical.effectiveSqlChecksum())
            )
        ) {
            action = Action.SKIP;
        } else {
            action = Action.UPDATE;
        }
        // The identity move happens only when the candidate is applied, so an unchanged renamed model still updates.
        if (renamed && action == Action.SKIP) {
            action = Action.UPDATE;
        }
        if (action == BLOCKED || action == CONFLICT) {
            conversionMode = ConversionMode.BLOCKED;
        }

        ObjectNode dependencyProjection = objectMapper.createObjectNode();
        dependencyProjection.set("canonicalDependencies", objectMapper.valueToTree(dependencies));
        dependencyProjection.set("technicalPathNodes", objectMapper.valueToTree(graph.technicalPathNodes(model.dbtUniqueId())));
        dependencyProjection.set("sourceNodes", objectMapper.valueToTree(sourceNodeIds));
        // Apply turns these into binding-pinned dbt source definitions for the model's technical closure.
        dependencyProjection.set("sourceNodeBindings", objectMapper.valueToTree(sourceNodeBindings));
        ObjectNode evidence = evidenceProjection(canonical, orderedIssues);
        if (current != null) evidence.put("expectedMaintainedBy", current.maintainedBy());
        // S106 F5-T02: the package's governance values become the next merge base once this candidate is applied.
        evidence.set("incomingBusiness", ModelSpecImportThreeWayReconciler.businessSnapshot(objectMapper, incomingModelSpec));
        if (reconciliation != null) {
            evidence.put("reconciliationAction", reconciliation.action().name());
            evidence.put("reconciliationReason", reconciliation.reasonCode());
            evidence.put("mappingRevalidationRequired", reconciliation.mappingRevalidationRequired());
        }
        if (renamed) {
            evidence.put("renameSourceUniqueId", renameSourceUniqueId);
            evidence.put("renameTargetUniqueId", model.dbtUniqueId());
        }
        return new PendingItem(
            model.dbtUniqueId(),
            action,
            conversionMode,
            proposedModelSpec,
            proposedImplementation,
            orderedIssues,
            modelSpecChecksum,
            current == null ? null : current.modelSpecId(),
            current == null ? null : current.currentRevision(),
            dependencyProjection,
            sourceProjection,
            expectedOwnerIdentity,
            canonical.implementationChecksum(),
            canonical.effectiveSqlChecksum(),
            targetModelSpecId(plan, input.modelPackage(), model, current, current == null ? retiredGenerations : 0),
            targetRevision(current, modelSpecChecksum),
            targetImplementationRevision(current, canonical.implementationChecksum()),
            current == null ? 0 : current.currentRevision(),
            current == null ? null : current.currentChecksum(),
            current == null ? null : current.currentModelStatus(),
            current == null ? 0 : current.implementationRevision(),
            current == null ? null : current.currentImplementationChecksum(),
            canonical.modelSpecCommand().modelType(),
            objectMapper.valueToTree(canonical.artifact()),
            evidence,
            withDownstream(withGovernanceConflicts(
                current == null || currentModelSpec == null
                    ? null
                    : ModelSpecImportChangeSummary.summarize(
                        objectMapper,
                        currentModelSpec,
                        proposedModelSpec,
                        !Objects.equals(current.currentImplementationChecksum(), canonical.implementationChecksum())
                    ),
                reconciliation == null ? List.of() : reconciliation.fieldConflicts()
            ), current, plan, assetLookup)
        );
    }

    /**
     * S106 F5-T01: when a re-import removes fields or changes their types, the models depending on this one are listed:
     * by name within the plan (published ones marked), as a count elsewhere so other plans' models are not disclosed.
     */
    private ObjectNode withDownstream(ObjectNode summary, ModelOwnershipSnapshot current, PlanSnapshot plan,
        ModelImportDownstreamAssets.Lookup assets) {
        return ModelImportDownstreamSummary.append(summary, current, plan, repository, serverTenantId, assets);
    }

    /** Governance fields both sides changed travel with the persisted change summary, so a restored preview shows them. */
    private ObjectNode withGovernanceConflicts(ObjectNode summary, List<FieldConflict> conflicts) {
        if (conflicts.isEmpty()) return summary;
        ObjectNode result = summary == null ? objectMapper.createObjectNode() : summary;
        ArrayNode entries = result.putArray("governanceConflicts");
        for (FieldConflict conflict : conflicts) {
            ObjectNode entry = entries.addObject();
            entry.put("path", conflict.path());
            entry.set("current", conflict.current());
            entry.set("incoming", conflict.incoming());
            entry.put("resolution", conflict.resolution());
        }
        return result;
    }

    private List<SourceTarget> canonicalSources(
        PackageModel model,
        List<ResolvedBinding> bindings,
        Map<String, String> sourceMappings
    ) {
        return bindings
            .stream()
            .map(binding ->
                new SourceTarget(
                    binding.bindingId(),
                    "DBT_NODE".equals(binding.sourceType()) ? "DBT_MODEL" : "TABLE",
                    binding.sourceId(),
                    sourceLayer(model, binding, sourceMappings),
                    binding.resolvedVersion()
                )
            )
            .toList();
    }

    private static String sourceLayer(
        PackageModel model,
        ResolvedBinding binding,
        Map<String, String> sourceMappings
    ) {
        if (model.semantics() == null) {
            return null;
        }
        return safe(model.semantics().sourceRefs())
            .stream()
            .filter(ref ->
                ref != null &&
                (
                    sameHint(sourceMappings.get(ref.ref()), binding.bindingId().toString()) ||
                    sameHint(ref.ref(), binding.sourceId()) ||
                    sameHint(ref.ref(), binding.objectName()) ||
                    sameHint(ref.ref(), binding.dbtUniqueId())
                )
            )
            .map(SourceRef::layer)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);
    }

    private static List<DependencyTarget> canonicalDependencies(
        Collection<String> dependencies,
        Map<String, PendingItem> projectedDependencies,
        Map<String, PackageModel> models
    ) {
        return dependencies
            .stream()
            .map(uniqueId -> {
                PendingItem item = projectedDependencies.get(uniqueId);
                PackageModel dependency = models.get(uniqueId);
                ModelType type = item == null ? parseModelType(dependency) : item.modelType();
                if (item == null) {
                    return new DependencyTarget(uniqueId, null, 0, null, 0, null, type);
                }
                return new DependencyTarget(
                    uniqueId,
                    item.targetModelSpecId(),
                    item.targetRevision(),
                    item.modelSpecChecksum(),
                    item.targetImplementationRevision(),
                    item.implementationChecksum(),
                    type
                );
            })
            .toList();
    }

    private static void addCanonicalIssues(
        PackageModel model,
        List<CanonicalIssue> canonicalIssues,
        List<PreviewIssue> issues
    ) {
        canonicalIssues.forEach(item -> {
            boolean draftOwnership = item.severity() == com.yuzhi.dts.platform.service.modeling.ModelSpecContract.IssueSeverity.WARNING;
            issues.add(new PreviewIssue(
                item.code(), draftOwnership ? Severity.WARNING : Severity.ERROR,
                "$.package.models[" + model.dbtUniqueId() + "]." + item.field(), model.dbtUniqueId(), item.message(),
                draftOwnership ? "可先创建草稿，稍后完善业务归属" : "修正模型的元数据后重新生成模型包"
            ));
        });
    }

    /**
     * Digest of the STG/ephemeral models and macros this model's SQL runs through. Null when there are none, which
     * keeps the implementation checksum of self-contained models unchanged.
     */
    static String technicalClosureChecksum(ModelPackage modelPackage, java.util.Collection<String> technicalPathNodes) {
        if (technicalPathNodes == null || technicalPathNodes.isEmpty()) return null;
        Map<String, String> checksums = new java.util.HashMap<>();
        for (var node : modelPackage.technicalNodes() == null ? List.<com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.TechnicalNode>of() : modelPackage.technicalNodes()) {
            if (node != null && node.dbtUniqueId() != null) {
                checksums.put(node.dbtUniqueId(), node.sql() == null ? "" : Objects.toString(node.sql().effectiveSqlChecksum(), ""));
            }
        }
        StringBuilder closure = new StringBuilder();
        new java.util.TreeSet<>(technicalPathNodes).forEach(id -> closure.append(id).append('=').append(checksums.getOrDefault(id, "")).append('\n'));
        return com.yuzhi.dts.platform.service.modeling.imports.checksum.ModelPackageChecksum.sha256Text(closure.toString());
    }

    private int retiredGenerations(String serverTenantId, ModelPackage modelPackage, PackageModel model) {
        String projectKey = modelPackage.dbt() == null ? "" : modelPackage.dbt().projectName();
        return repository.retiredGenerations(serverTenantId, projectKey, model.dbtUniqueId());
    }

    /**
     * Generation 0 keeps the original deterministic identity; each import reset starts a new generation so the
     * re-imported model never reuses a retired model id.
     */
    static UUID targetModelSpecId(
        PlanSnapshot plan,
        ModelPackage modelPackage,
        PackageModel model,
        ModelOwnershipSnapshot current,
        int retiredGenerations
    ) {
        if (current != null) {
            return current.modelSpecId();
        }
        String projectKey = modelPackage.dbt() == null ? "" : modelPackage.dbt().projectName();
        String identity = plan.tenantId() + ":" + plan.id() + ":" + projectKey + ":" + model.dbtUniqueId() +
            (retiredGenerations > 0 ? ":generation:" + retiredGenerations : "");
        return UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static int targetRevision(ModelOwnershipSnapshot current, String proposedChecksum) {
        if (current == null) {
            return 1;
        }
        return Objects.equals(current.currentChecksum(), proposedChecksum)
            ? current.currentRevision()
            : current.currentRevision() + 1;
    }

    private static int targetImplementationRevision(ModelOwnershipSnapshot current, String proposedChecksum) {
        if (current == null) {
            return 1;
        }
        return Objects.equals(current.currentImplementationChecksum(), proposedChecksum)
            ? current.implementationRevision()
            : current.implementationRevision() + 1;
    }

    private static ModelType parseModelType(PackageModel model) {
        try {
            return model == null || model.semantics() == null || model.semantics().modelType() == null
                ? null
                : ModelType.valueOf(model.semantics().modelType().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private ResolvedDomain resolveDomainForModel(
        ValidatedInput input,
        List<ResolvedDomain> domains,
        PackageModel model,
        List<PreviewIssue> issues
    ) {
        String packageDomain = model.semantics() == null ? null : trim(model.semantics().domainCode());
        String mappingKey = packageDomain == null ? model.dbtUniqueId() : packageDomain;
        UUID itemDomain = input.businessContexts().getOrDefault(model.dbtUniqueId(), ModelBusinessContext.EMPTY).domainId();
        String selectedDomain = itemDomain == null ? trim(input.domainMappings().get(mappingKey)) : itemDomain.toString();
        if (selectedDomain == null) {
            // S106 Q2: a package domain key is never matched to a target domain by code or name; the
            // operator confirms each key explicitly. Until then the model imports as an unbound draft.
            if (packageDomain != null) {
                issues.add(
                    new PreviewIssue(
                        "MODEL_IMPORT_DOMAIN_KEY_UNMAPPED",
                        Severity.WARNING,
                        "$.context.domainMappings." + mappingKey,
                        model.dbtUniqueId(),
                        "包内数据域键 " + packageDomain + " 尚未确认映射，模型将作为未绑定数据域的草稿导入",
                        "在导入向导的按键映射中为该键选择目标数据域"
                    )
                );
            }
            return null;
        }
        String hint = selectedDomain;
        List<ResolvedDomain> matches = domains
            .stream()
            .filter(domain ->
                sameHint(hint, domain.domainId().toString()) ||
                sameHint(hint, domain.code()) ||
                sameHint(hint, domain.name())
            )
            .toList();
        if (matches.size() != 1) {
            issues.add(
                issue(
                    "MODEL_IMPORT_CONVERSION_BLOCKED",
                    "$.context.domainMappings." + mappingKey,
                    model.dbtUniqueId(),
                    matches.isEmpty()
                        ? "没有与模型包数据域编码对应的数据域"
                        : "当前数仓规划中有多个数据域都能对应上，无法确定",
                    "在导入向导中选择一个可见且已确认的数据域"
                )
            );
            return null;
        }
        ResolvedDomain match = matches.getFirst();
        if (!"CONFIRMED".equals(match.confirmationStatus()) || !"AVAILABLE".equals(match.resolutionStatus())) {
            issues.add(
                issue(
                    "MODEL_IMPORT_CONVERSION_BLOCKED",
                    "$.context.domainMappings." + mappingKey,
                    model.dbtUniqueId(),
                    "对应的数据域尚未确认或不可用",
                    "在数仓规划中确认该数据域并重新校验"
                )
            );
        }
        return match;
    }

    /**
     * S106 F3-T03: a source column the package declares and the model's SQL (or its staging path) uses, but the bound
     * platform table no longer has, blocks the model now instead of failing its build later.
     */
    private void addSourceColumnIssues(
        ValidatedInput input,
        ResolvedContext context,
        PackageGraph graph,
        PackageModel model,
        List<ResolvedBinding> bindings,
        Map<String, UUID> sourceNodeBindings,
        List<PreviewIssue> issues
    ) {
        Map<UUID, ResolvedBinding> byId = new HashMap<>();
        bindings.forEach(binding -> byId.put(binding.bindingId(), binding));
        Map<String, UUID> sourceTables = new TreeMap<>();
        sourceNodeBindings.forEach((sourceNodeId, bindingId) -> {
            ResolvedBinding binding = byId.get(bindingId);
            UUID table = binding != null && "CATALOG_TABLE".equals(binding.sourceType()) ? uuidOrNull(binding.sourceId()) : null;
            if (table != null) sourceTables.put(sourceNodeId, table);
        });
        if (sourceTables.isEmpty()) return;
        List<String> sql = new ArrayList<>();
        addSql(sql, model.sql());
        for (String technical : graph.technicalPathNodes(model.dbtUniqueId())) {
            TechnicalNode node = graph.technicalNode(technical);
            if (node != null) addSql(sql, node.sql());
        }
        Set<String> upstreamColumns = new HashSet<>();
        for (String upstream : graph.canonicalDependencies(model.dbtUniqueId(), input.models().keySet())) {
            PackageModel dependency = input.models().get(upstream);
            if (dependency != null) safe(dependency.columns()).forEach(column -> upstreamColumns.add(column.name().trim().toLowerCase(java.util.Locale.ROOT)));
        }
        for (ModelImportSourceColumnCheck.Finding finding : ModelImportSourceColumnCheck.check(
            sourceTables,
            graph.sources(),
            context.catalogColumns(),
            sql,
            upstreamColumns
        )) {
            String columns = String.join("、", finding.columns());
            PreviewIssue issue = finding.blocking()
                ? issue(
                    finding.code(),
                    "$.package.sources[" + finding.sourceNodeId() + "].columns",
                    model.dbtUniqueId(),
                    "来源 " + finding.sourceName() + " 在平台上已不存在字段 " + columns + "，本模型的 SQL 使用了它们，构建会失败",
                    "在离线工程中按平台当前结构更新来源字段与模型 SQL（可重新导出开发包），或在平台恢复这些字段后重新预览"
                )
                : new PreviewIssue(
                    finding.code(),
                    Severity.WARNING,
                    "$.package.sources[" + finding.sourceNodeId() + "].columns",
                    model.dbtUniqueId(),
                    "来源 " + finding.sourceName() + " 的字段类型与平台不一致：" + columns,
                    "核对类型转换是否仍然正确；必要时重新导出开发包"
                );
            issues.add(issue);
        }
    }

    private static void addSql(List<String> sql, SqlArtifact artifact) {
        if (artifact == null) return;
        for (String text : new String[] { artifact.compiledSql(), artifact.effectiveSql(), artifact.rawSql() }) {
            if (text != null && !text.isBlank()) sql.add(text);
        }
    }

    private List<ResolvedBinding> resolveSourcesForModel(
        ValidatedInput input,
        List<ResolvedBinding> availableBindings,
        PackageGraph graph,
        PackageModel model,
        Set<String> sourceNodeIds,
        List<PreviewIssue> issues,
        Map<String, UUID> sourceNodeBindings
    ) {
        TreeMap<String, RelationHint> relations = new TreeMap<>();
        for (String sourceNodeId : sourceNodeIds) {
            SourceNode sourceNode = graph.sources().get(sourceNodeId);
            if (sourceNode != null) {
                relations.put(
                    sourceNodeId,
                    new RelationHint(sourceNodeId, sourceNode.name(), input.sourceMappings().get(sourceNodeId))
                );
            }
        }
        if (model.semantics() != null) {
            for (SourceRef sourceRef : safe(model.semantics().sourceRefs())) {
                if (sourceRef == null || isInternalSourceRef(sourceRef, graph)) {
                    continue;
                }
                String reference = trim(sourceRef.ref());
                if (reference != null) {
                    relations.putIfAbsent(
                        reference,
                        new RelationHint(reference, reference, input.sourceMappings().get(reference))
                    );
                }
            }
        }

        LinkedHashMap<UUID, ResolvedBinding> resolved = new LinkedHashMap<>();
        for (RelationHint relation : relations.values()) {
            String requestedIdentity = trim(relation.mappingHint());
            List<ResolvedBinding> matches = availableBindings
                .stream()
                .filter(binding ->
                    sameHint(requestedIdentity, binding.bindingId().toString()) ||
                    binding.matches(requestedIdentity == null ? relation.uniqueId() : requestedIdentity) ||
                    binding.matches(requestedIdentity == null ? relation.name() : requestedIdentity)
                )
                .toList();
            if (matches.size() != 1) {
                issues.add(
                    issue(
                        "MODEL_IMPORT_SOURCE_NOT_CONFIRMED",
                        "$.context.sourceMappings." + relation.uniqueId(),
                        model.dbtUniqueId(),
                        matches.isEmpty()
                            ? "数仓规划中没有与这张来源表对应的来源登记：" + relation.uniqueId()
                            : "数仓规划中有多个来源登记都能对应这张来源表：" + relation.uniqueId(),
                        "在导入向导中选择一个可见且已确认的来源"
                    )
                );
                continue;
            }
            ResolvedBinding binding = matches.getFirst();
            resolved.put(binding.bindingId(), binding);
            if (sourceNodeIds.contains(relation.uniqueId())) {
                sourceNodeBindings.put(relation.uniqueId(), binding.bindingId());
            }
            if (
                !"CONFIRMED".equals(binding.confirmationStatus()) ||
                !"AVAILABLE".equals(binding.resolutionStatus()) ||
                binding.freshness() == SourceFreshness.UNKNOWN
            ) {
                issues.add(
                    issue(
                        "MODEL_IMPORT_SOURCE_NOT_CONFIRMED",
                        "$.context.sourceMappings." + relation.uniqueId(),
                        model.dbtUniqueId(),
                        "对应的来源尚未确认或不可用",
                        "在数仓规划中确认该来源并重新校验"
                    )
                );
            } else if (binding.freshness() == SourceFreshness.STALE) {
                issues.add(
                    issue(
                        "MODEL_IMPORT_SOURCE_VERSION_STALE",
                        "$.context.sourceMappings." + relation.uniqueId(),
                        model.dbtUniqueId(),
                        "来源确认时的版本与当前版本不一致",
                        "查看来源的变化后重新确认当前版本"
                    )
                );
            }
        }
        return resolved.values().stream().sorted(Comparator.comparing(binding -> binding.bindingId().toString())).toList();
    }

    /** Imported SQL runs on the single dbt execution target; a table in another data source cannot be read there. */
    private void addExecutionTargetIssues(
        PlanSnapshot plan,
        PackageModel model,
        List<ResolvedBinding> bindings,
        List<PreviewIssue> issues
    ) {
        if (executionTargetFence == null || bindings.isEmpty()) return;
        Map<UUID, UUID> dataSources = repository.findSourceBindingDataSources(serverTenantId, plan.id());
        for (ResolvedBinding binding : bindings) {
            UUID sourceDataSourceId = dataSources.get(binding.bindingId());
            if (!executionTargetFence.isOutsideTarget(sourceDataSourceId)) continue;
            String schemaName = isBlank(binding.namespace()) ? null : binding.namespace().trim();
            String tableName = !isBlank(binding.objectName())
                ? binding.objectName().trim()
                : !isBlank(binding.displayName())
                    ? binding.displayName().trim()
                    : null;
            if (schemaName == null && tableName != null) {
                int dot = tableName.lastIndexOf('.');
                if (dot > 0 && dot < tableName.length() - 1) {
                    schemaName = tableName.substring(0, dot).trim();
                    tableName = tableName.substring(dot + 1).trim();
                }
            }
            ModelExecutionTargetSourceFence.SuggestedIngestionAction action = executionTargetFence.buildSuggestedIngestionAction(
                sourceDataSourceId,
                schemaName,
                tableName
            );
            if (action == null) {
                action = ModelExecutionTargetSourceFence.buildSuggestedIngestionAction(
                    sourceDataSourceId,
                    schemaName,
                    tableName,
                    null
                );
            }
            String recoveryAction = action.recommendedRoute() != null && !action.recommendedRoute().isBlank()
                ? "先把这张表接入到执行目标数据库，再把来源对应到这张表（数据接入入口：" + action.recommendedRoute() + "）"
                : "先把这张表接入到执行目标数据库，再把来源对应到这张表";
            issues.add(
                issue(
                    "MODEL_IMPORT_SOURCE_OUTSIDE_EXECUTION_TARGET",
                    "$.context.sourceMappings",
                    model.dbtUniqueId(),
                    "来源登记 " + binding.bindingId() + " 不在模型执行目标的数据源中",
                    recoveryAction
                )
            );
        }
    }

    private static boolean isInternalSourceRef(SourceRef sourceRef, PackageGraph graph) {
        if (sourceRef == null || isBlank(sourceRef.ref())) {
            return false;
        }
        String kind = sourceRef.kind() == null ? "" : sourceRef.kind().trim().toUpperCase(Locale.ROOT);
        return "DBT_MODEL".equals(kind) && graph.nodes().contains(sourceRef.ref());
    }

    private void addReverseLayerIssues(
        PackageModel model,
        Collection<String> dependencies,
        Map<String, PackageModel> models,
        List<PreviewIssue> issues
    ) {
        int modelLayer = layerRank(model.semantics() == null ? null : model.semantics().layer());
        for (String dependency : dependencies) {
            PackageModel upstream = models.get(dependency);
            int upstreamLayer = layerRank(upstream == null || upstream.semantics() == null ? null : upstream.semantics().layer());
            if (modelLayer >= 0 && upstreamLayer > modelLayer) {
                issues.add(
                    issue(
                        "MODEL_IMPORT_CONVERSION_BLOCKED",
                        "$.package.models[" + model.dbtUniqueId() + "].dependencies",
                        model.dbtUniqueId(),
                        "依赖方向不对：" +
                        model.semantics().layer() +
                        " 层的模型依赖了下游的 " +
                        upstream.semantics().layer() +
                        " 层",
                        "按“上游层在前、下游层在后”的顺序调整模型依赖"
                    )
                );
            }
        }
    }

    private void addPackageIssues(ModelPackage modelPackage, String modelUniqueId, List<PreviewIssue> issues) {
        for (ModelPackageContract.ImportIssue packageIssue : safe(modelPackage.issues())) {
            if (
                packageIssue != null &&
                (isBlank(packageIssue.modelUniqueId()) || modelUniqueId.equals(packageIssue.modelUniqueId()))
            ) {
                issues.add(
                    new PreviewIssue(
                        packageIssue.code(),
                        parseSeverity(packageIssue.severity()),
                        packageIssue.fieldPath(),
                        modelUniqueId,
                        safeMessage(packageIssue.message()),
                        safeRecovery(packageIssue.recoveryAction())
                    )
                );
            }
        }
    }

    private ArrayNode sourceProjection(Collection<ResolvedBinding> bindings) {
        ArrayNode result = objectMapper.createArrayNode();
        for (ResolvedBinding binding : bindings) {
            ObjectNode node = objectMapper.createObjectNode();
            node.put("bindingId", binding.bindingId().toString());
            node.put("sourceType", binding.sourceType());
            if ("AVAILABLE".equals(binding.resolutionStatus())) {
                node.put("sourceId", binding.sourceId());
                node.put("displayName", binding.displayName());
            }
            node.put("confirmedVersion", binding.confirmedVersion());
            node.put("resolvedVersion", binding.resolvedVersion());
            node.put("resolutionStatus", binding.resolutionStatus());
            node.put("freshness", binding.freshness().name());
            result.add(node);
        }
        return result;
    }

    private JsonNode contextSnapshot(
        PlanSnapshot plan,
        WarehousePlanActor actor,
        ResolvedContext context,
        List<PendingItem> items
    ) {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode planNode = root.putObject("plan");
        planNode.put("tenantId", plan.tenantId());
        planNode.put("planId", plan.id().toString());
        planNode.put("lifecycleStatus", plan.lifecycleStatus().name());
        planNode.put("version", plan.version());
        planNode.put("businessScopeVersion", plan.businessScopeVersion());
        planNode.put("sourcesVersion", plan.sourcesVersion());
        ObjectNode actorNode = root.putObject("actor");
        actorNode.put("actorId", actor == null ? null : actor.ownerId());
        actorNode.put("actorDepartmentId", actor == null ? null : actor.ownerDepartmentId());

        ArrayNode domainsNode = root.putArray("domains");
        for (ResolvedDomain domain : context.domains()) {
            ObjectNode node = domainsNode.addObject();
            node.put("domainId", domain.domainId().toString());
            node.put("confirmationStatus", domain.confirmationStatus());
            node.put("resolutionStatus", domain.resolutionStatus());
            if ("AVAILABLE".equals(domain.resolutionStatus())) {
                node.put("code", domain.code());
                node.put("name", domain.name());
            }
            if (domain.lastValidatedAt() != null) {
                node.put("lastValidatedAt", domain.lastValidatedAt().toString());
            }
        }
        ArrayNode sourcesNode = root.putArray("sources");
        Set<UUID> usedBindingIds = new HashSet<>();
        for (PendingItem item : items) {
            item.sourceSnapshot().forEach(node -> {
                if (node.hasNonNull("bindingId")) {
                    usedBindingIds.add(UUID.fromString(node.path("bindingId").asText()));
                }
            });
        }
        for (ResolvedBinding binding : context.sources()) {
            if (!usedBindingIds.contains(binding.bindingId())) {
                continue;
            }
            ObjectNode node = sourcesNode.addObject();
            node.put("bindingId", binding.bindingId().toString());
            node.put("sourceType", binding.sourceType());
            node.put("confirmationStatus", binding.confirmationStatus());
            node.put("resolutionStatus", binding.resolutionStatus());
            node.put("confirmedVersion", binding.confirmedVersion());
            node.put("resolvedVersion", binding.resolvedVersion());
            node.put("freshness", binding.freshness().name());
            if (binding.lastValidatedAt() != null) {
                node.put("lastValidatedAt", binding.lastValidatedAt().toString());
            }
        }
        ArrayNode ownershipNode = root.putArray("ownership");
        for (PendingItem item : items) {
            ObjectNode node = ownershipNode.addObject();
            node.put("dbtUniqueId", item.dbtUniqueId());
            node.put("ownerIdentity", item.ownerIdentity());
            if (item.currentModelSpecId() != null) {
                node.put("currentModelSpecId", item.currentModelSpecId().toString());
                node.put("currentRevision", item.currentRevision());
            }
            node.put("modelSpecChecksum", item.modelSpecChecksum());
            node.put("implementationChecksum", item.implementationChecksum());
            node.put("effectiveSqlChecksum", item.effectiveSqlChecksum());
        }
        root.put("previewRulesVersion", ModelSpecImportPreviewContract.PREVIEW_RULES_VERSION);
        return root;
    }

    private String previewHash(
        ValidatedInput input,
        PlanSnapshot plan,
        WarehousePlanActor actor,
        JsonNode contextSnapshot,
        List<PendingItem> items,
        String applyPayloadChecksum,
        List<Candidate> candidates
    ) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("packageId", input.modelPackage().packageId());
        root.put("packageChecksum", input.modelPackage().packageChecksum());
        root.put("packageSchemaVersion", input.modelPackage().schemaVersion());
        root.put("applyPayloadChecksum", applyPayloadChecksum);
        root.set("selectedUniqueIds", objectMapper.valueToTree(input.selectedUniqueIds()));
        root.set("domainMappingHints", objectMapper.valueToTree(input.domainMappings()));
        root.set("sourceMappingHints", objectMapper.valueToTree(input.sourceMappings()));
        root.set("serverContext", contextSnapshot);
        root.set("applyPlanCandidates", objectMapper.valueToTree(candidates));
        ArrayNode topology = root.putArray("topology");
        for (PendingItem item : items) {
            ObjectNode node = topology.addObject();
            node.put("dbtUniqueId", item.dbtUniqueId());
            node.put("action", item.action().name());
            node.put("conversionMode", item.conversionMode().name());
            node.put("modelSpecChecksum", item.modelSpecChecksum());
            node.put("implementationChecksum", item.implementationChecksum());
            node.put("effectiveSqlChecksum", item.effectiveSqlChecksum());
            node.set("dependency", item.dependencySnapshot());
            node.set("sources", item.sourceSnapshot());
            node.set("issues", objectMapper.valueToTree(item.issues()));
        }
        root.put("tenantId", plan.tenantId());
        root.put("actorId", actor == null ? null : actor.ownerId());
        return hash(root);
    }

    private void persist(
        ValidatedInput input,
        PlanSnapshot plan,
        WarehousePlanActor actor,
        PreviewBuild preview,
        PreviewRequest request
    ) {
        if (actor == null || isBlank(actor.ownerId())) {
            throw new ModelSpecImportPreviewException(
                "WAREHOUSE_PLAN_AUTHENTICATED_ACTOR_REQUIRED",
                "需要登录后才能预览导入",
                ModelSpecImportPreviewContract.Kind.FORBIDDEN,
                null
            );
        }
        ObjectNode normalizedRequest = objectMapper.createObjectNode();
        normalizedRequest.put("planId", plan.id().toString());
        normalizedRequest.set("selectedUniqueIds", objectMapper.valueToTree(input.selectedUniqueIds()));
        normalizedRequest.set("domainMappings", objectMapper.valueToTree(input.domainMappings()));
        normalizedRequest.set("sourceMappings", objectMapper.valueToTree(input.sourceMappings()));
        normalizedRequest.set(
            "renameMappings",
            objectMapper.valueToTree(
                input.renameSourcesByTarget()
                    .entrySet()
                    .stream()
                    .map(entry -> new RenameMapping(entry.getValue(), entry.getKey()))
                    .toList()
            )
        );

        PreviewRequest replaySettings = new PreviewRequest(null, null, request.context(), request.selectedUniqueIds(),
            request.semanticOverrides(), request.renameMappings(), null, request.fieldResolutions());
        normalizedRequest.set("repreviewRequest", objectMapper.valueToTree(replaySettings));

        PersistedRun run = new PersistedRun(
            preview.runId(),
            serverTenantId,
            plan.id(),
            input.modelPackage().packageChecksum(),
            input.modelPackage().schemaVersion(),
            json(input.modelPackage()),
            json(normalizedRequest),
            json(preview.contextSnapshot()),
            preview.applyPayload().json(),
            preview.applyPayload().checksum(),
            json(preview.applyPlan()),
            preview.applyPlanChecksum(),
            preview.previewHash(),
            preview.status(),
            json(preview.summary()),
            preview.expiresAt(),
            actor.ownerId(),
            preview.createdAt()
        );
        List<PersistedItem> items = new ArrayList<>();
        int sequence = 0;
        for (PendingItem item : preview.pendingItems()) {
            items.add(
                new PersistedItem(
                    UUID.randomUUID(),
                    sequence++,
                    item.dbtUniqueId(),
                    "MODEL",
                    true,
                    item.action(),
                    item.conversionMode(),
                    input.modelPackage().packageChecksum(),
                    item.modelSpecChecksum(),
                    item.currentModelSpecId(),
                    item.currentRevision(),
                    json(item.proposedModelSpec()),
                    json(item.proposedImplementation()),
                    json(item.dependencySnapshot()),
                    json(item.sourceSnapshot()),
                    json(item.issues()),
                    item.changeSummary() == null ? null : json(item.changeSummary())
                )
            );
        }
        String correlationId = DbtImplementationDraftCorrelation.currentOrCreate();
        commits.commit(
            run,
            items,
            new PreviewAuditFacts(
                preview.runId(),
                serverTenantId,
                plan.id(),
                actor.ownerId(),
                preview.previewHash(),
                input.modelPackage().packageChecksum(),
                preview.summary(),
                previewAuditOutcome(preview.summary()),
                previewAuditFailures(preview.pendingItems(), correlationId),
                correlationId
            )
        );
    }

    private static PreviewAuditOutcome previewAuditOutcome(PreviewSummary summary) {
        if (summary == null) return PreviewAuditOutcome.BLOCKED;
        int unresolved = summary.blocked() + summary.conflict();
        if (unresolved == 0) return PreviewAuditOutcome.SUCCESS;
        return summary.ready() > 0 ? PreviewAuditOutcome.PARTIAL : PreviewAuditOutcome.BLOCKED;
    }

    private static List<PreviewFailureFact> previewAuditFailures(List<PendingItem> items, String correlationId) {
        if (items == null || items.isEmpty()) return List.of();
        return items
            .stream()
            .filter(item -> item != null && (item.action() == BLOCKED || item.action() == CONFLICT))
            .map(item -> previewAuditFailure(item, correlationId))
            .toList();
    }

    private static PreviewFailureFact previewAuditFailure(PendingItem item, String correlationId) {
        PreviewIssue issue = primaryAuditIssue(item.issues());
        String code = safeAuditCode(issue == null ? null : issue.code());
        String category = previewAuditCategory(item.action(), code);
        return new PreviewFailureFact(
            safeAuditIdentity(item.dbtUniqueId()),
            code,
            "PREVIEW",
            category,
            false,
            previewAuditRecoveryAction(item.action(), category, issue == null ? null : issue.recoveryAction()),
            correlationId
        );
    }

    private static PreviewIssue primaryAuditIssue(List<PreviewIssue> issues) {
        if (issues == null || issues.isEmpty()) return null;
        return issues
            .stream()
            .filter(Objects::nonNull)
            .filter(issue -> issue.severity() == Severity.ERROR)
            .findFirst()
            .orElseGet(() -> issues.stream().filter(Objects::nonNull).findFirst().orElse(null));
    }

    private static String safeAuditCode(String code) {
        String normalized = trim(code);
        if (
            normalized == null ||
            normalized.length() > 128 ||
            !normalized.chars().allMatch(value -> value == '_' || Character.isUpperCase(value) || Character.isDigit(value))
        ) {
            return "MODEL_IMPORT_PREVIEW_UNRESOLVED";
        }
        return normalized;
    }

    private static String safeAuditIdentity(String identity) {
        String normalized = trim(identity);
        if (normalized == null) return "unknown";
        StringBuilder safe = new StringBuilder(Math.min(normalized.length(), 256));
        normalized
            .chars()
            .limit(256)
            .forEach(value ->
                safe.append(
                    Character.isLetterOrDigit(value) || value == '.' || value == '_' || value == '-' || value == ':'
                        ? (char) value
                        : '_'
                )
            );
        return safe.toString();
    }

    private static String previewAuditCategory(Action action, String code) {
        if (action == CONFLICT || code.contains("CONFLICT")) return "CONFLICT";
        if (code.contains("DEPENDENC")) return "DEPENDENCY";
        if (code.contains("PERMISSION") || code.contains("FORBIDDEN") || code.contains("AUTHORIZ")) return "PERMISSION";
        if (code.contains("STALE") || code.contains("EXPIRED") || code.contains("REVISION")) return "STALE";
        if (code.contains("SECURITY") || code.contains("SECRET") || code.contains("ZIP")) return "SECURITY";
        if (code.contains("PERSIST") || code.contains("DATABASE") || code.contains("STORAGE") || code.contains("AUDIT")) {
            return "PERSISTENCE";
        }
        if (code.contains("INTERNAL") || code.contains("UNAVAILABLE") || code.contains("TIMEOUT")) return "INTERNAL";
        return "VALIDATION";
    }

    private static String previewAuditRecoveryAction(Action action, String category, String requestedAction) {
        String normalized = trim(requestedAction);
        if (normalized != null) {
            normalized = normalized.toUpperCase(Locale.ROOT);
            if (AUDIT_RECOVERY_ACTIONS.contains(normalized)) return normalized;
        }
        if (action == CONFLICT) return "RESOLVE_CONFLICT";
        return switch (category) {
            case "DEPENDENCY" -> "INCLUDE_DEPENDENCY";
            case "PERMISSION" -> "REAUTHORIZE";
            case "STALE" -> "REFRESH_PREVIEW";
            case "SECURITY" -> "REUPLOAD";
            case "PERSISTENCE", "INTERNAL" -> "CONTACT_ADMIN";
            default -> "COMPLETE_MAPPING";
        };
    }

    private static List<String> stableTopologicalOrder(
        Collection<String> nodes,
        Map<String, ? extends Set<String>> dependencies
    ) {
        TreeMap<String, Integer> indegree = new TreeMap<>();
        TreeMap<String, TreeSet<String>> dependents = new TreeMap<>();
        Set<String> nodeSet = new TreeSet<>(nodes);
        for (String node : nodeSet) {
            Set<String> upstream = dependencies.containsKey(node) ? dependencies.get(node) : Set.of();
            int count = 0;
            for (String dependency : upstream) {
                if (nodeSet.contains(dependency)) {
                    count++;
                    dependents.computeIfAbsent(dependency, ignored -> new TreeSet<>()).add(node);
                }
            }
            indegree.put(node, count);
        }
        PriorityQueue<String> ready = new PriorityQueue<>();
        indegree.forEach((node, count) -> {
            if (count == 0) {
                ready.add(node);
            }
        });
        List<String> result = new ArrayList<>();
        while (!ready.isEmpty()) {
            String node = ready.remove();
            result.add(node);
            for (String dependent : dependents.getOrDefault(node, new TreeSet<>())) {
                int remaining = indegree.computeIfPresent(dependent, (ignored, value) -> value - 1);
                if (remaining == 0) {
                    ready.add(dependent);
                }
            }
        }
        nodeSet.stream().filter(node -> !result.contains(node)).forEach(result::add);
        return List.copyOf(result);
    }

    private PreviewSummary summarize(List<PendingItem> items) {
        int create = count(items, Action.CREATE);
        int update = count(items, Action.UPDATE);
        int skip = count(items, Action.SKIP);
        int conflict = count(items, CONFLICT);
        int blocked = count(items, BLOCKED);
        return new PreviewSummary(items.size(), create + update + skip, blocked, create, update, skip, conflict);
    }

    private static int count(List<PendingItem> items, Action action) {
        return (int) items.stream().filter(item -> item.action() == action).count();
    }

    private ApplyPlan buildApplyPlan(
        UUID runId,
        UUID planId,
        String previewHash,
        String packageChecksum,
        String applyPayloadChecksum,
        List<PendingItem> items,
        List<Candidate> candidates
    ) {
        return new ApplyPlan(
            runId,
            planId,
            previewHash,
            packageChecksum,
            applyPayloadChecksum,
            items.stream().map(PendingItem::dbtUniqueId).toList(),
            candidates
        );
    }

    private List<Candidate> applyPlanCandidates(List<PendingItem> items) {
        return items
            .stream()
            .map(item ->
                new Candidate(
                    item.dbtUniqueId(),
                    item.targetModelSpecId(),
                    item.targetRevision(),
                    item.targetImplementationRevision(),
                    item.expectedModelRevision(),
                    item.expectedModelChecksum(),
                    item.expectedModelStatus(),
                    item.expectedImplementationRevision(),
                    item.expectedImplementationChecksum(),
                    item.modelSpecChecksum(),
                    item.implementationChecksum(),
                    item.action().name(),
                    item.conversionMode().name(),
                    json(item.proposedModelSpec()),
                    json(item.proposedImplementation()),
                    json(item.artifact()),
                    json(item.evidence()),
                    json(item.dependencySnapshot()),
                    json(item.sourceSnapshot()),
                    item.implementationChecksum(),
                    dependencyUniqueIds(item.dependencySnapshot())
                )
            )
            .toList();
    }

    private static List<String> dependencyUniqueIds(JsonNode dependencySnapshot) {
        if (dependencySnapshot == null || !dependencySnapshot.path("canonicalDependencies").isArray()) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        dependencySnapshot.path("canonicalDependencies").forEach(node -> {
            String value = node.isTextual() ? node.asText() : node.path("dbtUniqueId").asText(null);
            if (value != null && !value.isBlank()) result.add(value);
        });
        return result.stream().distinct().sorted().toList();
    }

    private ObjectNode evidenceProjection(Projection canonical, List<PreviewIssue> issues) {
        ObjectNode evidence = objectMapper.createObjectNode();
        evidence.put("modelSpecChecksum", canonical.modelSpecChecksum());
        evidence.put("implementationChecksum", canonical.implementationChecksum());
        evidence.put("effectiveSqlChecksum", canonical.effectiveSqlChecksum());
        evidence.set("issues", objectMapper.valueToTree(issues));
        return evidence;
    }

    private void requireImportable(PlanSnapshot plan) {
        if (!IMPORTABLE_LIFECYCLES.contains(plan.lifecycleStatus())) {
            throw new ModelSpecImportPreviewException(
                "MODEL_IMPORT_CONVERSION_BLOCKED",
                "当前数仓规划的状态不允许导入模型包",
                UNPROCESSABLE,
                Map.of("lifecycleStatus", plan.lifecycleStatus().name())
            );
        }
    }

    private String hash(JsonNode value) {
        try {
            return ModelPackageChecksum.sha256(objectMapper.writeValueAsBytes(canonicalize(value)));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("导入预览内容无法整理，请重新预览", exception);
        }
    }

    private JsonNode canonicalize(JsonNode source) {
        if (source == null || source.isNull()) {
            return objectMapper.nullNode();
        }
        if (source.isObject()) {
            ObjectNode result = objectMapper.createObjectNode();
            TreeMap<String, JsonNode> fields = new TreeMap<>();
            source.fields().forEachRemaining(entry -> fields.put(entry.getKey(), entry.getValue()));
            fields.forEach((name, value) -> result.set(name, canonicalize(value)));
            return result;
        }
        if (source.isArray()) {
            ArrayNode result = objectMapper.createArrayNode();
            source.forEach(value -> result.add(canonicalize(value)));
            return result;
        }
        return source.deepCopy();
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("导入预览无法保存，请重新预览", exception);
        }
    }

    private String checksumModelSpecProjection(JsonNode projection) {
        try {
            CreateModelSpecCommand command = objectMapper.treeToValue(projection, CreateModelSpecCommand.class);
            return modelSpecSnapshotCodec.contentChecksum(command);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new IllegalStateException("合并后的模型内容不正确，请重新预览", exception);
        }
    }

    private static final List<String> UPDATE_COALESCED_MODEL_FIELDS = List.of(
        "dataMartId",
        "variantCode",
        "implementationPolicy",
        "warehouseLayerCode",
        "businessProcessId",
        "subjectDomainId",
        "dimensionDefinitionRef"
    );

    /**
     * Keeps preview's frozen projection aligned with ModelSpecSnapshotCodec.asCreate(UpdateModelSpecCommand, ...),
     * which preserves these current fields whenever an update command supplies null.
     */
    private static JsonNode preserveUpdateCoalescedFields(JsonNode current, JsonNode proposed) {
        if (current == null || !current.isObject() || proposed == null || !proposed.isObject()) {
            return proposed;
        }
        ObjectNode aligned = null;
        for (String field : UPDATE_COALESCED_MODEL_FIELDS) {
            JsonNode proposedValue = proposed.get(field);
            JsonNode currentValue = current.get(field);
            if (isJsonAbsent(proposedValue) && !isJsonAbsent(currentValue)) {
                if (aligned == null) aligned = ((ObjectNode) proposed).deepCopy();
                aligned.set(field, currentValue.deepCopy());
            }
        }
        JsonNode currentProfile = current.get("dimensionProfile");
        if (currentProfile != null && currentProfile.isObject()) {
            JsonNode currentCode = currentProfile.get("dimensionCode");
            JsonNode currentScope = currentProfile.get("reuseScope");
            boolean hasCurrentCode = !isJsonAbsent(currentCode);
            boolean hasCurrentScope = !isJsonAbsent(currentScope);
            if (hasCurrentCode || hasCurrentScope) {
                JsonNode proposedProfile = proposed.get("dimensionProfile");
                if (isJsonAbsent(proposedProfile)) {
                    if (aligned == null) aligned = ((ObjectNode) proposed).deepCopy();
                    aligned.set("dimensionProfile", currentProfile.deepCopy());
                } else if (proposedProfile.isObject()) {
                    JsonNode proposedCode = proposedProfile.get("dimensionCode");
                    JsonNode proposedScope = proposedProfile.get("reuseScope");
                    boolean codeDiffers = !Objects.equals(
                        hasCurrentCode ? currentCode : null,
                        isJsonAbsent(proposedCode) ? null : proposedCode
                    );
                    boolean scopeDiffers = !Objects.equals(
                        hasCurrentScope ? currentScope : null,
                        isJsonAbsent(proposedScope) ? null : proposedScope
                    );
                    if (codeDiffers || scopeDiffers) {
                        if (aligned == null) aligned = ((ObjectNode) proposed).deepCopy();
                        ObjectNode mergedProfile = ((ObjectNode) aligned.get("dimensionProfile")).deepCopy();
                        if (hasCurrentCode) mergedProfile.set("dimensionCode", currentCode.deepCopy());
                        else mergedProfile.remove("dimensionCode");
                        if (hasCurrentScope) mergedProfile.set("reuseScope", currentScope.deepCopy());
                        else mergedProfile.remove("reuseScope");
                        aligned.set("dimensionProfile", mergedProfile);
                    }
                }
            }
        }
        return aligned == null ? proposed : aligned;
    }

    private static boolean isJsonAbsent(JsonNode value) {
        return value == null || value.isNull() || value.isMissingNode();
    }

    private static JsonNode completeUnboundDimensionBinding(
        ModelOwnershipSnapshot current, JsonNode proposed, JsonNode incoming
    ) {
        if (current == null || !"DRAFT".equals(current.currentModelStatus()) ||
            !"DIMENSION".equals(current.currentModelType()) || current.currentDimensionDefinitionId() != null ||
            proposed == null || !proposed.isObject() || incoming == null ||
            !incoming.path("dimensionDefinitionRef").isObject() || incoming.path("domainId").isNull() ||
            incoming.path("domainId").isMissingNode()) return proposed;
        ObjectNode completed = ((ObjectNode) proposed).deepCopy();
        completed.set("domainId", incoming.get("domainId").deepCopy());
        completed.set("dimensionDefinitionRef", incoming.get("dimensionDefinitionRef").deepCopy());
        return completed;
    }

    private static JsonNode restoreDraftDimensionPins(
        ModelOwnershipSnapshot current,
        JsonNode reconciled,
        JsonNode incoming
    ) {
        // A PUBLISHED dbt model takes the import as its next DRAFT revision, so it rebinds the same way.
        boolean revisable = current != null && (
            "DRAFT".equals(current.currentModelStatus()) ||
            ("PUBLISHED".equals(current.currentModelStatus()) && "DBT_MANAGED".equals(current.ownership()))
        );
        if (
            !revisable ||
            reconciled == null ||
            !reconciled.isObject() ||
            incoming == null ||
            !incoming.isObject()
        ) {
            return reconciled;
        }
        ObjectNode rebound = ((ObjectNode) reconciled).deepCopy();
        boolean restored = false;
        for (String field : List.of("dependsOn", "dimensionRefs")) {
            JsonNode incomingRefs = incoming.get(field);
            if (incomingRefs != null && incomingRefs.isArray()) {
                rebound.set(field, incomingRefs.deepCopy());
                restored = true;
            }
        }
        return restored ? rebound : reconciled;
    }

    private boolean equivalentIgnoringFieldOrder(JsonNode current, JsonNode proposed) {
        if (current == null || !current.isObject() || proposed == null || !proposed.isObject()) {
            return false;
        }
        ObjectNode normalizedCurrent = comparableModelSpec(current);
        ObjectNode normalizedProposed = comparableModelSpec(proposed);
        return normalizedCurrent.equals(normalizedProposed);
    }

    private ObjectNode comparableModelSpec(JsonNode value) {
        ObjectNode normalized = ((ObjectNode) value).deepCopy();
        normalized.remove(MODEL_SPEC_SNAPSHOT_ENVELOPE_FIELDS);
        JsonNode fields = normalized.get("fields");
        if (fields != null && fields.isArray()) {
            List<JsonNode> ordered = new ArrayList<>();
            fields.forEach(field -> ordered.add(field.deepCopy()));
            ordered.sort(Comparator.comparing(field -> field.path("name").asText("")));
            normalized.set("fields", objectMapper.valueToTree(ordered));
        }
        return normalized;
    }

    private SourceLocator parseLocator(String locatorJson) {
        if (isBlank(locatorJson)) {
            return null;
        }
        try {
            return objectMapper.readValue(locatorJson, SourceLocator.class);
        } catch (JsonProcessingException exception) {
            return null;
        }
    }

    private static SourceType parseSourceType(String value) {
        try {
            return value == null ? null : SourceType.valueOf(value);
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static ConversionMode conversionMode(PackageModel model) {
        if (model == null || model.conversion() == null || model.conversion().mode() == null) {
            return ConversionMode.BLOCKED;
        }
        return switch (model.conversion().mode()) {
            case DESIGNER_GENERATED -> ConversionMode.DESIGNER_GENERATED;
            case DBT_BACKED -> ConversionMode.DBT_BACKED;
            case BLOCKED, TECHNICAL_ONLY -> ConversionMode.BLOCKED;
        };
    }

    private static int layerRank(String layer) {
        if (layer == null) {
            return -1;
        }
        return switch (layer.trim().toUpperCase(Locale.ROOT)) {
            case "ODS" -> 0;
            case "STG" -> 1;
            case "DWD" -> 2;
            case "DWS" -> 3;
            case "ADS" -> 4;
            default -> -1;
        };
    }

    private static Severity parseSeverity(String value) {
        try {
            return value == null ? Severity.WARNING : Severity.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return Severity.WARNING;
        }
    }

    private static Map<String, String> normalizedHints(Map<String, String> hints) {
        TreeMap<String, String> result = new TreeMap<>();
        if (hints != null) {
            hints.forEach((key, value) -> {
                String normalizedKey = trim(key);
                String normalizedValue = trim(value);
                if (normalizedKey != null && normalizedValue != null) {
                    result.put(normalizedKey, normalizedValue);
                }
            });
        }
        return Map.copyOf(result);
    }

    private PreviewIssue ownershipIssue(
        String serverTenantId,
        PackageModel model,
        PlanSnapshot plan,
        ModelOwnershipSnapshot current,
        String expectedOwnership,
        boolean ownedByOtherPlan
    ) {
        String fieldPath = "$.package.models[" + model.dbtUniqueId() + "].dbtUniqueId";
        if (!ownedByOtherPlan) {
            return issue(
                "MODEL_IMPORT_NODE_ALREADY_OWNED",
                fieldPath,
                model.dbtUniqueId(),
                "平台上该模型的实现方式是“" + implementationModeLabel(current.ownership()) + "”，导入包要求“" +
                implementationModeLabel(expectedOwnership) + "”，不能直接覆盖",
                "请先在平台上删除该模型并重置导入记录，再重新导入"
            );
        }
        String ownerDepartment = repository
            .findPlan(serverTenantId, current.planId())
            .map(PlanSnapshot::ownerDepartmentId)
            .orElse(null);
        String owner = departmentLabel(ownerDepartment);
        String target = departmentLabel(plan.ownerDepartmentId());
        return issue(
            "MODEL_IMPORT_NODE_ALREADY_OWNED",
            fieldPath,
            model.dbtUniqueId(),
            "该模型已归属“" + owner + "”的部门公共层，不能再导入到“" + target + "”",
            "请在导入时把所属部门选为“" + owner + "”；如果要改由“" + target + "”维护，请先在“" + owner +
            "”删除这些模型并重置导入记录，再重新导入"
        );
    }

    private String departmentLabel(String departmentCode) {
        if (departmentNames != null) return departmentNames.label(departmentCode);
        return departmentCode == null || departmentCode.isBlank() ? "其他部门" : "部门 " + departmentCode.trim();
    }

    private static String implementationModeLabel(String mode) {
        if ("DBT_MANAGED".equals(mode)) return "dbt 代码维护";
        if ("DESIGNER_GENERATED".equals(mode)) return "平台设计生成";
        return mode == null || mode.isBlank() ? "未知" : mode;
    }

    private static PreviewIssue issue(
        String code,
        String fieldPath,
        String modelUniqueId,
        String message,
        String recoveryAction
    ) {
        return new PreviewIssue(code, Severity.ERROR, fieldPath, modelUniqueId, safeMessage(message), safeRecovery(recoveryAction));
    }

    private static String safeMessage(String value) {
        return isBlank(value) ? "导入预览校验未通过" : value.trim();
    }

    private static String safeRecovery(String value) {
        return isBlank(value) ? "检查导入设置后重新预览" : value.trim();
    }

    private static ModelSpecImportPreviewException badRequest(String code, String message, Object details) {
        return new ModelSpecImportPreviewException(code, message, BAD_REQUEST, details);
    }

    private static ModelSpecImportPreviewException notFound() {
        return new ModelSpecImportPreviewException(
            "MODEL_IMPORT_PREVIEW_NOT_FOUND",
            "找不到该导入预览",
            NOT_FOUND,
            null
        );
    }

    private static String requireText(String value, String code, String message) {
        if (isBlank(value)) {
            throw new ModelSpecImportPreviewException(code, message, BAD_REQUEST, null);
        }
        return value.trim();
    }

    private static boolean sameHint(String left, String right) {
        return !isBlank(left) && !isBlank(right) && left.trim().equalsIgnoreCase(right.trim());
    }

    private static String trim(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static <T> List<T> safe(List<T> values) {
        return values == null ? List.of() : values;
    }

    private record ValidatedInput(
        ModelPackage modelPackage,
        UUID planId,
        List<String> selectedUniqueIds,
        Map<String, String> domainMappings,
        Map<String, String> sourceMappings,
        Map<String, PackageModel> models,
        Map<String, List<StandardBinding>> standardBindings,
        Map<String, ModelBusinessContext> businessContexts,
        Map<String, String> renameSourcesByTarget,
        Set<String> semanticOverrideIds,
        Map<String, Map<String, String>> fieldResolutions
    ) {}

    private record ModelBusinessContext(UUID businessProcessId, UUID dataMartId, UUID subjectDomainId, UUID domainId) {
        private static final ModelBusinessContext EMPTY = new ModelBusinessContext(null, null, null, null);
    }

    private record ResolvedContext(
        List<ResolvedDomain> domains,
        List<ResolvedBinding> sources,
        Map<UUID, List<ModelImportSourceColumnCheck.PlatformColumn>> catalogColumns
    ) {}

    private record ResolvedDomain(
        UUID domainId,
        String confirmationStatus,
        String resolutionStatus,
        String code,
        String name,
        Instant lastValidatedAt
    ) {}

    private record ResolvedBinding(
        UUID bindingId,
        String sourceType,
        String sourceId,
        String namespace,
        String objectName,
        String dbtUniqueId,
        String confirmedVersion,
        String resolvedVersion,
        String confirmationStatus,
        String resolutionStatus,
        SourceFreshness freshness,
        String displayName,
        Instant lastValidatedAt
    ) {
        boolean matches(String hint) {
            return (
                sameHint(hint, sourceId) ||
                sameHint(hint, objectName) ||
                sameHint(hint, dbtUniqueId) ||
                sameHint(hint, displayName)
            );
        }
    }

    private record RelationHint(String uniqueId, String name, String mappingHint) {}

    private record PendingItem(
        String dbtUniqueId,
        Action action,
        ConversionMode conversionMode,
        JsonNode proposedModelSpec,
        JsonNode proposedImplementation,
        List<PreviewIssue> issues,
        String modelSpecChecksum,
        UUID currentModelSpecId,
        Integer currentRevision,
        JsonNode dependencySnapshot,
        ArrayNode sourceSnapshot,
        String ownerIdentity,
        String implementationChecksum,
        String effectiveSqlChecksum,
        UUID targetModelSpecId,
        int targetRevision,
        int targetImplementationRevision,
        int expectedModelRevision,
        String expectedModelChecksum,
        String expectedModelStatus,
        int expectedImplementationRevision,
        String expectedImplementationChecksum,
        ModelType modelType,
        JsonNode artifact,
        JsonNode evidence,
        JsonNode changeSummary
    ) {}

    private record PreviewBuild(
        UUID runId,
        String previewHash,
        RunStatus status,
        Instant createdAt,
        Instant expiresAt,
        PreviewSummary summary,
        List<PreviewItem> items,
        List<PendingItem> pendingItems,
        JsonNode contextSnapshot,
        SanitizedPayload applyPayload,
        ApplyPlan applyPlan,
        String applyPlanChecksum
    ) {}

    private static final class PackageGraph {

        private final Map<String, PackageModel> models;
        private final Map<String, TechnicalNode> technicalNodes;
        private final Map<String, SourceNode> sources;
        private final Map<String, List<String>> dependencies;
        private final Set<String> nodes;

        private PackageGraph(
            Map<String, PackageModel> models,
            Map<String, TechnicalNode> technicalNodes,
            Map<String, SourceNode> sources,
            Map<String, List<String>> dependencies
        ) {
            this.models = models;
            this.technicalNodes = technicalNodes;
            this.sources = sources;
            this.dependencies = dependencies;
            TreeSet<String> allNodes = new TreeSet<>();
            allNodes.addAll(models.keySet());
            allNodes.addAll(technicalNodes.keySet());
            allNodes.addAll(sources.keySet());
            this.nodes = Set.copyOf(allNodes);
        }

        static PackageGraph from(ModelPackage modelPackage) {
            TreeMap<String, PackageModel> models = new TreeMap<>();
            TreeMap<String, TechnicalNode> technicalNodes = new TreeMap<>();
            TreeMap<String, SourceNode> sources = new TreeMap<>();
            TreeMap<String, List<String>> dependencies = new TreeMap<>();
            for (PackageModel model : safe(modelPackage.models())) {
                models.put(model.dbtUniqueId(), model);
                dependencies.put(model.dbtUniqueId(), sorted(model.dependencies()));
            }
            for (TechnicalNode technicalNode : safe(modelPackage.technicalNodes())) {
                technicalNodes.put(technicalNode.dbtUniqueId(), technicalNode);
                dependencies.put(technicalNode.dbtUniqueId(), sorted(technicalNode.dependencies()));
            }
            for (SourceNode source : safe(modelPackage.sources())) {
                sources.put(source.dbtUniqueId(), source);
                dependencies.put(source.dbtUniqueId(), List.of());
            }
            return new PackageGraph(
                Map.copyOf(models),
                Map.copyOf(technicalNodes),
                Map.copyOf(sources),
                Map.copyOf(dependencies)
            );
        }

        TechnicalNode technicalNode(String id) {
            return technicalNodes.get(id);
        }

        Map<String, SourceNode> sources() {
            return sources;
        }

        Set<String> nodes() {
            return nodes;
        }

        TreeSet<String> canonicalDependencies(String root, Collection<String> canonicalIds) {
            Set<String> canonical = new HashSet<>(canonicalIds);
            TreeSet<String> result = new TreeSet<>();
            HashSet<String> visited = new HashSet<>();
            for (String dependency : dependencies.getOrDefault(root, List.of())) {
                collectCanonical(dependency, canonical, visited, result);
            }
            return result;
        }

        TreeSet<String> reachableSources(String root) {
            TreeSet<String> result = new TreeSet<>();
            HashSet<String> visited = new HashSet<>();
            for (String dependency : dependencies.getOrDefault(root, List.of())) {
                collectSources(dependency, visited, result);
            }
            return result;
        }

        TreeSet<String> technicalPathNodes(String root) {
            TreeSet<String> result = new TreeSet<>();
            HashSet<String> visited = new HashSet<>();
            for (String dependency : dependencies.getOrDefault(root, List.of())) {
                collectTechnical(dependency, visited, result);
            }
            return result;
        }

        Set<String> reachableNodes(String root) {
            TreeSet<String> result = new TreeSet<>();
            collectReachable(root, new HashSet<>(), result);
            return result;
        }

        Set<String> cycleNodes() {
            HashMap<String, Integer> states = new HashMap<>();
            ArrayList<String> stack = new ArrayList<>();
            TreeSet<String> cycles = new TreeSet<>();
            for (String node : new TreeSet<>(nodes)) {
                detectCycles(node, states, stack, cycles);
            }
            return Set.copyOf(cycles);
        }

        private void collectCanonical(
            String node,
            Set<String> canonical,
            Set<String> visited,
            Set<String> result
        ) {
            if (canonical.contains(node)) {
                result.add(node);
                return;
            }
            if (!visited.add(node) || sources.containsKey(node)) {
                return;
            }
            for (String dependency : dependencies.getOrDefault(node, List.of())) {
                collectCanonical(dependency, canonical, visited, result);
            }
        }

        private void collectSources(String node, Set<String> visited, Set<String> result) {
            if (sources.containsKey(node)) {
                result.add(node);
                return;
            }
            if (models.containsKey(node) || !visited.add(node)) {
                return;
            }
            for (String dependency : dependencies.getOrDefault(node, List.of())) {
                collectSources(dependency, visited, result);
            }
        }

        private void collectTechnical(String node, Set<String> visited, Set<String> result) {
            if (models.containsKey(node) || sources.containsKey(node) || !visited.add(node)) {
                return;
            }
            if (technicalNodes.containsKey(node)) {
                result.add(node);
            }
            for (String dependency : dependencies.getOrDefault(node, List.of())) {
                collectTechnical(dependency, visited, result);
            }
        }

        private void collectReachable(String node, Set<String> visited, Set<String> result) {
            if (!visited.add(node)) {
                return;
            }
            result.add(node);
            for (String dependency : dependencies.getOrDefault(node, List.of())) {
                collectReachable(dependency, visited, result);
            }
        }

        private void detectCycles(
            String node,
            Map<String, Integer> states,
            List<String> stack,
            Set<String> cycles
        ) {
            int state = states.getOrDefault(node, 0);
            if (state == 2) {
                return;
            }
            if (state == 1) {
                int start = stack.indexOf(node);
                if (start >= 0) {
                    cycles.addAll(stack.subList(start, stack.size()));
                }
                cycles.add(node);
                return;
            }
            states.put(node, 1);
            stack.add(node);
            for (String dependency : dependencies.getOrDefault(node, List.of())) {
                detectCycles(dependency, states, stack, cycles);
            }
            stack.remove(stack.size() - 1);
            states.put(node, 2);
        }

        private static List<String> sorted(List<String> values) {
            return safe(values).stream().filter(Objects::nonNull).map(String::trim).filter(value -> !value.isEmpty()).sorted().toList();
        }
    }
}
