package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelRelationshipIntentValidationServiceTest {
    private final ModelSpecApplicationService models=mock(ModelSpecApplicationService.class);
    private final ModelRelationshipIntentValidationService service=new ModelRelationshipIntentValidationService(models);
    private final UUID dimension=UUID.randomUUID();
    private final String checksum="a".repeat(64);
    private ModelSpecView owner() {
        var owner=mock(ModelSpecView.class);when(owner.modelType()).thenReturn(ModelType.FACT);
        var fields=List.of(field("customer_id","text",FieldRole.KEY));
        when(owner.fields()).thenReturn(fields);
        when(owner.dimensionRefs()).thenReturn(List.of(new ModelRevisionRef(dimension,2)));return owner;
    }
    private ModelSpecView dimension(String type,boolean compound) {
        var model=mock(ModelSpecView.class);when(model.id()).thenReturn(dimension);when(model.revision()).thenReturn(2);when(model.checksum()).thenReturn(checksum);
        when(model.modelType()).thenReturn(ModelType.DIMENSION);
        var fields=compound ? List.of(field("id",type,FieldRole.KEY),field("period","text",FieldRole.KEY)) : List.of(field("id",type,FieldRole.KEY));
        when(model.fields()).thenReturn(fields);
        when(models.revisionsForRelationshipGraph("t",List.of(new ModelRevisionRef(dimension,2)),32)).thenReturn(List.of(model));return model;
    }
    @Test void aPinnedSingleKeyRelationshipCanCreateATestWithoutChangingItsSqlJoin() {
        dimension("text",false);var command=command();
        assertThatCode(()->service.require("t",owner(),command)).doesNotThrowAnyException();
        org.assertj.core.api.Assertions.assertThat(command.settings()).doesNotContainKey("joins");
    }
    @Test void invisibleHistoricalDimensionsCannotBeReplacedWithTheLatestVisibleVersion() {
        when(models.revisionsForRelationshipGraph("t",List.of(new ModelRevisionRef(dimension,2)),32)).thenReturn(List.of());
        assertThatThrownBy(()->service.require("t",owner(),command())).isInstanceOf(ModelSpecException.class)
            .extracting("code").isEqualTo("MODEL_RELATIONSHIP_INTENT_INVALID");
        verify(models,never()).get(anyString(),any());
    }
    @Test void untrustedFieldTypesAndCompositeDimensionGrainCannotGenerateAnExecutableSingleKeyTest() {
        dimension("bigint",false);
        assertThatThrownBy(()->service.require("t",owner(),command())).isInstanceOf(ModelSpecException.class).hasMessageContaining("类型不一致");
        dimension("text",true);
        assertThatThrownBy(()->service.require("t",owner(),command())).isInstanceOf(ModelSpecException.class).hasMessageContaining("单字段粒度键");
    }
    private SaveImplementationCommand command() {
        var intent=Map.<String,Object>of("dimensionModelSpecId",dimension.toString(),"dimensionRevision",2,"dimensionChecksum",checksum,
            "cardinality","MANY_TO_ONE","keys",List.of(Map.of("factField","customer_id","dimensionField","id")),"referenceCheck",true,"nullPolicy","FAIL");
        return new SaveImplementationCommand(InputMode.UPSTREAM_MODEL,List.of(new UpstreamModelInput(dimension,2,checksum,4,"b".repeat(64),"model.dts.dim_customer")),
            List.of(),Map.of("targetPhysicalName","payments","loadStrategy","FULL","relationshipIntents",List.of(intent)),ImplementationMode.DESIGNER_GENERATED,"table","save-test");
    }
    private static ModelField field(String name,String type,FieldRole role) {
        var field=mock(ModelField.class);when(field.name()).thenReturn(name);when(field.dataType()).thenReturn(type);when(field.role()).thenReturn(role);return field;
    }
}
