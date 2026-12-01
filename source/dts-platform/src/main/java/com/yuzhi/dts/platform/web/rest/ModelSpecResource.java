package com.yuzhi.dts.platform.web.rest;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.service.modeling.ModelingContextInitializationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.CreateResult;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.ExpectedVersion;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService.StandardElementBindingPatch;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationMaintenanceService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.FieldIssue;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelField;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelType;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.UpdateModelSpecCommand;
import com.yuzhi.dts.platform.service.modeling.DimensionModelCreateRequestDecoder;
import com.yuzhi.dts.platform.service.modeling.ModelSpecCreateRequestDecoder;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStageGateService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecStageGateService.GateView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecUpdateRequestDecoder;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Strict canonical REST boundary for objectless ModelSpecs. */
@RestController
@RequestMapping("/api/modeling/model-specs")
public class ModelSpecResource {
    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.service.modeling.ModelDefinitionInputsService definitionInputs;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ModelImplementationMaintenanceService maintenance;


    private static final String MODELING_MAINTAINER_EXPRESSION =
        "isAuthenticated()";
    private static final Pattern STRONG_ETAG = Pattern.compile(
        "^\\\"model-spec:([0-9a-fA-F-]{36}):([1-9][0-9]*):([0-9a-f]{64})\\\"$"
    );

    private final ModelSpecApplicationService service;
    private final ModelSpecCreateRequestDecoder createDecoder;
    private final ModelSpecUpdateRequestDecoder updateDecoder;
    private final ModelSpecStageGateService stageGates;
    private final WarehousePlanActorProvider actorProvider;
    private final ModelingContextInitializationService contexts;
    private final String serverTenantId;

    public ModelSpecResource(
        ModelSpecApplicationService service,
        ModelSpecCreateRequestDecoder createDecoder,
        ModelSpecUpdateRequestDecoder updateDecoder,
        ModelSpecStageGateService stageGates,
        WarehousePlanActorProvider actorProvider,
        ModelingContextInitializationService contexts,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String serverTenantId
    ) {
        this.service = service;
        this.createDecoder = createDecoder;
        this.updateDecoder = updateDecoder;
        this.stageGates = stageGates;
        this.actorProvider = actorProvider;
        this.contexts = contexts;
        this.serverTenantId = serverTenantId;
    }

    @PostMapping
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<ModelSpecView>> create(@RequestBody JsonNode body) {
        return contexts.withContext(serverTenantId, actorProvider.currentActor(), java.util.Collections.singletonList(body),
            resolved -> createResolved(resolved.getFirst()));
    }

    private ResponseEntity<ApiResponse<ModelSpecView>> createResolved(JsonNode body) {
        ModelSpecCreateRequestDecoder.DecodeResult decoded = createDecoder.decode(body);
        if (!decoded.valid()) throw invalidRequest(decoded.issues());
        if (DimensionModelCreateRequestDecoder.isInternalIdempotencyKey(decoded.command().idempotencyKey())) {
            throw invalidRequest(
                List.of(
                    new FieldIssue(
                        "MODEL_SPEC_IDEMPOTENCY_KEY_RESERVED",
                        "idempotencyKey",
                        ModelSpecContract.IssueSeverity.ERROR,
                        "The idempotency key uses a server-reserved namespace"
                    )
                )
            );
        }
        CreateResult result = service.create(serverTenantId, actorId(), decoded.command());
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity
            .status(status)
            .location(URI.create("/api/modeling/model-specs/" + result.modelSpec().id()))
            .eTag(ModelSpecApplicationService.etag(result.modelSpec()))
            .body(ApiResponses.ok(result.modelSpec()));
    }

