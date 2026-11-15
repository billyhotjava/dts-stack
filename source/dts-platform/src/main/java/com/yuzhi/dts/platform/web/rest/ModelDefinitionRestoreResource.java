package com.yuzhi.dts.platform.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionRestoreService;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionRestoreService.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecApplicationService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Explicit historical design command, with source and current-head pins supplied separately. */
@RestController
@RequestMapping("/api/modeling/model-specs/{id}")
public class ModelDefinitionRestoreResource {
    private final ModelDefinitionRestoreService service;
    private final WarehousePlanActorProvider actors;
    private final String tenant;

    public ModelDefinitionRestoreResource(ModelDefinitionRestoreService service,WarehousePlanActorProvider actors,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service=service;this.actors=actors;this.tenant=tenant;
    }

    @PostMapping("/revisions/{sourceRevision}/restore")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Result>> restore(@PathVariable UUID id,@PathVariable int sourceRevision,@RequestBody JsonNode body) {
        Command command=command(sourceRevision,body);
        var actor=actors.currentActor();
        Result result=service.restore(tenant,actor==null?null:actor.ownerId(),id,command);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).eTag(ModelSpecApplicationService.etag(result.modelSpec()))
            .body(ApiResponses.ok(result));
    }

    @GetMapping("/revisions/{revision}/restore-source")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Provenance>> provenance(@PathVariable UUID id,@PathVariable int revision) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(service.provenance(tenant,id,revision)));
    }

    private static Command command(int revision,JsonNode body) {
        Set<String> fields=Set.of("sourceChecksum","expectedRevision","expectedChecksum","comment");
        if(!body.isObject())throw invalid();
        var names=body.fieldNames();
        while(names.hasNext())if(!fields.contains(names.next()))throw invalid();
        if(!body.path("sourceChecksum").isTextual() || !body.path("expectedChecksum").isTextual() ||
            !body.path("expectedRevision").isIntegralNumber() || !body.path("expectedRevision").canConvertToInt())throw invalid();
        JsonNode comment=body.get("comment");
        if(comment!=null && !comment.isNull() && !comment.isTextual())throw invalid();
        return new Command(revision,body.get("sourceChecksum").textValue(),body.get("expectedRevision").intValue(),
            body.get("expectedChecksum").textValue(),comment==null||comment.isNull()?null:comment.textValue());
    }

    private static ModelSpecException invalid() {
        return new ModelSpecException("MODEL_DEFINITION_RESTORE_REQUEST_INVALID","历史设计恢复字段或类型无效",ModelSpecException.Kind.BAD_REQUEST);
    }

    @ExceptionHandler(ModelSpecException.class)
    public ResponseEntity<ApiResponse<Object>> failure(ModelSpecException error) {
        HttpStatus status=switch(error.kind()) {
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
            case UNPROCESSABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case PRECONDITION_REQUIRED -> HttpStatus.PRECONDITION_REQUIRED;
        };
        return ResponseEntity.status(status).body(new ApiResponse<>(ResultStatus.ERROR.getCode(),error.getMessage(),error.code(),error.details()));
    }
}
