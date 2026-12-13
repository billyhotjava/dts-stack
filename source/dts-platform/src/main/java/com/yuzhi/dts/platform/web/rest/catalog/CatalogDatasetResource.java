package com.yuzhi.dts.platform.web.rest.catalog;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.config.CatalogFeatureProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogColumnSchema;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogTableSchema;
import com.yuzhi.dts.platform.repository.catalog.CatalogClassificationMappingRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogColumnSchemaRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogMaskingRuleRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.repository.governance.GovIndicatorDefinitionRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.CatalogDbtLineageService;
import com.yuzhi.dts.platform.service.catalog.CatalogDomainVisibilityService;
import com.yuzhi.dts.platform.service.catalog.CatalogMetadataService;
import com.yuzhi.dts.platform.service.openmetadata.OpenMetadataService;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import com.yuzhi.dts.platform.web.rest.ResultStatus;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import static com.yuzhi.dts.platform.web.rest.catalog.CatalogResourceHelper.CATALOG_MAINTAINER_EXPRESSION;

@RestController
@RequestMapping("/api/catalog")
public class CatalogDatasetResource {

    private final CatalogDatasetRepository datasetRepo;
    private final CatalogDomainVisibilityService domainVisibilityService;
    private final CatalogMaskingRuleRepository maskingRepo;
    private final CatalogClassificationMappingRepository mappingRepo;
    private final CatalogTableSchemaRepository tableSchemaRepo;
    private final CatalogColumnSchemaRepository columnSchemaRepo;
    private final AuditService audit;
    private final CatalogFeatureProperties catalogFeatures;
    private final OrganizationVisibilityService organizationVisibilityService;
    private final OpenMetadataService openMetadataService;
    private final CatalogMetadataService catalogMetadataService;
    private final CatalogResourceHelper helper;
    private final GovIndicatorDefinitionRepository indicatorRepo;
    private final CatalogDbtLineageService dbtLineageService;
    private final AccessChecker accessChecker;
    @org.springframework.beans.factory.annotation.Autowired
    private com.yuzhi.dts.platform.service.catalog.CatalogClassificationEditService classificationEdits;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService metadataStagingApprovalService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.service.catalog.CatalogLifecycleControlService lifecycleControlService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.yuzhi.dts.platform.config.GovernanceProperties governanceProperties;

    public CatalogDatasetResource(
        CatalogDatasetRepository datasetRepo,
        CatalogDomainVisibilityService domainVisibilityService,
        CatalogMaskingRuleRepository maskingRepo,
        CatalogClassificationMappingRepository mappingRepo,
        CatalogTableSchemaRepository tableSchemaRepo,
        CatalogColumnSchemaRepository columnSchemaRepo,
        AuditService audit,
        CatalogFeatureProperties catalogFeatures,
        OrganizationVisibilityService organizationVisibilityService,
        OpenMetadataService openMetadataService,
        CatalogMetadataService catalogMetadataService,
        CatalogResourceHelper helper,
        GovIndicatorDefinitionRepository indicatorRepo,
        CatalogDbtLineageService dbtLineageService,
        AccessChecker accessChecker
    ) {
        this.datasetRepo = datasetRepo;
        this.domainVisibilityService = domainVisibilityService;
        this.maskingRepo = maskingRepo;
        this.mappingRepo = mappingRepo;
        this.tableSchemaRepo = tableSchemaRepo;
        this.columnSchemaRepo = columnSchemaRepo;
        this.audit = audit;
        this.catalogFeatures = catalogFeatures;
        this.organizationVisibilityService = organizationVisibilityService;
        this.openMetadataService = openMetadataService;
        this.catalogMetadataService = catalogMetadataService;
        this.helper = helper;
        this.indicatorRepo = indicatorRepo;
        this.dbtLineageService = dbtLineageService;
        this.accessChecker = accessChecker;
    }

