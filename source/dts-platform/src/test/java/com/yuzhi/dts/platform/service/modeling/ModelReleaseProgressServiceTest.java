package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class ModelReleaseProgressServiceTest {
    final UUID plan=UUID.randomUUID(), model=UUID.randomUUID();
    final ModelReleaseCandidateApplicationService candidates=mock(ModelReleaseCandidateApplicationService.class);
    final ModelSpecApplicationService models=mock(ModelSpecApplicationService.class);
    final ModelReleaseProgressRepository lookups=mock(ModelReleaseProgressRepository.class);
    final ModelStructureBuildService structures=mock(ModelStructureBuildService.class);
    final ModelCurrentProgressQueryService current=mock(ModelCurrentProgressQueryService.class);
    final ModelReleaseProgressService service=new ModelReleaseProgressService(candidates,models,lookups,structures,current);
    @Test void readsNewOperationalProgressWithoutLoadingLegacyCandidates() {
        var spec=mock(ModelSpecView.class);
        when(spec.planId()).thenReturn(plan); when(spec.name()).thenReturn("payment"); when(spec.revision()).thenReturn(2);
        when(models.get("tenant",model)).thenReturn(spec);
        when(lookups.latestStructureBuilds("tenant",plan,"dev",List.of(model))).thenReturn(Map.of(model,
            new ModelReleaseProgressRepository.StructureBuild(UUID.randomUUID(),"STRUCTURE_READY",null)));
        var committed=new ModelCurrentProgress(ModelCurrentProgress.State.READY,"MODEL_RUN_COMMITTED","已提交",null,null,List.of(),null);
        when(current.current(eq("tenant"),eq("dev"),anyList())).thenReturn(Map.of(model,committed));
        var result=service.progress("tenant","actor",plan,"dev",List.of(model));
        assertThat(result.models().getFirst().data()).isEqualTo(DataState.SUCCEEDED);
        assertThat(result.models().getFirst().progress()).isSameAs(committed);
        assertThat(result.primary().action()).isEqualTo(PrimaryAction.NONE);
        verify(candidates).canMaintainForRead("tenant","actor",plan); verifyNoMoreInteractions(candidates);
    }
    @Test void progressReturnsCurrentSchemaOnlyImplementationForBuildActions() {
        var spec = mock(ModelSpecView.class);
        when(spec.planId()).thenReturn(plan);
        when(models.get("tenant", model)).thenReturn(spec);
        when(models.schemaOnlyModelIds("tenant", List.of(model))).thenReturn(java.util.Set.of(model));
        var result = service.progress("tenant", "actor", plan, "dev", List.of(model));
        assertThat(result.models()).singleElement().satisfies(row -> assertThat(row.implementationSchemaOnly()).isTrue());
    }

    @Test void buildDelegatesOnlyToTheStructureCommandAndReusesTheIntentIdentity() {
        var receipt=new StructureBuildResult(null,List.of(),false,0);
        when(structures.start(eq("tenant"),eq("actor"),eq(plan),anyString(),any())).thenReturn(receipt);
        var command=new BuildCommand("dev",List.of(model),null);
        assertThat(service.build("tenant","actor",plan,"request",command).structureBuild()).isSameAs(receipt);
        assertThat(service.build("tenant","actor",plan,"request",command).structureBuild()).isSameAs(receipt);
        verify(structures,times(2)).start("tenant","actor",plan,ModelReleaseProgressService.key("request","structure"),
            new StructureBuildCommand("dev",List.of(model),ModelReleaseProgressService.REASON,ModelMaterializationPlanContract.Strategy.CURRENT_ONLY));
        verifyNoInteractions(candidates,current,lookups);
    }
    @Test void aModelCannotBeReadThroughAnotherPlansProgressEntry() {
        var spec=mock(ModelSpecView.class); when(spec.planId()).thenReturn(UUID.randomUUID()); when(models.get("tenant",model)).thenReturn(spec);
        assertThatThrownBy(()->service.progress("tenant","actor",plan,"dev",List.of(model))).isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(current,structures);
    }
}
