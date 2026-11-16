package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.service.modeling.PhysicalRelationInspector.PhysicalColumn;
import com.yuzhi.dts.platform.service.modeling.serving.DefaultPhysicalPreviewPolicyAdapter;
import com.yuzhi.dts.platform.service.modeling.serving.PhysicalPreviewContract.ColumnPolicy;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Draft samples use the existing catalog policies; missing policy never grants raw-data access. */
@Component
public class ModelNodePreviewPolicy {
    private final CatalogDatasetRepository datasets;
    private final AccessChecker access;
    private final DefaultPhysicalPreviewPolicyAdapter policies;
    public ModelNodePreviewPolicy(CatalogDatasetRepository datasets,AccessChecker access,DefaultPhysicalPreviewPolicyAdapter policies) {
        this.datasets=datasets;this.access=access;this.policies=policies;
    }

    public boolean require(ModelRunPlanContract.InputFact source,List<PhysicalColumn> fields,String actor,String department) {
        UUID dataSource=UUID.fromString(source.dataSourceId());
        return require(dataSource,source.schemaName(),source.tableName(),fields,actor,department);
    }

    public boolean require(UUID dataSource,String schema,String table,List<PhysicalColumn> fields,String actor,String department) {
        var dataset=datasets.findUniqueByPhysicalLocator(dataSource,schema,table).orElseThrow(() -> denied());
        if(!dataSource.equals(dataset.getSourceId()) || !access.canRead(dataset) || !access.departmentAllowed(dataset,department)) throw denied();
        var decision=policies.resolveDataset(dataset,fields,actor);
        boolean masked=false;
        for(var field:fields) {
            var column=decision.columns().get(field.name());
            if(column==null || column.policy()==ColumnPolicy.DENY || column.policy()==ColumnPolicy.UNKNOWN) throw denied();
            masked|=column.policy()==ColumnPolicy.MASK;
        }
        // A derived expression may combine any selected input: use a conservative whole-result mask.
        return masked;
    }
    private static ModelSpecException denied() {
        return new ModelSpecException("MODEL_NODE_PREVIEW_POLICY_REQUIRED","来源的样本查看权限、字段密级或脱敏策略尚不能确认",
            ModelSpecException.Kind.FORBIDDEN);
    }
}
