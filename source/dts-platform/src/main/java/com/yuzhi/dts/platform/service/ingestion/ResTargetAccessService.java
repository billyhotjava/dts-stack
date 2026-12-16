package com.yuzhi.dts.platform.service.ingestion;

import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.DatasetRowColumnPolicyEvaluator;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ResTargetAccessService {
    private final CatalogDatasetRepository datasets;
    private final AccessChecker checker;
    private final DatasetRowColumnPolicyEvaluator policies;

    public ResTargetAccessService(CatalogDatasetRepository datasets, AccessChecker checker, DatasetRowColumnPolicyEvaluator policies) {
        this.datasets = datasets;
        this.checker = checker;
        this.policies = policies;
    }

    /** Every operation requires read access. Writes and exports also require the corresponding DTS action. */
    public void requireAsset(UUID source, String table, AssetAction action) {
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
        if (!checker.canRead(asset) || (action != null && !checker.canPerform(asset, action))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未获得目标资产读取权限或所需的操作权限");
        }
        // The dedicated RES SQL path cannot safely rewrite arbitrary catalog security predicates.
        var policy = policies.evaluate(asset, null);
        if (!policy.rowPredicates().isEmpty() || !policy.maskedColumns().isEmpty() || !policy.maskingStrategies().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "当前资产存在 RES 无法执行的行列限制");
        }
    }
}
