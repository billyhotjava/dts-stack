package com.yuzhi.dts.platform.service.ingestion;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.catalog.CatalogClassificationEditService;
import com.yuzhi.dts.platform.service.etl.IngestionLandingProvenanceResolver.IngestionLandingProvenance;
import com.yuzhi.dts.platform.service.infra.JdbcCatalogSyncService;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.catalog.CatalogResourceHelper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ResModelBindingService {
    private final IngestionAccessDecisionService access;
    private final IngestionServiceClient ingestion;
    private final CatalogDatasetRepository datasets;
    private final CatalogResourceHelper catalog;
    private final AccessChecker checker;
    private final CatalogClassificationEditService edits;
    private final JdbcCatalogSyncService sync;
    private final ResTargetAccessService targets;

    public ResModelBindingService(IngestionAccessDecisionService access, IngestionServiceClient ingestion,
        CatalogDatasetRepository datasets, CatalogResourceHelper catalog, AccessChecker checker,
        CatalogClassificationEditService edits, JdbcCatalogSyncService sync, ResTargetAccessService targets) {
        this.access = access;
        this.ingestion = ingestion;
        this.datasets = datasets;
        this.catalog = catalog;
        this.checker = checker;
        this.edits = edits;
        this.sync = sync;
        this.targets = targets;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void prepare(UUID sourceId, String table, boolean create) {
        var source = access.requireDataSourceAccess(sourceId, true);
        if (!"POSTGRESQL".equalsIgnoreCase(source.getType()) || table == null
            || !table.matches("[a-z_][a-z0-9_]{0,62}[.][a-z_][a-z0-9_]{0,62}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择 PostgreSQL 数仓和有效的 RES 专用表");
        }
        var parts = table.split("[.]");
        var asset = datasets.findUniqueByPhysicalLocator(sourceId, parts[0], parts[1]).orElse(null);
        if (asset == null) {
            var candidate = new CatalogDataset();
            candidate.setOwnerDept(source.getOwnerDept());
            catalog.ensureDatasetEditPermission(candidate);
        } else {
            if (!sourceId.equals(asset.getSourceId()) || !Boolean.TRUE.equals(asset.getEnabled())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "请核对专用表资产的来源和启用状态");
            }
            catalog.ensureDatasetEditPermission(asset);
            if (!checker.canPerform(asset, AssetAction.UPDATE) || !checker.canPerform(asset, AssetAction.IMPORT)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "关联专用表需要表资产编辑和导入权限");
            }
            if (StringUtils.hasText(asset.getClassification())) targets.requireAsset(sourceId, table, AssetAction.IMPORT);
        }
        boolean initialize = asset == null || !StringUtils.hasText(asset.getClassification());
        var result = checked(ingestion.prepareResModelTarget(sourceId, table, create && asset == null, initialize));
        if (!table.equals(result.get("table")) || !(result.get("columns") instanceof List<?> columns) || columns.size() != 197) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "未完成 RES-01 表结构校验");
        }
        var level = SecurityLevelCatalog.DEFAULT_DATA_SECURITY_LEVEL.code();
        if (asset == null) {
            var provenance = new IngestionLandingProvenance(level, Map.of(), null, source.getOwnerDept());
            var synced = sync.synchronizeLandingTable(source, parts[0], parts[1], provenance, columns.stream().map(String.class::cast).toList());
            if (!"SUCCESS".equals(synced.status()) || synced.tablesDiscovered() != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "专用表已就绪，请核对资产同步状态后重新保存模型");
            }
        } else if (initialize) {
            edits.lockCurrent(asset);
            catalog.ensureDatasetEditPermission(asset);
            if (!asset.equals(datasets.findUniqueByPhysicalLocator(sourceId, parts[0], parts[1]).orElse(null))
                || !checker.canPerform(asset, AssetAction.UPDATE)) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "专用表绑定或编辑权限已变更");
            }
            if (!StringUtils.hasText(asset.getClassification())) edits.apply(asset, level, true);
        }
        targets.requireAsset(sourceId, table, AssetAction.IMPORT);
    }

    public void bind(UUID sourceId, String table, UUID planId, String planName, UUID modelId, String modelName) {
        access.requireDataSourceAccess(sourceId, true);
        targets.requireAsset(sourceId, table, AssetAction.IMPORT);
        checked(ingestion.bindResModel(Map.of("targetDataSourceId", sourceId, "targetTable", table,
            "planId", planId, "planName", planName, "modelId", modelId, "name", modelName)));
    }

    private Map<String, Object> checked(ApiResponse<Map<String, Object>> response) {
        if (response.getStatus() == 200 && response.getData() != null) return response.getData();
        throw switch (response.getStatus()) {
            case 400 -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "请检查目标表是否存在且符合 RES-01 模板");
            case 409 -> new ResponseStatusException(HttpStatus.CONFLICT, "该模型或专用表已有其他关联");
            case 422 -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "专用表已有数据，请核对资产或选择空表");
            default -> new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法完成 RES 专用表配置，请核对数仓连接和建表权限");
        };
    }
}
