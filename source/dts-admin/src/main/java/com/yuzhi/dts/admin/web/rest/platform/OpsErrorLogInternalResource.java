package com.yuzhi.dts.admin.web.rest.platform;

import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator.Decision;
import com.yuzhi.dts.admin.service.audit.AuditEntryQueryService;
import com.yuzhi.dts.admin.service.audit.AuditEntryView;
import com.yuzhi.dts.admin.service.audit.AuditEntryViewMapper;
import com.yuzhi.dts.admin.service.audit.AuditSearchCriteria;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Service-token-authenticated sanitized fault-summary channel for platform ops diagnostics.
 * <p>
 * Preserves BMB17 triad separation on {@code /api/audit-entries/**} while allowing ops roles
 * (via {@code dts-platform} service token) to inspect failure summaries ({@code FAILED} or
 * {@code httpStatus >= 400}) without actor identity, triad role metadata, or business payloads.
 */
@RestController
@RequestMapping("/api/platform/internal/ops-error-logs")
public class OpsErrorLogInternalResource {

    private static final String PLATFORM_SERVICE = "dts-platform";
    private static final Set<String> ALLOWED_SORT_PROPERTIES = Set.of(
        "occurredAt",
        "id",
        "httpStatus",
        "durationMs",
        "sourceSystem",
        "result"
    );
    private static final List<String> WHITELISTED_FIELDS = List.of(
        "id",
        "occurredAt",
        "sourceSystem",
        "sourceSystemText",
        "module",
        "moduleKey",
        "action",
        "operationCode",
        "operationType",
        "operationTypeCode",
        "operationContent",
        "httpMethod",
        "requestUri",
        "clientIp",
        "targetIp",
        "affectedFeature",
        "result",
        "resultText",
        "httpStatus",
        "errorMessage",
        "durationMs",
        "resourceType",
        "resourceId",
        "summary"
    );

    private final AdminInboundServiceAuthenticator authenticator;
    private final AuditEntryQueryService auditQueryService;
    private final AuditEntryViewMapper viewMapper;

    public OpsErrorLogInternalResource(
        AdminInboundServiceAuthenticator authenticator,
        AuditEntryQueryService auditQueryService,
        AuditEntryViewMapper viewMapper
    ) {
        this.authenticator = authenticator;
        this.auditQueryService = auditQueryService;
        this.viewMapper = viewMapper;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(
        @RequestParam(value = "page", defaultValue = "0") int page,
        @RequestParam(value = "size", defaultValue = "20") int size,
        @RequestParam(value = "sort", defaultValue = "occurredAt,desc") String sort,
        @RequestParam(value = "module", required = false) String module,
        @RequestParam(value = "action", required = false) String actionCode,
        @RequestParam(value = "operationType", required = false) String operationType,
        @RequestParam(value = "operationGroup", required = false) String operationGroup,
        @RequestParam(value = "sourceSystem", required = false) String sourceSystem,
        @RequestParam(value = "result", required = false) String ignoredResult,
        @RequestParam(value = "resourceType", required = false) String targetTable,
        @RequestParam(value = "resource", required = false) String targetId,
        @RequestParam(value = "clientIp", required = false) String clientIp,
        @RequestParam(value = "targetIp", required = false) String targetIp,
        @RequestParam(value = "affectedFeature", required = false) String affectedFeature,
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "from", required = false) String from,
        @RequestParam(value = "to", required = false) String to,
        HttpServletRequest request
    ) {
        authenticatePlatformService(request);
        int boundedPage = Math.max(page, 0);
        int boundedSize = Math.max(1, Math.min(size, 200));
        Pageable pageable = PageRequest.of(boundedPage, boundedSize, parseSort(sort));
        AuditSearchCriteria criteria = buildFailureCriteria(
            module,
            operationType,
            actionCode,
            operationGroup,
            sourceSystem,
            targetTable,
            targetId,
            clientIp,
            targetIp,
            affectedFeature,
            keyword,
            from,
            to,
            false
        );
        Page<AuditEntryView> resultPage = auditQueryService.search(criteria, pageable);
        List<Map<String, Object>> content = new ArrayList<>(resultPage.getContent().size());
        for (AuditEntryView view : resultPage.getContent()) {
            content.add(toSanitizedFaultRow(view));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("content", content);
        payload.put("page", resultPage.getNumber());
        payload.put("size", resultPage.getSize());
        payload.put("totalElements", resultPage.getTotalElements());
        payload.put("totalPages", resultPage.getTotalPages());
        payload.put("faultSummaryOnly", true);
        return ResponseEntity.ok(ApiResponse.ok(payload));
    }

    @GetMapping(value = "/export", produces = "text/csv")
    public void export(
        @RequestParam(value = "module", required = false) String module,
        @RequestParam(value = "action", required = false) String actionCode,
        @RequestParam(value = "operationType", required = false) String operationType,
        @RequestParam(value = "operationGroup", required = false) String operationGroup,
        @RequestParam(value = "sourceSystem", required = false) String sourceSystem,
        @RequestParam(value = "result", required = false) String ignoredResult,
        @RequestParam(value = "resourceType", required = false) String targetTable,
        @RequestParam(value = "resource", required = false) String targetId,
        @RequestParam(value = "clientIp", required = false) String clientIp,
        @RequestParam(value = "targetIp", required = false) String targetIp,
        @RequestParam(value = "affectedFeature", required = false) String affectedFeature,
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "from", required = false) String from,
        @RequestParam(value = "to", required = false) String to,
        HttpServletRequest request,
        HttpServletResponse response
    ) throws IOException {
        authenticatePlatformService(request);
        AuditSearchCriteria criteria = buildFailureCriteria(
            module,
            operationType,
            actionCode,
            operationGroup,
            sourceSystem,
            targetTable,
            targetId,
            clientIp,
            targetIp,
            affectedFeature,
            keyword,
            from,
            to,
            true
        );
        Page<AuditEntryView> exportPage = auditQueryService.search(criteria, Pageable.unpaged());
        List<Map<String, Object>> records = new ArrayList<>(exportPage.getContent().size());
        for (AuditEntryView view : exportPage.getContent()) {
            records.add(toSanitizedFaultRow(view));
        }
        StringBuilder sb = new StringBuilder();
        sb.append(
            "id,occurred_at,source_system,module,action,result,result_text,summary,target_table,target_id,operation_type,operation_content,client_ip,target_ip,affected_feature,error_message,http_status,duration_ms\n"
        );
        for (Map<String, Object> record : records) {
            sb
                .append(record.get("id")).append(',')
                .append(escapeCsv(record.get("occurredAt"))).append(',')
                .append(escapeCsv(record.get("sourceSystem"))).append(',')
                .append(escapeCsv(record.get("module"))).append(',')
                .append(escapeCsv(record.get("action"))).append(',')
                .append(escapeCsv(record.get("result"))).append(',')
                .append(escapeCsv(record.get("resultText"))).append(',')
                .append(escapeCsv(record.get("summary"))).append(',')
                .append(escapeCsv(record.get("resourceType"))).append(',')
                .append(escapeCsv(record.get("resourceId"))).append(',')
                .append(escapeCsv(record.get("operationType"))).append(',')
                .append(escapeCsv(record.get("operationContent"))).append(',')
                .append(escapeCsv(record.get("clientIp"))).append(',')
                .append(escapeCsv(record.get("targetIp"))).append(',')
                .append(escapeCsv(record.get("affectedFeature"))).append(',')
                .append(escapeCsv(record.get("errorMessage"))).append(',')
                .append(escapeCsv(record.get("httpStatus"))).append(',')
                .append(escapeCsv(record.get("durationMs")))
                .append('\n');
        }
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=audit-logs.csv");
        response.setContentType("text/csv;charset=UTF-8");
        response.getOutputStream().write(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void authenticatePlatformService(HttpServletRequest request) {
        Decision rawDecision = authenticator.authenticate(request);
        if (!rawDecision.accepted()) {
            HttpStatus status = "service_unknown".equals(rawDecision.reason())
                ? HttpStatus.FORBIDDEN
                : HttpStatus.UNAUTHORIZED;
            throw new ResponseStatusException(status, "service authentication failed");
        }
        Decision scopedDecision = authenticator.authenticate(request, PLATFORM_SERVICE);
        if (!scopedDecision.accepted()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "service authentication failed");
        }
    }

    private AuditSearchCriteria buildFailureCriteria(
        String module,
        String operationType,
        String actionCode,
        String operationGroup,
        String sourceSystem,
        String targetTable,
        String targetId,
        String clientIp,
        String targetIp,
        String affectedFeature,
        String keyword,
        String from,
        String to,
        boolean export
    ) {
        return new AuditSearchCriteria(
            null,
            module,
            operationType,
            actionCode,
            operationGroup,
            sourceSystem,
            // Ignore client `result` (including result=SUCCESS) and enforce failure-only scope via onlyFailures=true
            null,
            targetTable,
            targetId,
            clientIp,
            keyword,
            parseInstant(from),
            parseInstant(to),
            Set.of(),
            Set.of(),
            export,
            null,
            null,
            null,
            targetIp,
            affectedFeature,
            true
        );
    }

    private Map<String, Object> toSanitizedFaultRow(AuditEntryView view) {
        Map<String, Object> full = viewMapper.toResponse(view, false);
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (String key : WHITELISTED_FIELDS) {
            if (full.containsKey(key)) {
                sanitized.put(key, full.get(key));
            }
        }
        if (full.get("clientIp") != null) {
            sanitized.put("sourceIp", full.get("clientIp"));
        }
        if (full.get("module") != null) {
            sanitized.put("moduleName", full.get("module"));
        }
        if (full.get("action") != null) {
            sanitized.put("operationName", full.get("action"));
        }
        return sanitized;
    }

    private Sort parseSort(String sort) {
        if (StringUtils.isBlank(sort)) {
            return Sort.by(Sort.Order.desc("occurredAt"));
        }
        try {
            String[] parts = sort.split(",");
            String property = parts[0].trim();
            if (!ALLOWED_SORT_PROPERTIES.contains(property)) {
                property = "occurredAt";
            }
            String direction = parts.length > 1 ? parts[1].trim() : "desc";
            Sort.Order order = "asc".equalsIgnoreCase(direction)
                ? Sort.Order.asc(property)
                : Sort.Order.desc(property);
            return Sort.by(order);
        } catch (Exception ex) {
            return Sort.by(Sort.Order.desc("occurredAt"));
        }
    }

    private Instant parseInstant(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private String escapeCsv(Object value) {
        if (value == null) {
            return "";
        }
        String str = value.toString();
        if (!str.isEmpty() && isFormulaTriggerChar(str.charAt(0))) {
            str = "'" + str;
        }
        if (str.contains(",") || str.contains("\"") || str.contains("\n") || str.contains("\r")) {
            return '"' + str.replace("\"", "\"\"") + '"';
        }
        return str;
    }

    private static boolean isFormulaTriggerChar(char first) {
        return first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r';
    }
}
