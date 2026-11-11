package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildCommand;
import com.yuzhi.dts.platform.service.modeling.ModelStructureBuildService.StructureBuildResult;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The legacy batch failed only because ODS data was absent; recovery must close it before reserving structures. */
class ModelLegacyOdsBuildRecoveryTest {
    @Test
    void closesTheOdsBlockedReleaseBeforeStartingStructures() {
        String tenant = "tenant-1";
        String actor = "user-1";
        UUID planId = UUID.randomUUID();
        UUID releaseId = UUID.randomUUID();
        UUID modelId = UUID.randomUUID();
        var candidates = mock(ModelReleaseCandidateApplicationService.class);
        var models = mock(ModelSpecApplicationService.class);
        var lookups = mock(ModelReleaseProgressRepository.class);
        var waits = mock(ModelBuildWaitRepository.class);
        var structures = mock(ModelStructureBuildService.class);
        var model = mock(ModelSpecView.class);
        when(model.id()).thenReturn(modelId);
        when(model.name()).thenReturn("dwd_patent");
        when(model.revision()).thenReturn(3);
        when(models.get(tenant, modelId)).thenReturn(model);
        var candidate = mock(CandidateView.class);
        when(candidate.id()).thenReturn(releaseId);
        when(candidate.version()).thenReturn(3);
        when(candidate.origin()).thenReturn(CandidateOrigin.BATCH_WORKBENCH);
        when(candidate.status()).thenReturn(DeliveryStatus.BUILD_FAILED);
        var entry = mock(EntryView.class);
        when(entry.modelSpecId()).thenReturn(modelId);
        when(entry.revision()).thenReturn(3);
        when(candidate.entries()).thenReturn(List.of(entry));
        var workspace = mock(WorkbenchView.class);
        when(workspace.candidate()).thenReturn(candidate);
        when(workspace.allowedActions()).thenReturn(List.of(WorkspaceAction.CANCEL_CANDIDATE));
        when(workspace.primaryBlocker()).thenReturn(
            new BlockerView("ODS_UPSTREAM_DATA_NOT_READY", "等待 ODS 表接入数据"));
        when(candidates.workspaceForCandidate(tenant, actor, planId, releaseId)).thenReturn(workspace);
        when(lookups.latestDataCandidates(tenant, planId, "dev", List.of(modelId))).thenReturn(Map.of(modelId, releaseId));
        when(lookups.latestStructureBuilds(tenant, planId, "dev", List.of(modelId))).thenReturn(Map.of());
        when(waits.latest(tenant, planId, "dev")).thenReturn(List.of());
        var preview = mock(ModelMaterializationPlanContract.Preview.class);
        when(preview.orderedEntries()).thenReturn(List.of());
        when(candidates.previewMaterializationPlan(eq(tenant), eq(actor), eq(planId), any())).thenReturn(preview);
        var started = new StructureBuildResult(null, List.of(), false, 1);
        when(structures.start(eq(tenant), eq(actor), eq(planId), anyString(), any())).thenReturn(started);
        var service = new ModelReleaseProgressService(candidates, models, lookups, waits, structures, mock(ModelCurrentProgressQueryService.class));

        var result = service.build(tenant, actor, planId, "legacy-ods-recovery",
            new ModelReleaseProgressService.BuildCommand("dev", List.of(modelId), null));

        assertThat(result.started()).isTrue();
        assertThat(result.structureBuild()).isSameAs(started);
        var order = inOrder(candidates, structures);
        order.verify(candidates).cancel(eq(tenant), eq(actor), eq(planId), eq(releaseId), eq(3), anyString(), anyString());
        order.verify(structures).start(eq(tenant), eq(actor), eq(planId), anyString(),
            eq(new StructureBuildCommand("dev", List.of(modelId), ModelReleaseProgressService.REASON,
                ModelMaterializationPlanContract.Strategy.WITH_MISSING_UPSTREAMS, List.of(modelId))));
    }
}
