package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
@PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
public class ResReadResource {
    private static final String REVISION = "/ingestion/wind/revisions/{revisionId}";
    private final IngestionServiceClient ingestion;
    private final IngestionAccessDecisionService access;
    private final CatalogDatasetRepository datasets;
    private final AccessChecker checker;
    private final DatasetRowColumnPolicyEvaluator policies;
    private final AuditService audit;

    public ResReadResource(IngestionServiceClient ingestion, IngestionAccessDecisionService access,
        CatalogDatasetRepository datasets, AccessChecker checker, DatasetRowColumnPolicyEvaluator policies, AuditService audit) {
        this.ingestion = ingestion;
        this.access = access;
        this.datasets = datasets;
        this.checker = checker;
        this.policies = policies;
        this.audit = audit;
    }

    @GetMapping(REVISION + "/quality")
    public ResponseEntity<?> quality(@PathVariable UUID revisionId, @RequestParam long taskId) {
        requireRevision(taskId, revisionId, null, null);
        return respond(ingestion.resQuality(revisionId, taskId));
    }

    @PostMapping(REVISION + "/reviews")
    public ResponseEntity<?> review(@PathVariable UUID revisionId, @RequestParam long taskId,
                                     @RequestBody Map<String, Object> review) {
        return audited("INGESTION_FILE_RECHECK", revisionId, Map.of("operation","RES_REVIEW","taskId",taskId), () -> {
            requireRevision(taskId, revisionId, null, null);
            return ingestion.resReviews(revisionId, taskId, review);
        });
    }

    @GetMapping(value = REVISION + "/source", params = { "!sheetIndex", "!sheetName" })
    public ResponseEntity<?> source(@PathVariable UUID revisionId, @RequestParam long taskId,
                                    @RequestParam int sourceLine, @RequestParam(defaultValue = "Time") String variable) {
        return audited("INGESTION_FILE_RECHECK", revisionId,
            Map.of("operation","RES_SOURCE","taskId",taskId,"sourceLine",sourceLine,"variable",variable), () -> {
                requireRevision(taskId, revisionId, null, null);
                return ingestion.resSource(revisionId, taskId, sourceLine, variable);
            });
    }