    @GetMapping("/creation-context")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<ModelingContextInitializationService.CreationContext>> creationContext(@RequestParam(required = false) String departmentCode) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponses.ok(contexts.context(serverTenantId, departmentCode)));
    }

    /**
     * Explicitly creates (or returns) the selected department's public layer without saving a model, so entry
     * points such as reverse import do not depend on a prior workbench save. Same plan path as the first save.
     */
    @PostMapping("/creation-context")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<ModelingContextInitializationService.CreationContext>> initializeCreationContext(
        @RequestBody(required = false) InitializeCreationContextRequest request
    ) {
        String departmentCode = request == null ? null : request.departmentCode();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponses.ok(contexts.initialize(serverTenantId, actorProvider.currentActor(), departmentCode)));
    }

    public record InitializeCreationContextRequest(String departmentCode) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CreationContext(UUID planId) {}

    @GetMapping
    public ApiResponse<List<ModelSpecView>> list(
        @RequestParam(required = false) UUID planId,
        @RequestParam(required = false) UUID domainId,
        @RequestParam(required = false) ModelType modelType,
        @RequestParam(required = false) Layer layer
    ) {
        return ApiResponses.ok(service.list(serverTenantId, planId, domainId, modelType, layer));
    }

    @GetMapping(params = "includeTaskEligibility=true")
    public ApiResponse<List<ModelSpecApplicationService.WorkbenchModel>> listWorkbenchModels(
        @RequestParam(required = false) UUID planId,
        @RequestParam(required = false) UUID domainId,
        @RequestParam(required = false) ModelType modelType,
        @RequestParam(required = false) Layer layer
    ) {
        return ApiResponses.ok(service.listWorkbenchModels(serverTenantId, planId, domainId, modelType, layer));
    }

    @PostMapping("/naming/validate")
    public ApiResponse<NamingValidationView> validatePhysicalName(@RequestBody NamingValidationRequest request) {
        List<FieldIssue> issues = ModelSpecContract.validatePhysicalName(
            request == null ? null : request.physicalName()
        );
        return ApiResponses.ok(new NamingValidationView(issues.isEmpty(), issues));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<ModelSpecView>> get(@PathVariable UUID id) {
        ModelSpecView view = service.get(serverTenantId, id);
        return ResponseEntity.ok().eTag(ModelSpecApplicationService.etag(view)).body(ApiResponses.ok(view));
    }

    @GetMapping("/{id}/revisions")
    public ResponseEntity<ApiResponse<ModelSpecApplicationService.RevisionPage>> revisions(
        @PathVariable UUID id,
        @RequestParam(required = false) Integer beforeRevision,
        @RequestParam(defaultValue = "20") int limit
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponses.ok(service.revisions(serverTenantId, id, beforeRevision, limit)));
    }

    public record DefinitionRulesView(String scope, GateView rules) {}

    /** Read-only definition checks; this is not an authorization or runtime readiness decision. */
    @GetMapping("/{id}/definition-rules")
    public ResponseEntity<ApiResponse<DefinitionRulesView>> definitionRules(@PathVariable UUID id) {
        ModelSpecView model = service.get(serverTenantId, id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponses.ok(new DefinitionRulesView("DEFINITION_RULES", stageGates.evaluateDefinitionRules(serverTenantId, model))));
    }

    @GetMapping("/{id}/revision-comparison")
    public ResponseEntity<ApiResponse<ModelSpecApplicationService.DefinitionComparison>> compareRevisions(
        @PathVariable UUID id,
        @RequestParam int fromRevision,
        @RequestParam int toRevision,
        @RequestParam(defaultValue = "0") int offset,
        @RequestParam(defaultValue = "20") int limit
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponses.ok(service.compareRevisions(serverTenantId, id, fromRevision, toRevision, offset, limit)));
    }

    @GetMapping("/{id}/revisions/{revision}")
    public ResponseEntity<ApiResponse<ModelSpecView>> revision(
        @PathVariable UUID id,
        @PathVariable int revision
    ) {
        ModelSpecView view = service.revision(serverTenantId, new ModelRevisionRef(id, revision));
        return ResponseEntity.ok().eTag(ModelSpecApplicationService.etag(view)).body(ApiResponses.ok(view));
    }

    /** Saves only a DRAFT model's logical definition; implementation remains owned by authoring. */
    @PutMapping("/{id}/definition")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<ModelSpecView>> updateDefinition(
        @PathVariable UUID id,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody JsonNode body
    ) {
        ModelSpecUpdateRequestDecoder.DecodeResult decoded = updateDecoder.decodeDefinition(body);
        if (!decoded.valid()) throw invalidRequest(decoded.issues());
        if (definitionInputs != null) definitionInputs.requireModernClient(serverTenantId, id);
        requireOfflineFieldNamesKept(id, decoded.command());
        ModelSpecView view = service.updateDefinition(serverTenantId, actorId(), id, parseExpected(ifMatch), decoded.command());
        return ResponseEntity.ok().eTag(ModelSpecApplicationService.etag(view)).body(ApiResponses.ok(view));
    }

    @GetMapping("/{id}/stage-gates")
    public ApiResponse<List<GateView>> stageGates(@PathVariable UUID id) {
        return ApiResponses.ok(stageGates.evaluateAll(serverTenantId, id));
    }

    @GetMapping("/{id}/dependencies")
    public ApiResponse<ModelSpecApplicationService.DependencyGraph> dependencies(@PathVariable UUID id) {
        return ApiResponses.ok(service.dependencyGraph(serverTenantId, id));
    }

    @PostMapping("/{id}/reclassify-preview")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ApiResponse<ModelSpecApplicationService.ReclassificationPreview> previewReclassification(
        @PathVariable UUID id,
        @RequestBody ModelSpecApplicationService.ReclassificationPreviewRequest request
    ) {
        return ApiResponses.ok(service.previewReclassification(serverTenantId, actorId(), id, request));
    }

    @PostMapping("/{id}/reclassify")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<ModelSpecView>> reclassify(
        @PathVariable UUID id,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody ModelSpecApplicationService.ReclassificationCommand command
    ) {
        ExpectedVersion expected = parseExpected(ifMatch);
        if (!id.equals(expected.modelSpecId())) {
            throw new ModelSpecException(
                "MODEL_SPEC_IF_MATCH_INVALID",
                "If-Match identifies a different ModelSpec",
                ModelSpecException.Kind.BAD_REQUEST
            );
        }
        ModelSpecView view = service.reclassify(serverTenantId, actorId(), id, expected, command);
        return ResponseEntity.ok().eTag(ModelSpecApplicationService.etag(view)).body(ApiResponses.ok(view));
    }

    @PostMapping("/{id}/standard-element-bindings")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<ModelSpecView>> applyStandardElementBindings(
        @PathVariable UUID id,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody StandardElementBindingsRequest request
    ) {
        ExpectedVersion expected = parseExpected(ifMatch);
        if (!id.equals(expected.modelSpecId())) {
            throw new ModelSpecException(
                "MODEL_SPEC_IF_MATCH_INVALID",
                "If-Match identifies a different ModelSpec",
                ModelSpecException.Kind.BAD_REQUEST
            );
        }
        ModelSpecView view = service.applyStandardElementBindings(
            serverTenantId,
            actorId(),
            id,
            expected,
            request == null ? null : request.bindings()
        );
        return ResponseEntity.ok().eTag(ModelSpecApplicationService.etag(view)).body(ApiResponses.ok(view));
    }

    /**
     * S106 F2-T04: guarded here, at the user's HTTP entry, rather than in the application service, whose update is
     * shared by imports and internal synchronisation that legitimately change an offline model's fields.
     */
    private void requireOfflineFieldNamesKept(UUID id, UpdateModelSpecCommand command) {
        if (maintenance == null || command == null) return;
        boolean offline = ModelImplementationMaintenanceService.OFFLINE_DBT.equals(maintenance.maintainedBy(serverTenantId, id));
        if (!offline && !maintenance.importedOdsStructure(serverTenantId, id)) return;
        List<ModelField> current = java.util.Objects.requireNonNullElse(service.get(serverTenantId, id).fields(), List.<ModelField>of());
        // A PUT replaces the definition: omitted fields mean no fields, not "keep".
        List<ModelField> next = java.util.Objects.requireNonNullElse(command.fields(), List.<ModelField>of());
        if (offline) ModelImplementationMaintenanceService.requireSameFieldStructure(id, current, next);
        else ModelImplementationMaintenanceService.requireSameImportedOdsStructure(id, current, next);
    }

    public record StandardElementBindingsRequest(List<StandardElementBindingPatch> bindings) {}

    @PutMapping("/{id}")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<ModelSpecView>> update(
        @PathVariable UUID id,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody JsonNode body
    ) {
        ExpectedVersion expected = parseExpected(ifMatch);
        if (!id.equals(expected.modelSpecId())) {
            throw new ModelSpecException(
                "MODEL_SPEC_IF_MATCH_INVALID",
                "If-Match identifies a different ModelSpec",
                ModelSpecException.Kind.BAD_REQUEST
            );
        }
        ModelSpecUpdateRequestDecoder.DecodeResult decoded = updateDecoder.decode(body);
        if (!decoded.valid()) throw invalidRequest(decoded.issues());
        requireOfflineFieldNamesKept(id, decoded.command());
        ModelSpecView view = service.update(serverTenantId, actorId(), id, expected, decoded.command());
        return ResponseEntity.ok().eTag(ModelSpecApplicationService.etag(view)).body(ApiResponses.ok(view));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<Void>> deleteDraft(
        @PathVariable UUID id,
        @RequestHeader(value = "If-Match", required = false) String ifMatch
    ) {
        ExpectedVersion expected = parseExpected(ifMatch);
        if (!id.equals(expected.modelSpecId())) {
            throw new ModelSpecException(
                "MODEL_SPEC_IF_MATCH_INVALID",
                "If-Match identifies a different ModelSpec",
                ModelSpecException.Kind.BAD_REQUEST
            );
        }
        service.deleteDraft(serverTenantId, actorId(), id, expected);
        return ResponseEntity.ok(ApiResponses.ok((Void) null));
    }

    @GetMapping("/{id}/deletion-preview")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelDeletionService.Preview>> deletionPreview(@PathVariable UUID id) {
        return ResponseEntity.ok(ApiResponses.ok(service.deletionPreview(serverTenantId,actorId(),id)));
    }

    public record DeletionPreviewRequest(List<UUID> modelSpecIds) {}

    @PostMapping("/deletion-preview")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelDeletionService.Preview>> deletionPreview(
            @RequestBody DeletionPreviewRequest request) {
        return ResponseEntity.ok(ApiResponses.ok(service.deletionPreview(serverTenantId,actorId(),
            request == null ? null : request.modelSpecIds())));
    }

    public record BatchDeleteItem(UUID modelSpecId, String etag) {}

    public record BatchDeleteRequest(List<BatchDeleteItem> items) {}

    @PostMapping("/batch-delete")
    @PreAuthorize(MODELING_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<com.yuzhi.dts.platform.service.modeling.ModelDeletionService.Preview>> batchDelete(
        @RequestBody(required = false) BatchDeleteRequest request
    ) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw new ModelSpecException("MODEL_SPEC_DELETE_SCOPE_INVALID", "请选择要删除的模型", ModelSpecException.Kind.BAD_REQUEST);
        }
        List<ExpectedVersion> expected = new java.util.ArrayList<>();
        for (BatchDeleteItem item : request.items()) {
            if (item == null || item.modelSpecId() == null) {
                throw new ModelSpecException("MODEL_SPEC_DELETE_SCOPE_INVALID", "删除列表包含无效模型", ModelSpecException.Kind.BAD_REQUEST);
            }
            ExpectedVersion parsed = parseExpected(item.etag());
            if (!item.modelSpecId().equals(parsed.modelSpecId())) {
                throw new ModelSpecException("MODEL_SPEC_IF_MATCH_INVALID", "If-Match identifies a different ModelSpec", ModelSpecException.Kind.BAD_REQUEST);
            }
            expected.add(parsed);
        }
        return ResponseEntity.ok(ApiResponses.ok(service.deleteBatch(serverTenantId, actorId(), expected)));
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> handleModelSpecError(ModelSpecException exception) {
        HttpStatus status = switch (exception.kind()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
        };
        ApiResponse<Object> response = new ApiResponse<>(
            ResultStatus.ERROR.getCode(),
            exception.getMessage(),
            exception.code(),
            exception.details()
        );
        return ResponseEntity.status(status).body(response);
    }

    private ExpectedVersion parseExpected(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new ModelSpecException(
                "MODEL_SPEC_IF_MATCH_REQUIRED",
                "A strong If-Match precondition is required",
                ModelSpecException.Kind.PRECONDITION_REQUIRED
            );
        }
        Matcher matcher = STRONG_ETAG.matcher(ifMatch.trim());
        if (!matcher.matches()) {
            throw new ModelSpecException(
                "MODEL_SPEC_IF_MATCH_INVALID",
                "If-Match must be a strong canonical ModelSpec ETag",
                ModelSpecException.Kind.BAD_REQUEST
            );
        }
        try {
            return new ExpectedVersion(UUID.fromString(matcher.group(1)), Integer.parseInt(matcher.group(2)), matcher.group(3));
        } catch (IllegalArgumentException exception) {
            throw new ModelSpecException(
                "MODEL_SPEC_IF_MATCH_INVALID",
                "If-Match must be a strong canonical ModelSpec ETag",
                ModelSpecException.Kind.BAD_REQUEST
            );
        }
    }

    private String actorId() {
        WarehousePlanActorProvider.WarehousePlanActor actor = actorProvider.currentActor();
        return actor == null ? null : actor.ownerId();
    }

    private static ModelSpecException invalidRequest(Object issues) {
        return new ModelSpecException(
            "MODEL_SPEC_REQUEST_INVALID",
            "ModelSpec request contains invalid fields",
            ModelSpecException.Kind.UNPROCESSABLE,
            issues
        );
    }

    public record NamingValidationRequest(String physicalName) {}

    public record NamingValidationView(boolean valid, List<FieldIssue> issues) {}
}
