package com.yuzhi.dts.ingestion.web.rest;

import com.yuzhi.dts.ingestion.service.IngestionTaskService;
import com.yuzhi.dts.ingestion.service.dto.IngestionTaskDTO;
import com.yuzhi.dts.ingestion.service.etl.OdsTemplateAlignmentService;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/ingestion/tasks")
public class OdsTemplateAlignmentResource {

    private static final int MAX_BATCH_CREATE = 100;
    private static final String INFRA_MAINTAINER_EXPRESSION =
        "hasAnyAuthority("
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).ADMIN, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).OP_ADMIN, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INST_DATA_OWNER, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).DEPT_DATA_OWNER, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).INST_LEADER, "
            + "T(com.yuzhi.dts.ingestion.security.AuthoritiesConstants).DEPT_LEADER"
            + ")";

    private final OdsTemplateAlignmentService alignmentService;
    private final IngestionTaskService taskService;

    public OdsTemplateAlignmentResource(
        OdsTemplateAlignmentService alignmentService,
        IngestionTaskService taskService
    ) {
        this.alignmentService = alignmentService;
        this.taskService = taskService;
    }

    @PostMapping("/{id}/align-template")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<OdsTemplateAlignmentService.AlignTemplateResult> alignTemplate(
        @PathVariable Long id,
        @RequestBody OdsTemplateAlignmentService.AlignTemplateRequest request
    ) {
        try {
            return ResponseEntity.ok(alignmentService.alignTaskToTemplate(id, request));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        } catch (IllegalStateException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage());
        }
    }

    public record BatchCreateRequest(List<IngestionTaskDTO> tasks) {}

    public record BatchCreateError(int index, String name, String message) {}

    public record BatchCreateResponse(
        int total,
        int createdCount,
        int failedCount,
        List<IngestionTaskDTO> created,
        List<BatchCreateError> errors
    ) {}

    @PostMapping("/batch-create")
    @PreAuthorize(INFRA_MAINTAINER_EXPRESSION)
    public ResponseEntity<BatchCreateResponse> batchCreate(@RequestBody BatchCreateRequest request) {
        List<IngestionTaskDTO> items = request == null || request.tasks() == null ? List.of() : request.tasks();
        if (items.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INGESTION_BATCH_CREATE_EMPTY：批量创建任务列表不能为空");
        }
        if (items.size() > MAX_BATCH_CREATE) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "INGESTION_BATCH_CREATE_LIMIT_EXCEEDED：单次批量创建最多支持 " + MAX_BATCH_CREATE + " 个任务，请分批提交"
            );
        }
        List<IngestionTaskDTO> created = new ArrayList<>();
        List<BatchCreateError> errors = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            IngestionTaskDTO dto = items.get(i);
            try {
                created.add(taskService.create(dto));
            } catch (Exception ex) {
                String msg = ex instanceof ResponseStatusException rse && rse.getReason() != null
                    ? rse.getReason()
                    : ex.getMessage();
                errors.add(new BatchCreateError(i, dto == null ? null : dto.getName(), msg));
            }
        }
        return ResponseEntity.ok(new BatchCreateResponse(items.size(), created.size(), errors.size(), created, errors));
    }
}
