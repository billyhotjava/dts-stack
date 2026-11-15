package com.yuzhi.dts.platform.web.rest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationService;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecException;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Model-local definition facts; the server identity and service permissions authorize every write. */
@RestController
@RequestMapping("/api/modeling/model-specs/{id}")
public class ModelDefinitionPublicationResource {
    private final ModelDefinitionPublicationService service;
    private final ObjectMapper mapper;
    private final String tenant;
    public ModelDefinitionPublicationResource(ModelDefinitionPublicationService service,ObjectMapper mapper,
        @Value("${dts.platform.modeling.default-tenant-id:default}") String tenant) {
        this.service=service;this.mapper=mapper;this.tenant=tenant;
    }

    @GetMapping("/definition-publication")
    public ResponseEntity<ApiResponse<Fact>> fact(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponses.ok(service.read(tenant,id)));
    }

    @GetMapping("/definition-publications")
    public ResponseEntity<ApiResponse<PublicationPage>> publications(@PathVariable UUID id,
        @RequestParam(required=false) UUID beforePublicationId,@RequestParam(defaultValue="20") int limit) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponses.ok(service.publications(tenant,id,beforePublicationId,limit)));
    }

    @PostMapping("/definition-publications")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<CommandResult>> publish(@PathVariable UUID id,@RequestBody JsonNode body)
        throws JsonProcessingException {
        shape(body,true);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponses.ok(service.publish(tenant,id,mapper.treeToValue(body,PublishCommand.class))));
    }

    @PostMapping("/definition-publications/{publicationId}/withdraw")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<CommandResult>> withdraw(@PathVariable UUID id,@PathVariable UUID publicationId,
        @RequestBody JsonNode body) throws JsonProcessingException {
        shape(body,false);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(ApiResponses.ok(service.withdraw(tenant,id,publicationId,mapper.treeToValue(body,WithdrawCommand.class))));
    }

    private static void shape(JsonNode body,boolean publish) {
        Set<String> fields=publish ? Set.of("revision","checksum","expectedEventId","idempotencyKey","comment")
            : Set.of("expectedEventId","idempotencyKey","comment");
        if (!body.isObject()) throw invalid();
        var names=body.fieldNames();
        while (names.hasNext()) if (!fields.contains(names.next())) throw invalid();
        if (!body.path("idempotencyKey").isTextual() ||
            publish && (!body.path("revision").isIntegralNumber() || !body.path("revision").canConvertToInt() ||
                !body.path("checksum").isTextual())) throw invalid();
        for (String optional:Set.of("expectedEventId","comment")) {
            JsonNode value=body.get(optional);
            if (value!=null && !value.isNull() && !value.isTextual()) throw invalid();
        }
    }

    private static ModelSpecException invalid() {
        return new ModelSpecException("MODEL_DEFINITION_COMMAND_INVALID","定义操作字段或类型无效",
            ModelSpecException.Kind.BAD_REQUEST);
    }

    @ExceptionHandler(JsonProcessingException.class)
    public ResponseEntity<ApiResponse<Void>> invalidJson(JsonProcessingException error) {
        return ResponseEntity.badRequest().body(ApiResponses.error("MODEL_DEFINITION_COMMAND_INVALID","定义操作字段或标识格式无效"));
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
