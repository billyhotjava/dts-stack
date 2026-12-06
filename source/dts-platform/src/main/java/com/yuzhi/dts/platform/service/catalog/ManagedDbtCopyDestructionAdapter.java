package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * dbt materializations use the same guarded PostgreSQL physical executor, but require an explicit
 * dbt-materialization ownership tag in addition to dts-managed-copy.
 */
@Component
@Order(5)
public class ManagedDbtCopyDestructionAdapter implements CatalogManagedCopyDestructionAdapter {

    public static final String ADAPTER_CODE = "DTS_DBT_MATERIALIZATION";

    private final ManagedPostgresCopyDestructionAdapter delegate;

    @Autowired
    public ManagedDbtCopyDestructionAdapter(ManagedPostgresCopyDestructionAdapter delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate is required");
    }

    @Override
    public boolean supports(CatalogDataset dataset) {
        if (dataset == null) {
            return false;
        }
        return ManagedCopyTagSupport.hasManagedCopyTag(dataset.getTags())
            && ManagedCopyTagSupport.hasDbtMaterializationTag(dataset.getTags());
    }

    @Override
    public DestructionResult destroy(CatalogDataset dataset, String actionRef) {
        if (!supports(dataset)) {
            return DestructionResult.blocked(
                ADAPTER_CODE,
                "Dataset must carry both dts-managed-copy and dbt-materialization tags"
            );
        }
        return delegate.destroy(dataset, actionRef, ADAPTER_CODE);
    }
}
