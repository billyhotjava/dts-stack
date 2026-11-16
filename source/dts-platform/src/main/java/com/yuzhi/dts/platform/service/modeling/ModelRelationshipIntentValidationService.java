package com.yuzhi.dts.platform.service.modeling;

import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.SaveImplementationCommand;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

@Service
public class ModelRelationshipIntentValidationService {
    private final ModelSpecApplicationService models;
    public ModelRelationshipIntentValidationService(ModelSpecApplicationService models) { this.models=models; }

    public void require(String tenant,ModelSpecView owner,SaveImplementationCommand command) {
        var intents=ModelRelationshipIntent.read(command.settings());
        if (intents.isEmpty()) return;
        if (owner.modelType()!=ModelSpecContract.ModelType.FACT) throw invalid("当前关系意图用于事实模型与维度模型");
        var refs=intents.stream().map(intent->new ModelRevisionRef(intent.dimensionModelSpecId(),intent.dimensionRevision())).toList();
        var visible=models.revisionsForRelationshipGraph(tenant,refs,32).stream()
            .collect(Collectors.toMap(model->new ModelRevisionRef(model.id(),model.revision()),Function.identity()));
        for (var intent:intents) {
            var ref=new ModelRevisionRef(intent.dimensionModelSpecId(),intent.dimensionRevision());
            var dimension=visible.get(ref);
            if (dimension==null || dimension.modelType()!=ModelSpecContract.ModelType.DIMENSION
                || !dimension.checksum().equals(intent.dimensionChecksum()) || !owner.dimensionRefs().contains(ref)) {
                throw invalid("关系需要明确声明可读取的维度设计修订；不会使用当前版本替代已保存的关系");
            }
            for (var key:intent.keys()) {
                var fact=owner.fields().stream().filter(field->field.name().equals(key.factField())).findFirst().orElseThrow(()->invalid("关系引用了不存在的事实字段"));
                var target=dimension.fields().stream().filter(field->field.name().equals(key.dimensionField())).findFirst().orElseThrow(()->invalid("关系引用了不存在的维度字段"));
                if (!ModelFieldPhysicalTypeContract.requireSupported(fact.dataType()).postgresType()
                    .equals(ModelFieldPhysicalTypeContract.requireSupported(target.dataType()).postgresType())) throw invalid("关系字段类型不一致，请明确转换后再配置");
            }
            if (intent.referenceCheck()) {
                ModelRelationshipIntent.checkedInput(intent,command.inputs());
                var grain=dimension.fields().stream().filter(field->field.role()==ModelSpecContract.FieldRole.KEY).map(ModelSpecContract.ModelField::name).toList();
                if (grain.size()!=1 || !grain.getFirst().equals(intent.keys().getFirst().dimensionField())) {
                    throw invalid("引用检测需要维度已声明的单字段粒度键；复合键和重复维度需单独配置受支持的检测");
                }
            }
        }
    }
    private static ModelSpecException invalid(String message) { return new ModelSpecException("MODEL_RELATIONSHIP_INTENT_INVALID",message,ModelSpecException.Kind.UNPROCESSABLE); }
}
