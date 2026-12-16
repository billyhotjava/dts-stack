package com.yuzhi.dts.platform.service.ingestion;

import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ResTargetAccessService {
    private final CatalogDatasetRepository datasets;
    private final AccessChecker checker;
    private final DatasetRowColumnPolicyEvaluator policies;

    private final ResModelResolver models;

    public ResTargetAccessService(CatalogDatasetRepository datasets, AccessChecker checker, DatasetRowColumnPolicyEvaluator policies,
        ResModelResolver models) {
        this.datasets = datasets;
        this.checker = checker;
        this.policies = policies;
        this.models = models;
    }

    public List<Map<String, Object>> importModels(UUID source, List<?> bindings) {
        return models.importModels(source, bindings);
    }

    public void requireImport(UUID source, String table, String floor) {
        var asset = findAsset(source, table);
        checkAsset(asset, AssetAction.IMPORT);
        requireLevel(asset, floor);
        models.requireCurrent(source, table);
    }

    private void requireLevel(CatalogDataset asset, String floor) {
        if (SecurityLevelCatalog.normalizeDataCode(floor) == null
            || !SecurityLevelCatalog.isDataAtLeast(asset.getClassification(), floor)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "该专用表不允许接收此文件，请核对目标表的访问策略");
        }
    }

    public void requireAsset(UUID source, String table, AssetAction action) {
        checkAsset(findAsset(source, table), action);
    }

    private CatalogDataset findAsset(UUID source, String table) {
        if (table == null || !table.matches("[a-z_][a-z_0-9]{0,62}[.][a-z_][a-z0-9_]{0,62}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择模型对应的 RES 专用表");
        }
        String[] parts = table.split("[.]");
        var assets = datasets.findBySourceIdAndHiveTableIgnoreCaseAndEnabledTrue(source, parts[1]).stream()
            .filter(asset -> parts[0].equals(asset.getHiveDatabase()) && parts[1].equals(asset.getHiveTable())).toList();
        if (assets.size() != 1) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "请先同步并核对 RES 专用表的唯一有效资产");
        }
        return assets.get(0);
    }

    private void checkAsset(CatalogDataset asset, AssetAction action) {
        if (SecurityLevelCatalog.normalizeDataCode(asset.getClassification()) == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "专用表尚未完成初始化，请核对表资产");
        }
        if (!checker.canRead(asset)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前账号无权读取该表资产");
        if (action != null && !checker.canPerform(asset, action)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, action == AssetAction.IMPORT ? "未获得表资产导入权限" : "未获得表资产导出权限");
        }
        // The dedicated RES SQL path cannot safely rewrite arbitrary catalog security predicates.
        var policy = policies.evaluate(asset, null);
        if (!policy.rowPredicates().isEmpty() || !policy.maskedColumns().isEmpty() || !policy.maskingStrategies().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前资产存在 RES 无法执行的行列限制");
        }
    }
}
