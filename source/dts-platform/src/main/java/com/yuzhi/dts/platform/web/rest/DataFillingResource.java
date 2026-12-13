package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.domain.filling.FillForm;
import com.yuzhi.dts.platform.domain.filling.FillSubmission;
import com.yuzhi.dts.platform.domain.filling.FillTask;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.filling.DataFillingService;
import com.yuzhi.dts.platform.service.filling.FillingOdsTable;
import com.yuzhi.dts.platform.service.filling.FillingOdsTargets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/filling")
@PreAuthorize("isAuthenticated()")
public class DataFillingResource {

    private static final String MAINTAIN =
        "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).CATALOG_MAINTAINERS)";
    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    );
    private static final MediaType CSV_MEDIA_TYPE = MediaType.parseMediaType("text/csv; charset=UTF-8");

    private final DataFillingService fillingService;

    public DataFillingResource(DataFillingService fillingService) {
        this.fillingService = fillingService;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private FillingOdsTargets targets;

    @GetMapping("/targets/sources")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<List<FillingOdsTargets.Source>> targetSources() {
        return ApiResponses.ok(targets.sources());
    }

    @GetMapping("/targets/schemas")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<List<String>> targetSchemas(@RequestParam(required = false) UUID sourceId) {
        return ApiResponses.ok(targets.schemas(sourceId));
    }

    @GetMapping("/targets/tables")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<List<String>> targetTables(@RequestParam(required = false) UUID sourceId, @RequestParam String schema) {
        return ApiResponses.ok(targets.tables(sourceId, schema));
    }

    @GetMapping("/targets/columns")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<List<FillingOdsTable.Column>> targetColumns(
        @RequestParam(required = false) UUID sourceId, @RequestParam String schema, @RequestParam String table
    ) {
        return ApiResponses.ok(targets.columns(sourceId, schema, table));
    }

    @GetMapping("/forms")
    public ApiResponse<List<FillForm>> listForms(
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String keyword
    ) {
        return ApiResponses.ok(fillingService.listForms(status, keyword));
    }

    @GetMapping("/forms/{id}")
    public ApiResponse<FillForm> getForm(@PathVariable UUID id) {
        return ApiResponses.ok(fillingService.getForm(id));
    }

    @PostMapping("/forms")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<FillForm> createForm(@RequestBody Map<String, Object> body) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("system");
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        return ApiResponses.ok(fillingService.createForm(body, user, dept));
    }

    @PutMapping("/forms/{id}")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<FillForm> updateForm(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return ApiResponses.ok(fillingService.updateForm(id, body));
    }

    @PostMapping("/forms/{id}/publish")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<FillForm> publishForm(@PathVariable UUID id) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(fillingService.publishForm(id, user));
    }

    @DeleteMapping("/forms/{id}")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<Boolean> deleteForm(@PathVariable UUID id) {
        fillingService.deleteForm(id);
        return ApiResponses.ok(Boolean.TRUE);
    }

    @GetMapping("/tasks")
    public ApiResponse<List<Map<String, Object>>> listTasks(
        @RequestParam(required = false) UUID formId,
        @RequestParam(required = false) String status
    ) {
        return ApiResponses.ok(fillingService.listTasks(formId, status));
    }

    @PostMapping("/tasks")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<FillTask> createTask(@RequestBody Map<String, Object> body) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(fillingService.createTask(body, user));
    }

    @PostMapping("/tasks/{id}/close")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<FillTask> closeTask(@PathVariable UUID id) {
        return ApiResponses.ok(fillingService.closeTask(id));
    }

    @GetMapping("/my-tasks")
    public ApiResponse<List<Map<String, Object>>> myTasks() {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        return ApiResponses.ok(fillingService.listMyTasks(user, dept));
    }

    @GetMapping("/submissions")
    public ApiResponse<List<FillSubmission>> listSubmissions(
        @RequestParam(required = false) UUID taskId,
        @RequestParam(required = false) UUID formId,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String dept,
        @RequestParam(required = false) String period,
        @RequestParam(required = false) String keyword
    ) {
        return ApiResponses.ok(fillingService.listSubmissions(taskId, formId, status, dept, period, keyword));
    }

    @PostMapping("/tasks/{taskId}/rows")
    @SuppressWarnings("unchecked")
    public ApiResponse<Map<String, Object>> saveDraft(
        @PathVariable UUID taskId,
        @RequestBody Map<String, Object> body
    ) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        List<Map<String, Object>> rows = body.get("rows") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
        return ApiResponses.ok(fillingService.saveOrSubmitRows(taskId, rows, false, user, dept));
    }

    @PostMapping("/tasks/{taskId}/submit")
    @SuppressWarnings("unchecked")
    public ApiResponse<Map<String, Object>> submitRows(
        @PathVariable UUID taskId,
        @RequestBody Map<String, Object> body
    ) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        List<Map<String, Object>> rows = body.get("rows") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
        return ApiResponses.ok(fillingService.saveOrSubmitRows(taskId, rows, true, user, dept));
    }

    @PostMapping("/submissions/{id}/review")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<FillSubmission> reviewSubmission(
        @PathVariable UUID id,
        @RequestBody Map<String, Object> body
    ) {
        boolean approved = Boolean.TRUE.equals(body.get("approved")) ||
            "APPROVE".equalsIgnoreCase(String.valueOf(body.get("decision")));
        String comment = body.get("comment") != null ? String.valueOf(body.get("comment")) : null;
        String reviewer = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(fillingService.reviewSubmission(id, approved, comment, reviewer));
    }

    @GetMapping("/summary")
    public ApiResponse<Map<String, Object>> summary(
        @RequestParam(required = false) UUID formId,
        @RequestParam(required = false) UUID taskId,
        @RequestParam(required = false) String dept,
        @RequestParam(required = false) String period,
        @RequestParam(required = false) String periodKey,
        @RequestParam(required = false) String keyword
    ) {
        String effectivePeriod = period != null && !period.isBlank() ? period : periodKey;
        return ApiResponses.ok(fillingService.summary(formId, taskId, dept, effectivePeriod, keyword));
    }

    @GetMapping("/records")
    public ApiResponse<List<Map<String, Object>>> records(
        @RequestParam(required = false) UUID formId,
        @RequestParam(required = false) String periodKey,
        @RequestParam(required = false) String period,
        @RequestParam(required = false) String submitter,
        @RequestParam(required = false) String dept,
        @RequestParam(required = false) String keyword,
        @RequestParam(defaultValue = "200") int limit
    ) {
        String effectivePeriod = periodKey != null && !periodKey.isBlank() ? periodKey : period;
        return ApiResponses.ok(fillingService.queryRecords(formId, effectivePeriod, submitter, dept, keyword, limit));
    }

    @GetMapping("/forms/{id}/template.xlsx")
    public ResponseEntity<byte[]> downloadTemplate(@PathVariable UUID id) {
        return templateResponse(id, fillingService.exportTemplateXlsx(id));
    }

    @GetMapping("/tasks/{id}/template.xlsx")
    public ResponseEntity<byte[]> downloadTaskTemplate(@PathVariable UUID id) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        return templateResponse(id, fillingService.exportTaskTemplateXlsx(id, user, dept));
    }

    private ResponseEntity<byte[]> templateResponse(UUID id, byte[] bytes) {
        return ResponseEntity.ok()
            .contentType(XLSX_MEDIA_TYPE)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("filling-template-" + id + ".xlsx").build().toString())
            .body(bytes);
    }

    @PostMapping(value = "/tasks/{taskId}/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<Map<String, Object>> importFile(
        @PathVariable UUID taskId,
        @RequestParam("file") MultipartFile file
    ) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        return ApiResponses.ok(fillingService.importFile(taskId, file, user, dept));
    }

    @GetMapping("/forms/{id}/export.xlsx")
    public ResponseEntity<byte[]> exportRecords(
        @PathVariable UUID id,
        @RequestParam(required = false) String periodKey,
        @RequestParam(required = false) String period,
        @RequestParam(required = false) String dept,
        @RequestParam(required = false) String keyword
    ) {
        String effectivePeriod = periodKey != null && !periodKey.isBlank() ? periodKey : period;
        byte[] bytes = fillingService.exportRecordsXlsx(id, effectivePeriod, dept, keyword);
        return ResponseEntity.ok()
            .contentType(XLSX_MEDIA_TYPE)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("filling-records-" + id + ".xlsx").build().toString())
            .body(bytes);
    }

    @GetMapping("/forms/{id}/export.csv")
    public ResponseEntity<byte[]> exportRecordsCsv(
        @PathVariable UUID id,
        @RequestParam(required = false) String periodKey,
        @RequestParam(required = false) String period,
        @RequestParam(required = false) String dept,
        @RequestParam(required = false) String keyword
    ) {
        String effectivePeriod = periodKey != null && !periodKey.isBlank() ? periodKey : period;
        byte[] bytes = fillingService.exportRecordsCsv(id, effectivePeriod, dept, keyword);
        return ResponseEntity.ok()
            .contentType(CSV_MEDIA_TYPE)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("filling-records-" + id + ".csv").build().toString())
            .body(bytes);
    }
}
