package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogTableSchemaRepository;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.service.catalog.CatalogAssetPortalService;
import com.yuzhi.dts.platform.service.catalog.CatalogSourceReferenceReadPort;
import com.yuzhi.dts.platform.service.ingestion.IngestionAccessDecisionService;
import com.yuzhi.dts.platform.service.ingestion.IngestionServiceClient;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class ResAssetTargetResource {
    private final CatalogAssetPortalService assets;
    private final CatalogSourceReferenceReadPort sources;
    private final CatalogTableSchemaRepository tables;
    private final CatalogDatasetRepository datasets;
    private final CurrentUserDeptResolver departments;
    private final IngestionAccessDecisionService access;
    private final IngestionServiceClient ingestion;

    public ResAssetTargetResource(CatalogAssetPortalService assets, CatalogSourceReferenceReadPort sources,
                                  CatalogTableSchemaRepository tables, CatalogDatasetRepository datasets,
                                  CurrentUserDeptResolver departments, IngestionAccessDecisionService access,
                                  IngestionServiceClient ingestion) {
        this.assets = assets;
        this.sources = sources;
        this.tables = tables;
        this.datasets = datasets;
        this.departments = departments;
        this.access = access;
        this.ingestion = ingestion;
    }

    // A model CATALOG_TABLE locator is a table-schema UUID, not an assets-v2 UUID.
    @GetMapping("/api/ingestion/wind/asset-target")
    @PreAuthorize("hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).INFRA_MAINTAINERS)")
    public ApiResponse<Map<String,String>> target(@RequestParam(required = false) UUID assetId,
                                                  @RequestParam(required = false) UUID tableId,
                                                  @RequestHeader(value = "X-Active-Dept", required = false) String department) {
        if ((assetId == null) == (tableId == null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"请选择目录资产或模型来源表");
        }
        String dept = departments.resolveEffectiveActiveDept(department);
        String boundTable = null;
        if (tableId != null) {
            var resolved = sources.resolveTable(tableId, dept);
            if (resolved.status() != CatalogSourceReferenceReadPort.SourceStatus.AVAILABLE) return ApiResponses.ok(Map.of());
            var table = tables.findById(tableId).orElse(null);
            if (table == null || table.getDataset() == null) return ApiResponses.ok(Map.of());
            assetId = table.getDataset().getId();
            boundTable = table.getName();
        }
        var asset = assets.getAsset(assetId, dept).asset();
        if (tableId != null && (boundTable == null || !boundTable.equals(asset.table()))) return ApiResponses.ok(Map.of());
        if (asset.legacyDatasetId() == null || asset.schema() == null || asset.table() == null) return ApiResponses.ok(Map.of());
        var dataset = datasets.findById(asset.legacyDatasetId()).orElse(null);
        if (dataset == null || dataset.getSourceId() == null || Boolean.FALSE.equals(dataset.getEnabled())
            || !asset.schema().equals(dataset.getHiveDatabase()) || !asset.table().equals(dataset.getHiveTable())) {
            return ApiResponses.ok(Map.of());
        }
        UUID sourceId = dataset.getSourceId();
        access.requireDataSourceAccess(sourceId, true);
        var response = ingestion.resCases(Map.of("targetDataSourceId", sourceId.toString()));
        if (response.getStatus() != 200 || response.getData() == null
            || !(response.getData().get("projects") instanceof List<?> projects)) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法核对 RES 项目清单");
        }
        String tableName = asset.schema() + "." + asset.table();
        boolean matched = projects.stream().anyMatch(p -> p instanceof Map<?,?> project && tableName.equals(project.get("table")));
        return ApiResponses.ok(matched && access.canAccessResTable(sourceId, tableName, false)
            ? Map.of("sourceId", sourceId.toString(), "table", tableName) : Map.of());
    }
}
