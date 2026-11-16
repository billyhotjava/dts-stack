package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelVersionGraphRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelVersionGraphRepository.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelVersionGraphServiceTest {
    private final ModelVersionGraphRepository facts=mock(ModelVersionGraphRepository.class);
    private final ModelSpecApplicationService models=mock(ModelSpecApplicationService.class);
    private final PlanExecutionHealthService access=mock(PlanExecutionHealthService.class);
    private final ModelVersionGraphService service=new ModelVersionGraphService(facts,models,access,new ObjectMapper());
    private final UUID plan=UUID.randomUUID(),binding=UUID.randomUUID(),group=UUID.randomUUID(),model=UUID.randomUUID();
    private final String checksum="a".repeat(64),implementation="b".repeat(64);
    private final Instant now=Instant.parse("2026-11-17T00:00:00Z");

    @Test void historicalRunsKeepTheirOwnRevisionsEnvironmentAndVerificationInsteadOfTheCurrentBindingHead() {
        when(facts.binding("t",plan,binding)).thenReturn(Optional.of(new Binding(binding,7,5,"prod","current-target","ACTIVE","c".repeat(64),"c".repeat(64))));
        when(facts.runExists("t",binding,group)).thenReturn(true);
        when(facts.run("t",binding,group)).thenReturn(List.of(row(2,"SUCCEEDED",false)));
        when(facts.runContext("t",binding,group)).thenReturn(Optional.of(new RunContext("TRIAL",null,"d".repeat(64),3,"test","historical-target")));
        var definition=definition(2);
        when(models.revisionsForRelationshipGraph("t",List.of(new ModelRevisionRef(model,2)),500)).thenReturn(List.of(definition));

        var result=service.read("t","operator",plan,binding,group);

        assertThat(result.selectedBindingVersion()).isEqualTo(3);
        assertThat(result.environment()).isEqualTo("test");
        assertThat(result.executionTargetKey()).isEqualTo("historical-target");
        assertThat(result.runMode()).isEqualTo("TRIAL");
        assertThat(result.nodes()).singleElement().satisfies(node->{
            assertThat(node.modelRevision()).isEqualTo(2);
            assertThat(node.implementationRevision()).isEqualTo(4);
            assertThat(node.status()).isEqualTo("SUCCEEDED");
            assertThat(node.artifactMetadataVerified()).isFalse();
        });
        verify(models,never()).get(anyString(),any());
        verify(facts,never()).deployment(anyString(),any());
        assertThat(result.columnLineageStatus()).isEqualTo("UNCONFIRMED");
        assertThat(result.stepObservationStatus()).isEqualTo("NOT_COLLECTED");
    }

    @Test void missingSnapshotsDoNotHideATaskEntryOrBorrowTheCurrentDefinitionChecksum() {
        when(facts.binding("t",plan,binding)).thenReturn(Optional.of(new Binding(binding,4,2,"prod","warehouse","DEPLOYING","x","y")));
        when(facts.deployment("t",binding)).thenReturn(List.of(new Row(model,2,null,null,null,null,null,"model.dts.orders","orders","DEPLOYING",null,null,false,now)));
        var historical=definition(2);
        when(models.revisionsForRelationshipGraph("t",List.of(new ModelRevisionRef(model,2)),500)).thenReturn(List.of(historical));

        var result=service.read("t","operator",plan,binding,null);

        assertThat(result.deploymentMatchesDesired()).isFalse();
        assertThat(result.nodes()).singleElement().satisfies(node->{
            assertThat(node.referenceStatus()).isEqualTo("UNKNOWN");
            assertThat(node.modelChecksum()).isNull();
            assertThat(node.implementationRevision()).isNull();
        });
        assertThat(result.incompleteReferences()).isTrue();
    }

    @Test void invisibleHistoricalModelsAndTheirIdentifiersAreNotReturned() {
        when(facts.binding("t",plan,binding)).thenReturn(Optional.of(new Binding(binding,1,1,"prod","warehouse","ACTIVE","x","x")));
        when(facts.deployment("t",binding)).thenReturn(List.of(row(2,"ACTIVE",false)));
        when(models.revisionsForRelationshipGraph("t",List.of(new ModelRevisionRef(model,2)),500)).thenReturn(List.of());
        var result=service.read("t","operator",plan,binding,null);
        assertThat(result.nodes()).isEmpty();
        assertThat(result.edges()).isEmpty();
        assertThat(result.incompleteReferences()).isTrue();
    }

    @Test void aRunFromAnotherBindingIsNotAMissingSuccessfulEmptyGraph() {
        when(facts.binding("t",plan,binding)).thenReturn(Optional.of(new Binding(binding,1,1,"prod","warehouse","ACTIVE","x","x")));
        when(facts.runExists("t",binding,group)).thenReturn(false);
        assertThatThrownBy(()->service.read("t","operator",plan,binding,group)).isInstanceOf(ModelSpecException.class)
            .extracting("code").isEqualTo("MODEL_VERSION_GRAPH_NOT_FOUND");
        verify(facts,never()).run(anyString(),any(),any());
    }

    private Row row(int revision,String status,boolean verified) {
        return new Row(model,revision,checksum,4,implementation,"GENERATED","[]","model.dts.orders","orders",status,UUID.randomUUID(),"e".repeat(64),verified,now);
    }
    private ModelSpecView definition(int revision) {
        var view=mock(ModelSpecView.class);when(view.id()).thenReturn(model);when(view.revision()).thenReturn(revision);
        when(view.checksum()).thenReturn(checksum);when(view.name()).thenReturn("付款明细");when(view.layer()).thenReturn(Layer.DWD);return view;
    }
}
