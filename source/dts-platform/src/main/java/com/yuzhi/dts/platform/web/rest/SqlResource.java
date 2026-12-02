package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.query.QueryGateway;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import com.yuzhi.dts.platform.service.security.SecurityGuardException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/sql")
@Transactional
public class SqlResource {

    private final CatalogDatasetRepository datasetRepo;
    private final AccessChecker accessChecker;
    private final DatasetDataAccessApprovalService dataAccessApprovalService;
    private final QueryGateway queryGateway;
    private final AuditService audit;
    private final DatasetRowColumnPolicyEvaluator policyEvaluator;

    public SqlResource(
        CatalogDatasetRepository datasetRepo,
        AccessChecker accessChecker,
        DatasetDataAccessApprovalService dataAccessApprovalService,
        QueryGateway queryGateway,
        AuditService audit
    ) {
        this(datasetRepo, accessChecker, dataAccessApprovalService, queryGateway, audit, null);
    }

    @Autowired
    public SqlResource(
        CatalogDatasetRepository datasetRepo,
        AccessChecker accessChecker,
        DatasetDataAccessApprovalService dataAccessApprovalService,
        QueryGateway queryGateway,
        AuditService audit,
        @Nullable DatasetRowColumnPolicyEvaluator policyEvaluator
    ) {
        this.datasetRepo = datasetRepo;
        this.accessChecker = accessChecker;
        this.dataAccessApprovalService = dataAccessApprovalService;
        this.queryGateway = queryGateway;
        this.audit = audit;
        this.policyEvaluator = policyEvaluator;
    }

    @PostMapping("/query")
    public ApiResponse<Map<String, Object>> query(
        @RequestBody Map<String, Object> body,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        UUID datasetId = parseUuid(body.get("datasetId"));
        String sql = Objects.toString(body.get("sql"), null);
        if (datasetId == null || sql == null || sql.isBlank()) {
            return ApiResponses.error("datasetId and sql are required");
        }
        CatalogDataset ds = datasetRepo.findById(datasetId).orElse(null);
        if (ds == null || !accessChecker.canRead(ds)) {
            audit.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.FAIL, String.valueOf(datasetId), null);
            return ApiResponses.error("Access denied for dataset");
        }

        DatasetDataAccessApprovalService.Decision dataDecision = dataAccessApprovalService.checkDataAccess(
            ds,
            DatasetDataAccessApprovalService.DataAction.QUERY,
            activeDept
        );
        if (!dataDecision.allowed()) {
            audit.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.FAIL, String.valueOf(datasetId), null);
            return ApiResponses.error(dataDecision.code(), dataDecision.message());
        }

        String effectiveSql = sql;
        if (policyEvaluator != null) {
            try {
                effectiveSql = policyEvaluator.rewriteSql(effectiveSql, ds, activeDept);
            } catch (SecurityGuardException ex) {
                audit.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.FAIL, String.valueOf(datasetId), null);
                return ApiResponses.error(ex.getMessage());
            }
        }
        try {
            Map<String, Object> rawResult = queryGateway.execute(effectiveSql);
            Map<String, Object> result = rawResult != null ? new LinkedHashMap<>(rawResult) : new LinkedHashMap<>();
            if (policyEvaluator != null) {
                List<String> headers = extractHeaders(result.get("headers"));
                List<Map<String, Object>> rows = extractMutableRows(result.get("rows"));
                if (!rows.isEmpty()) {
                    policyEvaluator.applyMasking(ds, headers, rows);
                    result.put("rows", rows);
                }
            }
            audit.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.SUCCESS, String.valueOf(datasetId), null);
            return ApiResponses.ok(result);
        } catch (IllegalStateException ex) {
            audit.auditAction("EXPLORE_WORKBENCH_QUERY", AuditStage.FAIL, String.valueOf(datasetId), null);
            return ApiResponses.error(ex.getMessage());
        }
    }

    private List<String> extractHeaders(Object raw) {
        if (raw instanceof List<?> list) {
            List<String> headers = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    String text = String.valueOf(item).trim();
                    if (!text.isEmpty()) {
                        headers.add(text);
                    }
                }
            }
            return headers;
        }
        return List.of();
    }

    private List<Map<String, Object>> extractMutableRows(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return new ArrayList<>();
        }
        List<Map<String, Object>> rows = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (entry.getKey() != null) {
                        row.put(String.valueOf(entry.getKey()), entry.getValue());
                    }
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private UUID parseUuid(Object value) {
        try {
            return value == null ? null : UUID.fromString(String.valueOf(value));
        } catch (Exception e) {
            return null;
        }
    }

}
