package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelRelationFactsRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelRelationFactsRepository.Inputs;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelOdsConsumptionServiceTest {
    @Test void sourceConsumptionCountsOnlyTheLoadedVisibleWindowAndDistinguishesLogicFromActualInput() {
        var models=mock(ModelSpecApplicationService.class);var facts=mock(ModelRelationFactsRepository.class);
        var service=new ModelOdsConsumptionService(models,facts,new ObjectMapper());
        UUID source=UUID.randomUUID(),plan=UUID.randomUUID(),logicalId=UUID.randomUUID(),actualId=UUID.randomUUID(),next=UUID.randomUUID();
        String checksum="a".repeat(64);
        var ods=mock(ModelSpecView.class);when(ods.id()).thenReturn(source);when(ods.revision()).thenReturn(2);when(ods.checksum()).thenReturn(checksum);
        when(ods.modelType()).thenReturn(ModelType.SOURCE);when(ods.layer()).thenReturn(Layer.ODS);when(ods.planId()).thenReturn(plan);
        when(models.revision("t",new ModelRevisionRef(source,2))).thenReturn(ods);
        var logical=consumer(logicalId);when(logical.dependsOn()).thenReturn(List.of(new ModelRevisionRef(source,2)));
        var actual=consumer(actualId);when(actual.dependsOn()).thenReturn(List.of(new ModelRevisionRef(source,1)));
        var nextModel=consumer(next);
        when(models.listForRelationshipGraph("t",plan,null,3)).thenReturn(List.of(logical,actual,nextModel));
        when(facts.currentInputs("t",plan,List.of(logicalId,actualId))).thenReturn(List.of(new Inputs(actualId,"UPSTREAM_MODEL",
            "[{\"modelSpecId\":\""+source+"\",\"revision\":2,\"checksum\":\""+checksum+"\"}]")));

        var page=service.read("t",source,2,checksum,null,2);

        assertThat(page.scope()).isEqualTo("VISIBLE_CURRENT_MODELS");
        assertThat(page.inspectedVisibleModels()).isEqualTo(2);
        assertThat(page.nextAfterModelId()).isEqualTo(actualId);
        assertThat(page.content()).hasSize(2);
        assertThat(page.content().get(0).logicalReference()).isTrue();
        assertThat(page.content().get(0).implementationReference()).isFalse();
        assertThat(page.content().get(1).logicalReference()).isFalse();
        assertThat(page.content().get(1).implementationReference()).isTrue();
        verify(facts).currentInputs("t",plan,List.of(logicalId,actualId));
        verify(models,never()).list(anyString(),any(),any(),any(),any());
    }
    private static ModelSpecView consumer(UUID id) {
        var model=mock(ModelSpecView.class);when(model.id()).thenReturn(id);when(model.revision()).thenReturn(3);
        when(model.checksum()).thenReturn("b".repeat(64));when(model.name()).thenReturn("明细");when(model.layer()).thenReturn(Layer.DWD);
        when(model.dependsOn()).thenReturn(List.of());return model;
    }
}