    @GetMapping("/ingestion/wind/catalog")
    public ResponseEntity<?> catalog(@RequestParam UUID targetDataSourceId, @RequestParam String targetTable) {
        requireAsset(targetDataSourceId, targetTable, false);
        var response = ingestion.resCatalog(targetDataSourceId, targetTable);
        if (response.getStatus() != 200) return respond(response);
        if (response.getData() == null || !(response.getData().get("items") instanceof List<?> items)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "缺少有效算例清单");
        }
        List<Object> visible = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> row) || !(row.get("taskId") instanceof Number taskId)
                || !(row.get("revisionId") instanceof String revision)) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "算例缺少来源任务或修订编号");
            }
            try {
                requireRevision(taskId.longValue(), UUID.fromString(revision), targetDataSourceId, targetTable);
            } catch (ResponseStatusException denied) {
                if (denied.getStatusCode().value() == 403) continue;
                throw denied;
            }
            visible.add(item);
        }
        response.setData(Map.of("items", visible));
        return respond(response);
    }

    public record SeriesRequest(UUID targetDataSourceId, String targetTable, List<UUID> revisionIds, List<Long> taskIds,
        List<String> variables, String timeFrom, String timeTo, String mode, Map<String, Object> page, Integer maxDisplayPoints) {}

    @PostMapping("/wind/res/series/query")
    public ResponseEntity<?> query(@RequestBody SeriesRequest request) {
        return respond(series(request, false));
    }

    @PostMapping("/wind/res/series/export")
    public ResponseEntity<?> export(@RequestBody SeriesRequest request) {
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("operation", "RES_EXPORT");
        scope.put("targetTable", request.targetTable());
        scope.put("revisionIds", request.revisionIds());
        scope.put("variables", request.variables());
        scope.put("timeFrom", request.timeFrom());
        scope.put("timeTo", request.timeTo());
        return audited("EXPLORE_RESULTSET_EXPORT", request.targetDataSourceId(), scope, () -> series(request, true));
    }

    private ApiResponse<Map<String, Object>> series(SeriesRequest request, boolean export) {
        var ids = request.revisionIds();
        var tasks = request.taskIds();
        if (ids == null || ids.isEmpty() || ids.size() > 10 || tasks == null || tasks.size() != ids.size()
            || ids.stream().anyMatch(java.util.Objects::isNull) || tasks.stream().anyMatch(java.util.Objects::isNull)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请按算例选择 1～10 组任务及修订");
        }
        requireAsset(request.targetDataSourceId(), request.targetTable(), export);
        for (int i = 0; i < ids.size(); i++) {
            requireRevision(tasks.get(i), ids.get(i), request.targetDataSourceId(), request.targetTable());
        }
        return ingestion.resSeries(request, export);
    }

    private void requireRevision(long taskId, UUID revision, UUID target, String table) {
        var task = access.requireTaskAccess(taskId, true);
        if (!(task.get("sourceConfig") instanceof Map<?, ?> source) || !"res".equals(source.get("_fileType"))
            || !(source.get("_resCase") instanceof Map<?, ?> spec) || !revision.toString().equals(spec.get("revisionId"))
            || !(source.get("_fileLanding") instanceof Map<?, ?> landing)
            || !(landing.get("targetDataSourceId") instanceof String sourceId)
            || !(landing.get("targetTable") instanceof String physical)
            || (target != null && (!target.toString().equals(sourceId) || !physical.equals(table)))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "任务、修订和目标表不匹配");
        }
        if (target == null) requireAsset(UUID.fromString(sourceId), physical, false);
    }

    private void requireAsset(UUID source, String table, boolean export) {
        access.requireDataSourceAccess(source, true);
        if (table == null || !table.matches("[a-z_][a-z_0-9]{0,62}[.][a-z_][a-z0-9_]{0,62}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择项目对应的 RES 专用表");
        }
        String[] parts = table.split("[.]");
        var assets = datasets.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(source, parts[1]).stream()
            .filter(asset -> parts[0].equals(asset.getHiveDatabase()) && parts[1].equals(asset.getHiveTable())).toList();
        if (assets.size() != 1) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "请先同步并核对 RES 专用表的唯一有效资产");
        }
        var asset = assets.get(0);
        if (!checker.canRead(asset) || (export && !checker.canPerform(asset, AssetAction.EXPORT))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未获得目标资产读取或导出权限");
        }
        // The dedicated RES SQL path cannot safely rewrite arbitrary catalog security predicates.
        var policy = policies.evaluate(asset, null);
        if (!policy.rowPredicates().isEmpty() || !policy.maskedColumns().isEmpty() || !policy.maskingStrategies().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前资产存在 RES 查询无法执行的行列限制");
        }
    }

    private ResponseEntity<?> audited(String action, UUID resource, Map<String, Object> details,
                                       Supplier<ApiResponse<Map<String, Object>>> call) {
        String id = String.valueOf(resource);
        var evidence = new LinkedHashMap<>(details);
        evidence.put("auditOperationId", UUID.randomUUID().toString());
        audit.auditActionStrict(action, AuditStage.BEGIN, id, new LinkedHashMap<>(evidence));
        ApiResponse<Map<String, Object>> result;
        try {
            result = call.get();
        } catch (RuntimeException failure) {
            if (failure instanceof ResponseStatusException status) evidence.put("status", status.getStatusCode().value());
            audit.auditActionStrict(action, AuditStage.FAIL, id, evidence);
            throw failure;
        }
        evidence.put("status", result.getStatus());
        if (result.getData() != null && result.getData().get("rowCount") instanceof Number count) evidence.put("rowCount", count);
        audit.auditActionStrict(action, result.getStatus() == 200 ? AuditStage.SUCCESS : AuditStage.FAIL, id, evidence);
        return respond(result);
    }

    private ResponseEntity<?> respond(ApiResponse<Map<String, Object>> response) {
        int status = response.getStatus();
        return ResponseEntity.status(status >= 200 && status < 600 ? status : 502).cacheControl(CacheControl.noStore()).body(response);
    }
}
