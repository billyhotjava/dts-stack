package com.yuzhi.dts.platform.service.governance;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.service.modeling.DataStandardSecurity;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

/** Object-level read gate shared by data-quality query and export services. */
@Service
public class QualityDatasetReadGuard {

    private final CatalogDatasetRepository datasets;
    private final DefaultLakeDatasetGuard defaultLakeDatasetGuard;
    private final AccessChecker accessChecker;
    private final DataStandardSecurity security;
    private final QualityEffectiveDepartmentResolver departmentResolver;

    public QualityDatasetReadGuard(
        CatalogDatasetRepository datasets,
        DefaultLakeDatasetGuard defaultLakeDatasetGuard,
        AccessChecker accessChecker,
        DataStandardSecurity security,
        QualityEffectiveDepartmentResolver departmentResolver
    ) {
        this.datasets = datasets;
        this.defaultLakeDatasetGuard = defaultLakeDatasetGuard;
        this.accessChecker = accessChecker;
        this.security = security;
        this.departmentResolver = departmentResolver;
    }

    public CatalogDataset requireReadable(UUID datasetId, String activeDeptHeader) {
        return requireAccess(defaultLakeDatasetGuard.requireDefaultLakeDataset(datasetId), activeDeptHeader);
    }

    public CatalogDataset requireReportReadable(UUID datasetId, String activeDeptHeader) {
        if (datasetId == null) throw new AccessDeniedException("质量报告缺少可授权的数据集");
        CatalogDataset dataset = datasets.findById(datasetId).orElseThrow(() -> new AccessDeniedException("质量报告缺少可授权的数据集"));
        return requireAccess(dataset, activeDeptHeader);
    }

    private CatalogDataset requireAccess(CatalogDataset dataset, String activeDeptHeader) {
        if (!isReadable(dataset, activeDeptHeader)) {
            throw new AccessDeniedException("当前账号无权访问该数据集");
        }
        return dataset;
    }

    public Set<UUID> readableDatasetIds(Collection<CatalogDataset> datasets, String activeDeptHeader) {
        if (datasets == null || datasets.isEmpty()) return Set.of();
        UUID sourceId = defaultLakeDatasetGuard.requireDefaultLakeSourceId();
        return readableReportDatasetIds(datasets.stream().filter(dataset ->
            defaultLakeDatasetGuard.isDefaultLakeDataset(dataset, sourceId)).toList(), activeDeptHeader);
    }

    public Set<UUID> readableReportDatasetIds(Collection<CatalogDataset> datasets, String activeDeptHeader) {
        Set<UUID> readable = new HashSet<>();
        for (CatalogDataset dataset : datasets) {
            if (dataset != null && dataset.getId() != null && isReadable(dataset, activeDeptHeader)) {
                readable.add(dataset.getId());
            }
        }
        return readable;
    }

    private boolean isReadable(CatalogDataset dataset, String activeDeptHeader) {
        if (!accessChecker.canRead(dataset)) return false;
        if (security.hasInstituteScope()) {
            return true;
        }
        String activeDept = departmentResolver.resolve(activeDeptHeader);
        return security.hasDepartmentScope() && accessChecker.departmentAllowed(dataset, activeDept);
    }
}
