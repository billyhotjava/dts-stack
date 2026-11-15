package com.yuzhi.dts.platform.service.modeling;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.governance.IndicatorService;
import com.yuzhi.dts.platform.service.modeling.ModelDefinitionPublicationContract.ModelRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceLocator;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanContract.SourceType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Validates saved metadata identities and ACLs without asking whether source data has arrived. */
@Service
public class ModelDefinitionReferenceValidator {
    private static final int MAX_REFERENCES=200;
    private final ModelSpecApplicationService models;
    private final ModelSpecRepository repository;
    private final ModelingSourceScopeGuard scope;
    private final ObjectMapper mapper;
    private final IndicatorService indicators;

    public ModelDefinitionReferenceValidator(ModelSpecApplicationService models, ModelSpecRepository repository,
        ModelingSourceScopeGuard scope, ObjectMapper mapper, IndicatorService indicators) {
        this.models=models;this.repository=repository;this.scope=scope;this.mapper=mapper;this.indicators=indicators;
    }

    public List<ModelRef> requireValid(String tenant, ModelSpecView owner) {
        int count=owner.sourceRefs().size()+owner.dependsOn().size()+owner.dimensionRefs().size()+owner.metricRefs().size();
        if (count>MAX_REFERENCES) throw invalid("MODEL_DEFINITION_REFERENCE_LIMIT","单个定义最多校验200个来源与业务引用，请拆分过大的加工模型");
        Map<ModelRevisionRef,ModelSpecView> pinned=new LinkedHashMap<>();
        java.util.stream.Stream.concat(owner.dependsOn().stream(),owner.dimensionRefs().stream())
            .distinct().forEach(reference -> pinned.put(reference,models.revision(tenant,reference)));
        scope.requireModels(tenant,owner.planId(),pinned.keySet().stream().map(ModelRevisionRef::modelSpecId).distinct().toList());
        for (Map.Entry<ModelRevisionRef,ModelSpecView> entry:pinned.entrySet()) {
            ModelSpecView target=entry.getValue();
            ModelSpecView current=models.get(tenant,entry.getKey().modelSpecId());
            if (target.revision()!=entry.getKey().revision() || !target.id().equals(entry.getKey().modelSpecId()) ||
                !ModelSpecContract.isCanonicalReferenceTarget(target) || current.status()==ModelStatus.ARCHIVED ||
                target.id().equals(owner.id())) {
                throw invalid("MODEL_DEFINITION_MODEL_REFERENCE_INVALID","锁定的上游设计不存在、已退役或不符合引用契约");
            }
        }
        for (ModelRevisionRef ref:owner.dependsOn()) {
            ModelSpecView target=pinned.get(ref);
            if (!ModelSpecContract.allowsUpstreamModel(owner.modelType(),target.modelType(),target.layer())) {
                throw invalid("MODEL_DEFINITION_MODEL_REFERENCE_INVALID","上游模型类型或分层不符合当前模型的引用规则");
            }
        }
        for (ModelRevisionRef ref:owner.dimensionRefs()) {
            if (!ModelSpecContract.isCanonicalDimension(pinned.get(ref))) {
                throw invalid("MODEL_DEFINITION_DIMENSION_REFERENCE_INVALID","维度引用必须固定到DWD维度模型修订");
            }
        }
        for (SourceRef ref:owner.sourceRefs()) requireSource(tenant,owner,ref);
        for (MetricRef ref:owner.metricRefs()) requireMetric(ref);
        return pinned.values().stream().map(model -> new ModelRef(model.id(),model.revision(),model.checksum())).toList();
    }

    private void requireSource(String tenant,ModelSpecView owner,SourceRef ref) {
        var binding=repository.findSourceBinding(tenant,owner.planId(),ref.sourceBindingId()).orElseThrow(
            () -> invalid("MODEL_DEFINITION_SOURCE_REFERENCE_INVALID","来源元数据绑定不存在，请重新确认来源"));
        SourceKind kind=switch (binding.sourceType()) {
            case "CATALOG_TABLE","CONNECTION_TABLE" -> SourceKind.TABLE;
            case "EXCEL_FILE" -> SourceKind.DATASET;
            case "DBT_NODE" -> SourceKind.DBT_MODEL;
            default -> null;
        };
        if (!"CONFIRMED".equals(binding.confirmationStatus()) || kind!=ref.kind() ||
            !Objects.equals(binding.sourceId(),ref.ref()) || !Objects.equals(binding.sourceVersion(),ref.resolvedVersion()) ||
            binding.locatorJson()==null || binding.locatorJson().isBlank()) {
            throw invalid("MODEL_DEFINITION_SOURCE_REFERENCE_INVALID","来源元数据未确认或固定版本已变化，请核对来源");
        }
        SourceType type=SourceType.valueOf(binding.sourceType());
        SourceLocator locator;
        String sourceId;
        try {
            locator=mapper.readValue(binding.locatorJson(),SourceLocator.class);
            sourceId=WarehousePlanContract.canonicalSourceId(type,locator);
        } catch (JsonProcessingException | IllegalArgumentException invalidMetadata) {
            var error=invalid("MODEL_DEFINITION_SOURCE_REFERENCE_INVALID","来源定位元数据无效，请重新确认来源");
            error.initCause(invalidMetadata);
            throw error;
        }
        if (!Objects.equals(sourceId,binding.sourceId())) {
            throw invalid("MODEL_DEFINITION_SOURCE_REFERENCE_INVALID","来源标识与定位元数据不一致");
        }
        scope.requireSource(tenant,owner.planId(),type,locator);
    }

    private void requireMetric(MetricRef reference) {
        UUID id;
        try {
            id=UUID.fromString(reference.metricId());
        } catch (IllegalArgumentException invalidId) {
            var error=invalid("MODEL_DEFINITION_METRIC_REFERENCE_INVALID","指标引用标识无效");
            error.initCause(invalidId);
            throw error;
        }
        var current=indicators.get(id,null);
        String version="v"+reference.version();
        var pinned=indicators.getVersion(id,version,null);
        if ("ARCHIVED".equalsIgnoreCase(current.getStatus()) || !"PUBLISHED".equalsIgnoreCase(pinned.getStatus()) ||
            !id.equals(pinned.getIndicatorId()) || !version.equals(pinned.getVersion())) {
            throw invalid("MODEL_DEFINITION_METRIC_REFERENCE_INVALID","指标引用版本尚未发布或指标已退役");
        }
    }

    private static ModelSpecException invalid(String code,String message) {
        return new ModelSpecException(code,message,ModelSpecException.Kind.UNPROCESSABLE);
    }
}
