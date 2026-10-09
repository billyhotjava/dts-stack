package com.yuzhi.dts.platform.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.service.modeling.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/modeling/model-specs/{id}/definition-inputs")
public class ModelDefinitionInputsResource {
    private final ModelDefinitionInputsService drafts;
    private final ModelSpecApplicationService models;
    private final ModelSpecUpdateRequestDecoder decoder;
    private final WarehousePlanActorProvider actors;
    private final String tenant;
    public ModelDefinitionInputsResource(ModelDefinitionInputsService drafts, ModelSpecApplicationService models,
        ModelSpecUpdateRequestDecoder decoder, WarehousePlanActorProvider actors,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.drafts = drafts; this.models = models; this.decoder = decoder; this.actors = actors; this.tenant = tenant;
    }
    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<ModelDefinitionInputsService.Saved>> get(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(drafts.load(tenant, actor(), models.get(tenant, id))));
    }
    public record Request(JsonNode definition, JsonNode inputs, String expectedInputsEtag) {}
    public record Result(ModelSpecContract.ModelSpecView model, ModelDefinitionInputsService.Saved definitionInputs) {}
    @PutMapping
    @PreAuthorize("isAuthenticated()")
    @Transactional
    public ResponseEntity<ApiResponse<Result>> save(@PathVariable UUID id,
        @RequestHeader(value="If-Match", required=false) String ifMatch, @RequestBody Request request) {
        var current = models.get(tenant, id);
        if (!ModelSpecApplicationService.etag(current).equals(ifMatch)) throw new ModelSpecException(
            "MODEL_SPEC_REVISION_CONFLICT", "模型版本已变化，请保留草稿并重新打开", ModelSpecException.Kind.CONFLICT);
        if (request == null) throw new ModelSpecException("MODEL_SPEC_REQUEST_INVALID", "缺少模型定义", ModelSpecException.Kind.BAD_REQUEST);
        var decoded = decoder.decodeDefinition(request.definition());
        if (!decoded.valid()) throw new ModelSpecException("MODEL_SPEC_REQUEST_INVALID", "模型定义不合法", ModelSpecException.Kind.UNPROCESSABLE, decoded.issues());
        String actor = actor();
        var model = models.updateDefinition(tenant, actor, id,
            new ModelSpecApplicationService.ExpectedVersion(id, current.revision(), current.checksum()), decoded.command());
        var saved = drafts.save(tenant, actor, model, request.inputs(), request.expectedInputsEtag(), false);
        return ResponseEntity.ok().eTag(ModelSpecApplicationService.etag(model)).body(ApiResponses.ok(new Result(model, saved)));
    }
    private String actor() {
        var actor = actors.currentActor();
        if (actor == null || actor.ownerId() == null) throw new ModelSpecException("MODEL_DEFINITION_INPUTS_FORBIDDEN", "请登录后操作", ModelSpecException.Kind.FORBIDDEN);
        return actor.ownerId();
    }
    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> error(ModelSpecException exception) {
        HttpStatus status = switch (exception.kind()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST; case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case FORBIDDEN -> HttpStatus.FORBIDDEN; case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT; case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(), exception.getMessage(), exception.code(), exception.details()));
    }
}