    @GetMapping("/config")
    @Transactional(readOnly = true)
    public ApiResponse<Map<String, Object>> config() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("multiSourceEnabled", catalogFeatures.isMultiSourceEnabled());
        payload.put("defaultSourceType", helper.defaultSourceType());
        payload.put("hasPrimarySource", helper.hasPrimarySourceConfigured());
        payload.put("primarySourceType", helper.defaultSourceType());
        audit.auditAction(
            "CATALOG_CONFIG_READ",
            AuditStage.SUCCESS,
            "config",
            Map.of("summary", "获取数据目录配置")
        );
        return ApiResponses.ok(payload);
    }

    @GetMapping("/summary")
    @Transactional(readOnly = true)
    public ApiResponse<Map<String, Object>> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("domains", domainVisibilityService.countVisible());
        map.put("datasets", datasetRepo.count());
        map.put("maskingRules", maskingRepo.count());
        map.put("classificationMappings", mappingRepo.count());
        audit.auditAction(
            "CATALOG_SUMMARY_READ",
            AuditStage.SUCCESS,
            "summary",
            Map.of("summary", "获取数据目录概览")
        );
        return ApiResponses.ok(map);
    }

    @GetMapping("/datasets")
    @Transactional(readOnly = true)
    public ApiResponse<Map<String, Object>> listDatasets(
        @RequestParam(required = false) UUID domainId,
        @RequestParam(required = false, defaultValue = "false") boolean domainUnassigned,
        @RequestParam(required = false) String keyword,
        @RequestParam(required = false) String classification,
        @RequestParam(required = false) String ownerDept,
        @RequestParam(required = false) String warehouseLayer,
        @RequestParam(required = false, defaultValue = "true") boolean enabledOnly,
        @RequestParam(required = false) String type,
        @RequestParam(required = false) UUID sourceId,
        @RequestParam(required = false) String exposedBy,
        @RequestParam(required = false) String owner,
        @RequestParam(required = false) String tag,
        @RequestParam(required = false) String sortBy,
        @RequestParam(required = false, defaultValue = "desc") String sortDir,
        @RequestParam(defaultValue = "0") int page,
        @RequestParam(defaultValue = "10") int size,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept,
        @RequestParam(value = "auditPurpose", required = false) String auditPurpose
    ) {
        String effDept = activeDept != null ? activeDept : helper.claim("dept_code");
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 200));
        String safeSortBy = helper.normalizeDatasetSortBy(sortBy);
        boolean asc = "asc".equalsIgnoreCase(helper.trimToNull(sortDir));
        Sort sort = asc ? Sort.by(safeSortBy).ascending() : Sort.by(safeSortBy).descending();
        if (!"createdDate".equals(safeSortBy)) {
            sort = sort.and(Sort.by("createdDate").descending());
        }
        Pageable pageable = PageRequest.of(safePage, safeSize, sort);
        long queryStartedAt = System.currentTimeMillis();
        boolean effectiveEnabledOnly = enabledOnly;
        if (
            !effectiveEnabledOnly &&
            !SecurityUtils.isOpAdminAccount() &&
            !SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.CATALOG_MAINTAINERS)
        ) {
            effectiveEnabledOnly = true;
        }
        org.springframework.data.jpa.domain.Specification<CatalogDataset> spec = helper.buildDatasetListSpecification(
            domainId,
            domainUnassigned,
            sourceId,
            keyword,
            classification,
            ownerDept,
            warehouseLayer,
            effectiveEnabledOnly,
            type,
            exposedBy,
            owner,
            tag
        );
        if (effectiveEnabledOnly) {
            spec = spec.and((root, query, cb) ->
                cb.or(
                    cb.isNull(root.get("lifecycleStatus")),
                    cb.notEqual(
                        cb.upper(root.get("lifecycleStatus")),
                        com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL
                    )
                )
            );
        }
        Page<CatalogDataset> pageData = datasetRepo.findAll(spec, pageable);
        long queryCostMs = Math.max(0, System.currentTimeMillis() - queryStartedAt);
        List<Map<String, Object>> content = pageData.getContent().stream().map(helper::toDatasetDto).toList();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("content", content);
        data.put("total", pageData.getTotalElements());
        data.put("page", safePage);
        data.put("size", safeSize);
        data.put("returned", content.size());
        data.put("sortBy", safeSortBy);
        data.put("sortDir", asc ? "asc" : "desc");
        data.put("queryCostMs", queryCostMs);
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        String purpose = helper.trimToNull(auditPurpose);
        String summary;
        String actionCode;
        if ("explore.workbench".equalsIgnoreCase(purpose)) {
            summary = "进入SQL查询工作台";
            actionCode = "EXPLORE_SQL_OPEN";
            auditPayload.put("datasetCount", content.size());
        } else if ("explore.preview".equalsIgnoreCase(purpose)) {
            summary = "进入查询结果预览";
            actionCode = "EXPLORE_RESULTSET_VIEW";
            auditPayload.put("datasetCount", content.size());
        } else {
            summary = "查看数据资产列表";
            actionCode = "CATALOG_ASSET_LIST";
            auditPayload.put("page", page);
            auditPayload.put("size", size);
            auditPayload.put("returned", content.size());
        }
        auditPayload.put("summary", summary);
        if (purpose != null) {
            auditPayload.put("purpose", purpose);
        }
        if (domainId != null) {
            auditPayload.put("domainId", domainId.toString());
        }
        if (domainUnassigned) {
            auditPayload.put("domainUnassigned", true);
        }
        if (sourceId != null) {
            auditPayload.put("sourceId", sourceId.toString());
        }
        helper.putIfHasText(auditPayload, "keyword", keyword);
        helper.putIfHasText(auditPayload, "classification", classification);
        helper.putIfHasText(auditPayload, "ownerDept", ownerDept);
        helper.putIfHasText(auditPayload, "warehouseLayer", warehouseLayer);
        auditPayload.put("enabledOnly", enabledOnly);
        helper.putIfHasText(auditPayload, "type", type);
        helper.putIfHasText(auditPayload, "exposedBy", exposedBy);
        helper.putIfHasText(auditPayload, "owner", owner);
        helper.putIfHasText(auditPayload, "tag", tag);
        auditPayload.put("sortBy", safeSortBy);
        auditPayload.put("sortDir", asc ? "asc" : "desc");
        auditPayload.put("queryCostMs", queryCostMs);
        String resourceRef = "CATALOG_ASSET_LIST".equals(actionCode) ? "page=" + page : null;
        audit.auditAction(actionCode, AuditStage.SUCCESS, resourceRef, auditPayload);
        return ApiResponses.ok(data);
    }

    @GetMapping("/datasets/{id}/fields")
    @Transactional(readOnly = true)
    public ApiResponse<List<Map<String, Object>>> getDatasetFields(@PathVariable UUID id) {
        CatalogDataset dataset = datasetRepo.findById(id).orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在")
        );
        // P1: enabled 与待审批隔离校验，与 getDataset 等端点保持一致
        if (isHiddenPendingOrDisabled(dataset)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问");
        }
        List<CatalogTableSchema> tables = tableSchemaRepo.findByDataset(dataset);
        if (tables.isEmpty()) {
            return ApiResponses.ok(List.of());
        }
        // P0: 批量查询替代 N+1
        List<CatalogColumnSchema> columns = columnSchemaRepo.findByTableIn(tables);
        Map<UUID, CatalogTableSchema> tableById = tables.stream()
            .collect(java.util.stream.Collectors.toMap(CatalogTableSchema::getId, t -> t));
        List<Map<String, Object>> fields = columns.stream()
            .filter(col -> !com.yuzhi.dts.platform.service.catalog.CatalogColumnSyncService.STATUS_REMOVED.equalsIgnoreCase(col.getStatus()))
            .map(col -> {
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("name", col.getName());
                m.put("dataType", col.getDataType());
                m.put("comment", col.getComment());
                m.put("nullable", col.getNullable());
                CatalogTableSchema t = tableById.get(col.getTable().getId());
                m.put("tableName", t != null ? t.getName() : null);
                return m;
            })
            .toList();
        // P2: 审计日志
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "查看数据集字段列表");
        auditPayload.put("datasetId", id.toString());
        auditPayload.put("fieldCount", fields.size());
        audit.auditAction("CATALOG_ASSET_VIEW", AuditStage.SUCCESS, id.toString(), auditPayload);
        return ApiResponses.ok(fields);
    }

    @GetMapping("/datasets/{id}")
    @Transactional(readOnly = true)
    public ApiResponse<Map<String, Object>> getDataset(
        @PathVariable UUID id,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        CatalogDataset dataset = datasetRepo.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问"));
        String effDept = activeDept != null ? activeDept : helper.claim("dept_code");
        if (isHiddenPendingOrDisabled(dataset)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问");
        }
        Map<String, Object> ds = helper.toDatasetDto(dataset, true);
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        String datasetName = helper.safeText(ds.get("name"));
        auditPayload.put("summary", datasetName == null ? "查看数据资产详情" : "查看数据资产：" + datasetName);
        helper.putIfHasText(auditPayload, "targetName", datasetName);
        auditPayload.put("datasetId", id.toString());
        helper.putIfHasText(auditPayload, "activeDept", effDept);
        helper.putIfHasText(auditPayload, "classification", helper.safeText(ds.get("classification")));
        helper.putIfHasText(auditPayload, "ownerDept", helper.safeText(ds.get("ownerDept")));
        helper.putIfHasText(auditPayload, "owner", helper.safeText(ds.get("owner")));
        audit.auditAction("CATALOG_ASSET_VIEW", AuditStage.SUCCESS, id.toString(), auditPayload);
        return ApiResponses.ok(ds);
    }

    @GetMapping("/datasets/{id}/openmetadata")
    @Transactional(readOnly = true)
    public ApiResponse<OpenMetadataService.OpenMetadataResult> getDatasetOpenMetadata(
        @PathVariable UUID id,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        CatalogDataset dataset = datasetRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问"));
        String effDept = activeDept != null ? activeDept : helper.claim("dept_code");
        if (isHiddenPendingOrDisabled(dataset)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问");
        }
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "查看元数据信息");
        auditPayload.put("datasetId", id.toString());
        helper.putIfHasText(auditPayload, "activeDept", effDept);
        audit.auditAction("CATALOG_ASSET_VIEW", AuditStage.SUCCESS, id.toString(), auditPayload);
        return ApiResponses.ok(resolveDatasetMetadata(dataset, effDept));
    }

    @GetMapping("/metadata/tables")
    @Transactional(readOnly = true)
    public ApiResponse<OpenMetadataService.OpenMetadataTablePage> listTechMetadataTables(
        @RequestParam(value = "keyword", required = false) String keyword,
        @RequestParam(value = "size", required = false, defaultValue = "50") int size,
        @RequestParam(value = "sourceId", required = false) UUID sourceId,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        String effDept = resolveMetadataActiveDept(activeDept);
        OpenMetadataService.OpenMetadataTablePage localPage = catalogMetadataService.listLocalTables(keyword, size, effDept, sourceId);
        boolean sourceScoped = sourceId != null;
        boolean useLocal = publishedMetadataOnly() || sourceScoped
            || (localPage != null && localPage.items() != null && !localPage.items().isEmpty());
        OpenMetadataService.OpenMetadataTablePage page = useLocal ? localPage : openMetadataService.searchTables(keyword, size);
        boolean disabled = page == null || !page.enabled();
        if (!sourceScoped && !useLocal && (disabled || page.items() == null || page.items().isEmpty())) {
            OpenMetadataService.OpenMetadataTablePage fallback = catalogMetadataService.listLocalTables(keyword, size, effDept, null);
            if (fallback != null && fallback.items() != null && !fallback.items().isEmpty()) {
                page = fallback.withFallbackReason(openMetadataFallbackReason(page));
                useLocal = true;
                disabled = false;
            }
        }
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "浏览元数据资产");
        if (keyword != null && !keyword.isBlank()) {
            auditPayload.put("keyword", keyword);
        }
        auditPayload.put("size", size);
        if (sourceId != null) {
            auditPayload.put("sourceId", sourceId.toString());
        }
        auditPayload.put("source", page != null ? page.metadataSource() : (useLocal ? "catalog" : (disabled ? "disabled" : "openmetadata")));
        audit.auditAction("CATALOG_ASSET_VIEW", AuditStage.SUCCESS, "tech-metadata", auditPayload);
        return ApiResponses.ok(page);
    }

    @GetMapping("/metadata/tables/detail")
    @Transactional(readOnly = true)
    public ApiResponse<OpenMetadataService.OpenMetadataResult> getTechMetadataTableDetail(
        @RequestParam("fqn") String fqn,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        String effDept = resolveMetadataActiveDept(activeDept);
        OpenMetadataService.OpenMetadataResult result;
        boolean useLocal = publishedMetadataOnly() || catalogMetadataService.isLocalFqn(fqn);
        if (useLocal) {
            result = catalogMetadataService.fetchLocalTableDetail(fqn, effDept);
        } else {
            result = openMetadataService.fetchTableByFqn(fqn);
            boolean disabled = result == null || !result.enabled();
            if (disabled || (result != null && !result.found())) {
                OpenMetadataService.OpenMetadataResult local = catalogMetadataService.fetchLocalTableDetail(fqn, effDept);
                if (local != null && local.found()) {
                    result = local.withFallbackReason(openMetadataFallbackReason(result));
                    useLocal = true;
                }
            }
        }
        boolean disabled = result == null || !result.enabled();
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "查看元数据详情");
        auditPayload.put("fqn", fqn);
        auditPayload.put("source", result != null ? result.metadataSource() : (useLocal ? "catalog" : (disabled ? "disabled" : "openmetadata")));
        audit.auditAction("CATALOG_ASSET_VIEW", AuditStage.SUCCESS, "tech-metadata-detail", auditPayload);
        return ApiResponses.ok(result);
    }

    private String resolveMetadataActiveDept(String requestedActiveDept) {
        if (
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES) &&
            requestedActiveDept != null &&
            !requestedActiveDept.isBlank()
        ) {
            return requestedActiveDept.trim();
        }
        return SecurityUtils.getCurrentUserDept().orElseGet(() -> helper.claim("dept_code"));
    }

    @GetMapping("/datasets/{id}/lineage")
    @Transactional(readOnly = true)
    public ApiResponse<OpenMetadataService.OpenMetadataLineageResult> getDatasetLineage(
        @PathVariable UUID id,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        CatalogDataset dataset = datasetRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问"));
        String effDept = activeDept != null ? activeDept : helper.claim("dept_code");
        if (isHiddenPendingOrDisabled(dataset)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问");
        }
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "查看数据集血缘");
        auditPayload.put("datasetId", id.toString());
        helper.putIfHasText(auditPayload, "activeDept", effDept);
        audit.auditAction("CATALOG_ASSET_VIEW", AuditStage.SUCCESS, id.toString(), auditPayload);
        return ApiResponses.ok(openMetadataService.fetchLineageForDataset(dataset, 2, 2));
    }

    @GetMapping("/datasets/{id}/quality")
    @Transactional(readOnly = true)
    public ApiResponse<OpenMetadataService.OpenMetadataQualityResult> getDatasetQuality(
        @PathVariable UUID id,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        CatalogDataset dataset = datasetRepo
            .findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问"));
        String effDept = activeDept != null ? activeDept : helper.claim("dept_code");
        if (isHiddenPendingOrDisabled(dataset)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问");
        }
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "查看数据集质量");
        auditPayload.put("datasetId", id.toString());
        helper.putIfHasText(auditPayload, "activeDept", effDept);
        audit.auditAction("CATALOG_ASSET_VIEW", AuditStage.SUCCESS, id.toString(), auditPayload);
        return ApiResponses.ok(openMetadataService.fetchQualityForDataset(dataset));
    }

    @PostMapping("/quality/batch")
    @Transactional
    public ApiResponse<Map<String, OpenMetadataService.OpenMetadataQualitySummary>> batchDatasetQuality(
        @RequestBody CatalogResourceHelper.OpenMetadataBatchRequest body,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        List<UUID> ids = body != null && body.ids() != null ? body.ids() : List.of();
        if (ids.isEmpty()) {
            return ApiResponses.ok(Map.of());
        }
        if (ids.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "批量请求过大");
        }
        String effDept = activeDept != null ? activeDept : helper.claim("dept_code");
        Map<String, OpenMetadataService.OpenMetadataQualitySummary> payload = new LinkedHashMap<>();
        List<CatalogDataset> datasets = datasetRepo.findAllById(ids);
        for (CatalogDataset dataset : datasets) {
            if (dataset == null || dataset.getId() == null) {
                continue;
            }
            if (isHiddenPendingOrDisabled(dataset)) {
                continue;
            }
            OpenMetadataService.OpenMetadataQualityResult result = openMetadataService.fetchQualityForDataset(dataset);
            payload.put(dataset.getId().toString(), openMetadataService.summarizeQuality(result));
        }
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "批量查询质量结果");
        auditPayload.put("count", payload.size());
        helper.putIfHasText(auditPayload, "activeDept", effDept);
        audit.auditAction("CATALOG_ASSET_VIEW", AuditStage.SUCCESS, "batch-quality", auditPayload);
        return ApiResponses.ok(payload);
    }

    @PostMapping("/datasets/openmetadata/batch")
    @Transactional
    public ApiResponse<Map<String, OpenMetadataService.OpenMetadataSummary>> batchOpenMetadata(
        @RequestBody CatalogResourceHelper.OpenMetadataBatchRequest body,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        List<UUID> ids = body != null && body.ids() != null ? body.ids() : List.of();
        if (ids.isEmpty()) {
            return ApiResponses.ok(Map.of());
        }
        if (ids.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "批量请求过大");
        }
        String effDept = activeDept != null ? activeDept : helper.claim("dept_code");
        Map<String, OpenMetadataService.OpenMetadataSummary> payload = new LinkedHashMap<>();
        List<CatalogDataset> datasets = datasetRepo.findAllById(ids);
        for (CatalogDataset dataset : datasets) {
            if (dataset == null || dataset.getId() == null) {
                continue;
            }
            if (isHiddenPendingOrDisabled(dataset)) {
                continue;
            }
            OpenMetadataService.OpenMetadataResult result = resolveDatasetMetadata(dataset, effDept);
            payload.put(dataset.getId().toString(), openMetadataService.summarize(result));
        }
        Map<String, Object> auditPayload = new LinkedHashMap<>();
        auditPayload.put("summary", "批量查询元数据信息");
        auditPayload.put("count", payload.size());
        helper.putIfHasText(auditPayload, "activeDept", effDept);
        audit.auditAction("CATALOG_ASSET_VIEW", AuditStage.SUCCESS, "batch-openmetadata", auditPayload);
        return ApiResponses.ok(payload);
    }

    private boolean publishedMetadataOnly() {
        return metadataStagingApprovalService != null && metadataStagingApprovalService.isApprovalRequired();
    }

    private OpenMetadataService.OpenMetadataResult resolveDatasetMetadata(CatalogDataset dataset, String activeDept) {
        if (publishedMetadataOnly()) {
            return catalogMetadataService.fetchLocalTableDetail(localFqn(dataset), activeDept);
        }
        OpenMetadataService.OpenMetadataResult remote = openMetadataService.fetchTableForDataset(dataset);
        if (remote == null || !remote.enabled() || !remote.found()) {
            OpenMetadataService.OpenMetadataResult local = catalogMetadataService.fetchLocalTableDetail(localFqn(dataset), activeDept);
            if (local != null && local.found()) {
                return local.withFallbackReason(openMetadataFallbackReason(remote));
            }
        }
        return remote;
    }

    private String localFqn(CatalogDataset dataset) {
        return dataset != null && dataset.getId() != null ? "catalog:" + dataset.getId() : null;
    }

    private String openMetadataFallbackReason(OpenMetadataService.OpenMetadataResult result) {
        if (result == null) {
            return "OpenMetadata 未返回结果";
        }
        String message = result.message();
        return message != null && !message.isBlank() ? "OpenMetadata: " + message : "OpenMetadata 未命中";
    }

    private String openMetadataFallbackReason(OpenMetadataService.OpenMetadataTablePage page) {
        if (page == null) {
            return "OpenMetadata 未返回结果";
        }
        String message = page.message();
        return message != null && !message.isBlank() ? "OpenMetadata: " + message : "OpenMetadata 未命中";
    }

    public ApiResponse<CatalogDataset> createDataset(CatalogDataset dataset) {
        return createDataset(dataset, null, null, null);
    }

    @PostMapping("/datasets")
    @Transactional
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogDataset> createDataset(
        @Valid @RequestBody CatalogDataset dataset,
        @RequestHeader(value = "X-Lifecycle-Approval-Token", required = false) String approvalToken,
        @RequestHeader(value = "X-Lifecycle-Approval-Dataset-Id", required = false) UUID approvalDatasetId,
        @RequestHeader(value = "X-Lifecycle-Payload-Checksum", required = false) String payloadChecksum
    ) {
        UUID requestedAnchor = dataset.getId();
        dataset.setId(null);
        helper.applySourcePolicy(dataset);
        helper.normalizeClassification(dataset);
        helper.normalizeWarehouseLayer(dataset);
        boolean requestedEnabled = dataset.getEnabled() != null ? Boolean.TRUE.equals(dataset.getEnabled()) : true;
        dataset.setEnabled(requestedEnabled);
        helper.applyOwnerDepartmentPolicy(dataset, null, false);
        helper.ensurePrimarySourceIfRequired(dataset);
        helper.ensureDatasetEditPermission(dataset);
        requireAction(dataset, AssetAction.CREATE);

        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        boolean tokenConsumed = false;
        if (hasText(approvalToken)) {
            String checksum = computeCreatePayloadChecksum(dataset);
            verifyProvidedChecksum(payloadChecksum, checksum);
            consumeCreateApprovalToken(
                approvalToken,
                approvalDatasetId != null ? approvalDatasetId : requestedAnchor,
                checksum,
                actor
            );
            tokenConsumed = true;
        }

        boolean stagePendingApproval = !tokenConsumed && isCreateApprovalRequired();
        if (stagePendingApproval) {
            if (metadataStagingApprovalService == null) {
                throw new ResponseStatusException(
                    HttpStatus.PRECONDITION_REQUIRED,
                    "严格治理模式下创建数据集需要有效 CREATE 审批令牌或审批暂存服务"
                );
            }
            dataset.setEnabled(Boolean.FALSE);
            dataset.setLifecycleStatus(
                com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL
            );
        } else if (tokenConsumed) {
            dataset.setLifecycleStatus(
                com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService.LIFECYCLE_PUBLISHED
            );
        }

        Map<String, Object> before = Map.of();
        Map<String, Object> rawAttempted = helper.datasetSnapshot(dataset);
        Map<String, Object> attempted = rawAttempted != null ? rawAttempted : Map.of();
        try {
            CatalogDataset saved = datasetRepo.save(dataset);
            String savedIdText = saved.getId() != null ? saved.getId().toString() : "";
            Map<String, Object> rawAfter = helper.datasetSnapshot(saved);
            Map<String, Object> after = rawAfter != null ? new LinkedHashMap<>(rawAfter) : new LinkedHashMap<>();
            if (stagePendingApproval) {
                Map<String, Object> diffSummary = new LinkedHashMap<>();
                diffSummary.put("action", "CREATE");
                diffSummary.put("datasetId", savedIdText);
                diffSummary.put("name", helper.displayName(saved));
                diffSummary.put("beforeEnabled", Boolean.FALSE);
                diffSummary.put("afterEnabled", requestedEnabled);
                Map<String, Object> stagePayload = new LinkedHashMap<>();
                stagePayload.put("enabled", requestedEnabled);
                stagePayload.put(
                    "lifecycleStatus",
                    com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService.LIFECYCLE_PUBLISHED
                );
                var batch = metadataStagingApprovalService.stage(
                    "CATALOG",
                    savedIdText,
                    saved.getId(),
                    helper.displayName(saved),
                    "CREATE",
                    diffSummary,
                    stagePayload,
                    actor
                );
                after.put("pendingApproval", "PENDING".equals(batch.getStatus()));
                if (batch != null && batch.getId() != null) {
                    after.put("approvalId", batch.getId().toString());
                }
                if (batch != null && batch.getBatchNo() != null) {
                    after.put("batchNo", batch.getBatchNo());
                }
            } else if (tokenConsumed) {
                after.put("createApprovalTokenConsumed", Boolean.TRUE);
            }
            audit.auditAction(
                "CATALOG_ASSET_CREATE",
                AuditStage.SUCCESS,
                savedIdText,
                helper.datasetChangePayload("新增数据资产：" + helper.displayName(saved), before, after)
            );
            return ApiResponses.ok(saved);
        } catch (RuntimeException ex) {
            Map<String, Object> failureAfter = new LinkedHashMap<>(attempted);
            failureAfter.put("error", helper.sanitize(ex.getMessage()));
            audit.auditAction(
                "CATALOG_ASSET_CREATE",
                AuditStage.FAIL,
                attempted.containsKey("id") ? String.valueOf(attempted.get("id")) : "",
                helper.datasetChangePayload("新增数据资产失败：" + attempted.getOrDefault("name", ""), before, failureAfter)
            );
            throw ex;
        }
    }

    public ApiResponse<Map<String, Object>> importDatasets(List<CatalogDataset> items) {
        return importDatasets(items, null, null, null);
    }

    @PostMapping("/datasets/import")
    @Transactional
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<Map<String, Object>> importDatasets(
        @RequestBody List<CatalogDataset> items,
        @RequestHeader(value = "X-Lifecycle-Approval-Token", required = false) String approvalToken,
        @RequestHeader(value = "X-Lifecycle-Approval-Dataset-Id", required = false) UUID approvalDatasetId,
        @RequestHeader(value = "X-Lifecycle-Payload-Checksum", required = false) String payloadChecksum
    ) {
        if (items == null || items.isEmpty()) {
            return ApiResponses.ok(Map.of("imported", 0));
        }
        UUID requestedAnchor = items.size() == 1 && items.getFirst() != null ? items.getFirst().getId() : null;
        List<CatalogDataset> prepared = new ArrayList<>(items.size());
        for (CatalogDataset item : items) {
            if (item == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "导入记录不能为空");
            }
            item.setId(null);
            helper.applySourcePolicy(item);
            helper.normalizeClassification(item);
            helper.normalizeWarehouseLayer(item);
            item.setEnabled(item.getEnabled() != null ? Boolean.TRUE.equals(item.getEnabled()) : Boolean.TRUE);
            helper.applyOwnerDepartmentPolicy(item, null, false);
            helper.ensurePrimarySourceIfRequired(item);
            helper.ensureDatasetEditPermission(item);
            requireAction(item, AssetAction.IMPORT);
            prepared.add(item);
        }

        String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
        boolean tokenConsumed = false;
        if (hasText(approvalToken)) {
            UUID anchorDatasetId = approvalDatasetId != null ? approvalDatasetId : requestedAnchor;
            String checksum = computeImportPayloadChecksum(prepared);
            verifyProvidedChecksum(payloadChecksum, checksum);
            consumeCreateApprovalToken(approvalToken, anchorDatasetId, checksum, actor);
            tokenConsumed = true;
        }

        boolean stagePendingApproval = !tokenConsumed && isCreateApprovalRequired();
        if (stagePendingApproval) {
            if (metadataStagingApprovalService == null) {
                throw new ResponseStatusException(
                    HttpStatus.PRECONDITION_REQUIRED,
                    "严格治理模式下批量导入数据集需要有效 CREATE 审批令牌或审批暂存服务"
                );
            }
            for (CatalogDataset item : prepared) {
                item.setEnabled(Boolean.FALSE);
                item.setLifecycleStatus(
                    com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL
                );
            }
        } else if (tokenConsumed) {
            for (CatalogDataset item : prepared) {
                item.setLifecycleStatus(
                    com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService.LIFECYCLE_PUBLISHED
                );
            }
        }

        List<CatalogDataset> saved = datasetRepo.saveAll(prepared);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("imported", saved.size());
        if (stagePendingApproval) {
            List<String> datasetIds = saved.stream()
                .map(CatalogDataset::getId)
                .filter(Objects::nonNull)
                .map(UUID::toString)
                .toList();
            UUID singleDatasetId = saved.size() == 1 ? saved.get(0).getId() : null;
            var batch = metadataStagingApprovalService.stage(
                "CATALOG",
                "import",
                singleDatasetId,
                "批量导入数据集(" + saved.size() + ")",
                "SYNC",
                Map.of("action", "IMPORT", "count", saved.size(), "datasetIds", datasetIds),
                Map.of("datasetIds", datasetIds),
                actor
            );
            response.put("pendingApproval", "PENDING".equals(batch.getStatus()));
            if (batch != null && batch.getId() != null) {
                response.put("approvalId", batch.getId().toString());
            }
            if (batch != null && batch.getBatchNo() != null) {
                response.put("batchNo", batch.getBatchNo());
            }
            if (batch != null && batch.getStatus() != null) {
                response.put("status", batch.getStatus());
            }
        } else if (tokenConsumed) {
            response.put("createApprovalTokenConsumed", Boolean.TRUE);
        }
        audit.auditAction("CATALOG_ASSET_EDIT", AuditStage.SUCCESS, "count=" + saved.size(), null);
        return ApiResponses.ok(response);
    }

    @PutMapping("/datasets/{id}")
    @Transactional
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<CatalogDataset> updateDataset(
        @PathVariable UUID id,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @Valid @RequestBody CatalogDataset patch
    ) {
        CatalogDataset existing = datasetRepo.findById(id).orElseThrow();
        helper.ensureDatasetEditPermission(existing);
        requireAction(existing, AssetAction.UPDATE);
        classificationEdits.lockCurrent(existing);
        helper.ensureDatasetEditPermission(existing);
        requireDatasetEtag(existing, ifMatch);
        boolean governedLifecycle = isCreateApprovalRequired();
        String requestedLifecycle = helper.trimToNull(patch.getLifecycleStatus());
        if (governedLifecycle && (
            (patch.isEnabledProvided() && patch.getEnabled() != null && !Objects.equals(patch.getEnabled(), existing.getEnabled())) ||
            (requestedLifecycle != null && !requestedLifecycle.equalsIgnoreCase(existing.getLifecycleStatus()))
        )) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "请通过数据资产生命周期审批变更状态");
        }
        Map<String, Object> before = helper.datasetSnapshot(existing);
        classificationEdits.apply(existing, patch.getClassification(), patch.isClassificationProvided());
        try {
            String previousOwnerDept = existing.getOwnerDept();
            existing.setName(patch.getName());
            existing.setType(patch.getType());
            helper.applySourcePolicy(existing);

            existing.setOwnerDept(patch.getOwnerDept());
            helper.applyOwnerDepartmentPolicy(existing, previousOwnerDept, true);
            existing.setOwner(patch.getOwner());
            existing.setDomain(patch.getDomain());
            existing.setHiveDatabase(patch.getHiveDatabase());
            existing.setHiveTable(patch.getHiveTable());
            existing.setTrinoCatalog(patch.getTrinoCatalog());
            existing.setTags(patch.getTags());
            existing.setDescription(helper.trimToNull(patch.getDescription()));
            existing.setWarehouseLayer(helper.trimToNull(patch.getWarehouseLayer()));
            helper.normalizeWarehouseLayer(existing);
            if (!governedLifecycle) {
                if (patch.getEnabled() != null) {
                    existing.setEnabled(Boolean.TRUE.equals(patch.getEnabled()));
                }
                existing.setLifecycleStatus(requestedLifecycle);
            }
            existing.setExposedBy(patch.getExposedBy());
            existing.setRetentionDays(patch.getRetentionDays());
            existing.setExpiresAt(patch.getExpiresAt());
            CatalogDataset saved = datasetRepo.save(existing);
            Map<String, Object> after = helper.datasetSnapshot(saved);
            audit.auditAction(
                "CATALOG_ASSET_EDIT",
                AuditStage.SUCCESS,
                id.toString(),
                helper.datasetChangePayload("修改数据资产：" + helper.displayName(saved), before, after)
            );
            return ApiResponses.ok(saved);
        } catch (RuntimeException ex) {
            audit.auditAction(
                "CATALOG_ASSET_EDIT",
                AuditStage.FAIL,
                id.toString(),
                helper.datasetChangePayload("修改数据资产失败：" + helper.displayName(existing), before, Map.of("error", helper.sanitize(ex.getMessage())))
            );
            throw ex;
        }
    }

    @PatchMapping("/datasets/{id}/governance-summary")
    @Transactional
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ResponseEntity<ApiResponse<CatalogDataset>> updateGovernanceSummary(
        @PathVariable UUID id,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody Map<String, Object> patch
    ) {
        CatalogDataset existing = datasetRepo.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问"));
        helper.ensureDatasetEditPermission(existing);
        requireAction(existing, AssetAction.UPDATE);
        requireDatasetEtag(existing, ifMatch);
        validateGovernanceSummaryPatch(patch);
        Map<String, Object> before = helper.datasetSnapshot(existing);
        if (patch.containsKey("owner")) existing.setOwner(trim((String) patch.get("owner")));
        if (patch.containsKey("description")) existing.setDescription(helper.trimToNull((String) patch.get("description")));
        CatalogDataset saved = datasetRepo.saveAndFlush(existing);
        audit.auditAction("CATALOG_ASSET_EDIT", AuditStage.SUCCESS, id.toString(), helper.datasetChangePayload("修改数据资产基本治理信息", before, helper.datasetSnapshot(saved)));
        return ResponseEntity.ok().eTag(datasetEtag(saved)).body(ApiResponses.ok(saved));
    }

    @PostMapping("/datasets/{id}/publish")
    @Transactional
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<Map<String, Object>> publishDataset(@PathVariable UUID id) {
        CatalogDataset dataset = datasetRepo.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在"));
        helper.ensureDatasetEditPermission(dataset);
        requireAction(dataset, AssetAction.UPDATE);
        if (metadataStagingApprovalService != null && metadataStagingApprovalService.isApprovalRequired()) {
            String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
            var batch = metadataStagingApprovalService.stage(
                "CATALOG",
                id.toString(),
                id,
                helper.displayName(dataset),
                "PUBLISH",
                Map.of("action", "PUBLISH", "beforeEnabled", Boolean.TRUE.equals(dataset.getEnabled()), "afterEnabled", Boolean.TRUE),
                Map.of("enabled", Boolean.TRUE),
                actor
            );
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", id.toString());
            result.put("enabled", Boolean.TRUE.equals(dataset.getEnabled()));
            result.put("pendingApproval", "PENDING".equals(batch.getStatus()));
            result.put("approvalId", batch.getId().toString());
            result.put("batchNo", batch.getBatchNo());
            result.put("status", batch.getStatus());
            return ApiResponses.ok(result);
        }
        Map<String, Object> before = helper.datasetSnapshot(dataset);
        dataset.setEnabled(Boolean.TRUE);
        CatalogDataset saved = datasetRepo.save(dataset);
        Map<String, Object> after = helper.datasetSnapshot(saved);
        audit.auditAction(
            "CATALOG_ASSET_PUBLISH",
            AuditStage.SUCCESS,
            id.toString(),
            helper.datasetChangePayload("发布数据资产：" + helper.displayName(saved), before, after)
        );
        return ApiResponses.ok(Map.of("id", id.toString(), "enabled", Boolean.TRUE));
    }

    @PostMapping("/datasets/{id}/offline")
    @Transactional
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<Map<String, Object>> offlineDataset(@PathVariable UUID id) {
        CatalogDataset dataset = datasetRepo.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在"));
        helper.ensureDatasetEditPermission(dataset);
        requireAction(dataset, AssetAction.UPDATE);
        if (metadataStagingApprovalService != null && metadataStagingApprovalService.isApprovalRequired()) {
            String actor = SecurityUtils.getCurrentUserLogin().orElse("system");
            var batch = metadataStagingApprovalService.stage(
                "CATALOG",
                id.toString(),
                id,
                helper.displayName(dataset),
                "OFFLINE",
                Map.of("action", "OFFLINE", "beforeEnabled", Boolean.TRUE.equals(dataset.getEnabled()), "afterEnabled", Boolean.FALSE),
                Map.of("enabled", Boolean.FALSE),
                actor
            );
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", id.toString());
            result.put("enabled", Boolean.TRUE.equals(dataset.getEnabled()));
            result.put("pendingApproval", "PENDING".equals(batch.getStatus()));
            result.put("approvalId", batch.getId().toString());
            result.put("batchNo", batch.getBatchNo());
            result.put("status", batch.getStatus());
            return ApiResponses.ok(result);
        }
        Map<String, Object> before = helper.datasetSnapshot(dataset);
        dataset.setEnabled(Boolean.FALSE);
        CatalogDataset saved = datasetRepo.save(dataset);
        Map<String, Object> after = helper.datasetSnapshot(saved);
        audit.auditAction(
            "CATALOG_ASSET_OFFLINE",
            AuditStage.SUCCESS,
            id.toString(),
            helper.datasetChangePayload("下线数据资产：" + helper.displayName(saved), before, after)
        );
        return ApiResponses.ok(Map.of("id", id.toString(), "enabled", Boolean.FALSE));
    }

    @DeleteMapping("/datasets/{id}")
    @Transactional
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<Boolean> deleteDataset(@PathVariable UUID id) {
        CatalogDataset existing = datasetRepo.findById(id).orElseThrow();
        helper.ensureDatasetEditPermission(existing);
        requireAction(existing, AssetAction.DELETE);
        Map<String, Object> before = helper.datasetSnapshot(existing);
        try {
            datasetRepo.delete(existing);
            audit.auditAction(
                "CATALOG_ASSET_DELETE",
                AuditStage.SUCCESS,
                id.toString(),
                helper.datasetChangePayload("删除数据资产：" + helper.displayName(existing), before, Map.of("deleted", true))
            );
            return ApiResponses.ok(Boolean.TRUE);
        } catch (RuntimeException ex) {
            audit.auditAction(
                "CATALOG_ASSET_DELETE",
                AuditStage.FAIL,
                id.toString(),
                helper.datasetChangePayload("删除数据资产失败：" + helper.displayName(existing), before, Map.of("error", helper.sanitize(ex.getMessage())))
            );
            throw ex;
        }
    }

    @GetMapping("/datasets/{id}/indicator-deps")
    @Transactional(readOnly = true)
    public ApiResponse<List<Map<String, Object>>> getIndicatorDeps(@PathVariable UUID id) {
        CatalogDataset dataset = datasetRepo.findById(id).orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在")
        );
        if (isHiddenPendingOrDisabled(dataset)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "数据集不存在或无权访问");
        }
        List<Map<String, Object>> result = indicatorRepo.findByDatasetId(id.toString()).stream()
            .map(ind -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", ind.getId());
                m.put("name", ind.getName());
                m.put("code", ind.getCode());
                m.put("isDerived", ind.getIsDerived());
                m.put("status", ind.getStatus());
                return m;
            })
            .toList();
        audit.auditAction(
            "CATALOG_ASSET_VIEW",
            AuditStage.SUCCESS,
            id.toString(),
            Map.of("summary", "查看数据集关联指标", "datasetId", id.toString(), "count", result.size())
        );
        return ApiResponses.ok(result);
    }

    @PostMapping("/lineage/import-dbt-manifest")
    @Transactional
    @PreAuthorize(CATALOG_MAINTAINER_EXPRESSION)
    public ApiResponse<Map<String, Object>> importDbtManifest(
        @RequestParam("file") org.springframework.web.multipart.MultipartFile file
    ) throws java.io.IOException {
        if (file.getSize() > 50 * 1024 * 1024L) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "manifest.json 文件不能超过 50MB");
        }
        Map<String, Object> result = dbtLineageService.importManifest(file);
        audit.auditAction("CATALOG_LINEAGE_DBT_IMPORT_CREATE", AuditStage.SUCCESS, "file=" + file.getOriginalFilename(), null);
        return ApiResponses.ok(result);
    }

    private boolean isCreateApprovalRequired() {
        if (metadataStagingApprovalService != null) {
            return metadataStagingApprovalService.isApprovalRequired();
        }
        if (governanceProperties != null) {
            return !governanceProperties.isRelaxed();
        }
        return false;
    }

    private void consumeCreateApprovalToken(String token, UUID datasetId, String payloadChecksum, String actor) {
        if (lifecycleControlService == null) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "生命周期审批控制服务不可用");
        }
        if (datasetId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "使用 CREATE 审批令牌时必须提供关联数据集 ID");
        }
        try {
            lifecycleControlService.consume(
                new com.yuzhi.dts.platform.service.catalog.CatalogLifecycleControlService.ConsumeTokenCommand(
                    token.trim(),
                    datasetId,
                    "CREATE",
                    payloadChecksum
                ),
                actor
            );
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, ex.getMessage(), ex);
        }
    }

    private static void verifyProvidedChecksum(String supplied, String computed) {
        if (hasText(supplied) && !computed.equalsIgnoreCase(supplied.trim())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "请求内容与 CREATE 审批摘要不一致");
        }
    }

    static String computeCreatePayloadChecksum(CatalogDataset dataset) {
        return sha256Hex(canonicalParts(
            "CREATE", dataset.getId(), dataset.getName(), dataset.getType(), dataset.getSourceId(),
            dataset.getDomain() == null ? null : dataset.getDomain().getId(), dataset.getOwnerDept(),
            dataset.getOwner(), dataset.getClassification(), dataset.getHiveDatabase(), dataset.getHiveTable(),
            dataset.getTrinoCatalog(), dataset.getTags(), dataset.getDescription(), dataset.getWarehouseLayer(),
            dataset.getEnabled(), dataset.getExposedBy(), dataset.getHarvestStatus(), dataset.getRetentionDays(),
            dataset.getExpiresAt(), dataset.getSnapshotTime()
        ));
    }

    static String computeImportPayloadChecksum(List<CatalogDataset> items) {
        StringBuilder sb = new StringBuilder("IMPORT");
        if (items != null) {
            for (CatalogDataset item : items) {
                sb.append('\n').append(computeCreatePayloadChecksum(item));
            }
        }
        return sha256Hex(sb.toString());
    }

    private static String canonicalParts(Object... parts) {
        StringBuilder canonical = new StringBuilder();
        for (Object part : parts) {
            if (part == null) {
                canonical.append("-1:");
            } else {
                String value = part.toString();
                canonical.append(value.length()).append(':').append(value);
            }
        }
        return canonical.toString();
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("Unable to compute dataset create payload checksum", ex);
        }
    }

    private boolean isHiddenPendingOrDisabled(CatalogDataset dataset) {
        if (dataset == null) {
            return true;
        }
        if (SecurityUtils.isOpAdminAccount()) {
            return false;
        }
        if (dataset.getEnabled() != null && !dataset.getEnabled().booleanValue()) {
            return true;
        }
        return com.yuzhi.dts.platform.service.catalog.MetadataStagingApprovalService.LIFECYCLE_PENDING_APPROVAL.equalsIgnoreCase(
            dataset.getLifecycleStatus()
        );
    }

    private void requireAction(CatalogDataset dataset, AssetAction action) {
        if (!accessChecker.canPerform(dataset, action)) {
            throw new org.springframework.security.access.AccessDeniedException(
                "asset_action_not_allowed:" + action.code()
            );
        }
    }

    static String datasetEtag(CatalogDataset dataset) { return "\"catalog-dataset:" + dataset.getId() + ":" + dataset.getVersion() + "\""; }
    static void requireDatasetEtag(CatalogDataset dataset, String value) {
        if (value == null || value.isBlank()) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "Catalog dataset If-Match is required");
        if (!datasetEtag(dataset).equals(value.trim())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Catalog dataset has changed; reload before saving");
    }
    private static String trim(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private static void validateGovernanceSummaryPatch(Map<String, Object> patch) {
        if (patch == null || patch.isEmpty() || patch.keySet().stream().anyMatch(key -> !Set.of("owner", "description").contains(key))) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅允许修改负责人或资产说明");
        for (String key : List.of("owner", "description")) if (patch.containsKey(key) && patch.get(key) != null && !(patch.get(key) instanceof String)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "负责人和资产说明必须是字符串或 null");
    }

    @ExceptionHandler(org.springframework.orm.ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiResponse<Object>> optimisticConflict(org.springframework.orm.ObjectOptimisticLockingFailureException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiResponse<>(ResultStatus.ERROR.getCode(), "资产已被其他操作修改，请重新加载后保存", "CATALOG_DATASET_VERSION_CONFLICT", null));
    }
}
