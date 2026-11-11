package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseProgressRepository.PublishedRevision;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.DeliveryStatus;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateOrigin;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CommandResult;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.EntryView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkbenchView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.WorkspaceAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.CandidateProgress;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.DataState;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.ModelProgress;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.PrimaryAction;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.ProgressView;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.PublishCommand;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.StructureState;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseProgressService.UpstreamRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.Layer;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelRevisionRef;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Several selected models publish upstream first, one release after another, without the user ordering them. */
class ModelReleaseOrderedPublicationTest {

    private static final String TENANT = "tenant-1";
    private static final String ACTOR = "user-1";
    private static final UUID PLAN = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID ODS = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final UUID DWD = UUID.fromString("00000000-0000-0000-0000-000000000012");
    private static final UUID DWS = UUID.fromString("00000000-0000-0000-0000-000000000013");
    private static final UUID ADS = UUID.fromString("00000000-0000-0000-0000-000000000014");
    private static final UUID ODS_RELEASE = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID DWD_RELEASE = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
    private static final UUID ADS_RELEASE = UUID.fromString("00000000-0000-0000-0000-0000000000c4");

    private final ModelReleaseCandidateApplicationService candidates = mock(ModelReleaseCandidateApplicationService.class);
    private final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    private final ModelReleaseProgressRepository lookups = mock(ModelReleaseProgressRepository.class);
    private final ModelBuildWaitRepository waits = mock(ModelBuildWaitRepository.class);
    private final ModelStructureBuildService structures = mock(ModelStructureBuildService.class);
    private ModelReleaseProgressService service;

    @BeforeEach
    void setUp() {
        service = new ModelReleaseProgressService(candidates, models, lookups, waits, structures, mock(ModelCurrentProgressQueryService.class));
    }

    @Test
    void ordersTheSelectionUpstreamFirstWhateverOrderItWasPickedIn() {
        Map<UUID, ModelSpecView> specs = new LinkedHashMap<>();
        specs.put(ADS, spec(ADS, "ads_patent_board", Layer.ADS, DWS));
        specs.put(DWD, spec(DWD, "dwd_patent", Layer.DWD, ODS));
        specs.put(ODS, spec(ODS, "ods_patent", Layer.ODS));
        specs.put(DWS, spec(DWS, "dws_patent_day", Layer.DWS, DWD));

        assertThat(ModelReleaseProgressService.upstreamFirst(List.copyOf(specs.keySet()), specs))
            .containsExactly(ODS, DWD, DWS, ADS);
    }

    @Test
    void aDependencyOutranksTheLayerAndACycleKeepsTheSelectionOrder() {
        UUID ods = UUID.randomUUID();
        UUID stgFromDwd = UUID.randomUUID();
        UUID dwd = UUID.randomUUID();
        Map<UUID, ModelSpecView> specs = new LinkedHashMap<>();
        specs.put(stgFromDwd, spec(stgFromDwd, "stg_from_dwd", Layer.STG, dwd));
        specs.put(dwd, spec(dwd, "dwd", Layer.DWD, ods));
        specs.put(ods, spec(ods, "ods", Layer.ODS));
        assertThat(ModelReleaseProgressService.upstreamFirst(List.copyOf(specs.keySet()), specs)).containsExactly(ods, dwd, stgFromDwd);

        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        Map<UUID, ModelSpecView> cycle = new LinkedHashMap<>();
        cycle.put(a, spec(a, "a", Layer.DWD, b));
        cycle.put(b, spec(b, "b", Layer.DWD, a));
        assertThat(ModelReleaseProgressService.upstreamFirst(List.of(a, b), cycle)).containsExactly(a, b);
    }

    @Test
    void theProgressListsUpstreamsFirstAndNamesTheUnpublishedUpstreamOfARetry() {
        // Field case S10DC: the ADS retry kept failing while its DWD upstream had never been published.
        model(ODS, "ods_patent_register", Layer.ODS);
        model(DWD, "biz_dwd_patent_register", Layer.DWD, ODS);
        model(ADS, "biz_ads_patent_board", Layer.ADS, DWD);
        release(ADS_RELEASE, DeliveryStatus.PARTIAL, List.of(WorkspaceAction.RETRY_PUBLICATION), ADS);
        when(lookups.latestDataCandidates(eq(TENANT), eq(PLAN), eq("dev"), any())).thenReturn(Map.of(ADS, ADS_RELEASE));
        when(lookups.publishedRevisions(eq(TENANT), eq("dev"), any())).thenReturn(Set.of());

        ProgressView alone = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(ADS));

        assertThat(alone.candidates().getFirst().waitingUpstreams()).extracting(UpstreamRef::name)
            .containsExactly("biz_dwd_patent_register");
        assertThat(alone.primary().action()).isEqualTo(PrimaryAction.NONE);
        assertThat(alone.primary().hint()).contains("需先发布上游模型：biz_dwd_patent_register");

        when(lookups.publishedRevisions(eq(TENANT), eq("dev"), any())).thenReturn(Set.of(new PublishedRevision(DWD, 1, "target-1")));
        ProgressView ready = service.progress(TENANT, ACTOR, PLAN, "dev", List.of(ADS, ODS, DWD));

        assertThat(ready.models()).extracting(ModelProgress::modelSpecId).containsExactly(ODS, DWD, ADS);
        assertThat(ready.candidates().getFirst().waitingUpstreams()).isEmpty();
        assertThat(service.progress(TENANT, ACTOR, PLAN, "dev", List.of(ADS)).primary().action())
            .isEqualTo(PrimaryAction.RETRY_PUBLICATION);
    }

    @Test
    void thePrimaryNamesTheOrderedPublicationWhenSeveralReleasesWait() {
        List<ModelProgress> rows = List.of(
            row(ODS, DataState.TRIAL_PASSED, ODS_RELEASE),
            row(DWD, DataState.PUBLISHING, DWD_RELEASE),
            row(ADS, DataState.PUBLISHING, ADS_RELEASE));
        List<CandidateProgress> releases = List.of(
            progress(ODS_RELEASE, DeliveryStatus.APPROVED, List.of(WorkspaceAction.PUBLISH), List.of(), ODS),
            progress(DWD_RELEASE, DeliveryStatus.PARTIAL, List.of(WorkspaceAction.RETRY_PUBLICATION),
                List.of(new UpstreamRef(ODS, "ods_patent_register")), DWD),
            progress(ADS_RELEASE, DeliveryStatus.PARTIAL, List.of(WorkspaceAction.RETRY_PUBLICATION),
                List.of(new UpstreamRef(DWD, "biz_dwd_patent_register")), ADS));

        var primary = ModelReleaseProgressService.primary(rows, releases);

        assertThat(primary.action()).isEqualTo(PrimaryAction.PUBLISH);
        assertThat(primary.candidateId()).isEqualTo(ODS_RELEASE);
        assertThat(primary.label()).isEqualTo("按顺序发布 3 个模型");
    }

    @Test
    void publishesEveryReadyReleaseUpstreamFirstOneAfterAnother() {
        ModelReleaseProgressService ordered = spy(service);
        ProgressView start = view(
            List.of(row(ODS, DataState.TRIAL_PASSED, ODS_RELEASE), row(DWD, DataState.PUBLISHING, DWD_RELEASE)),
            List.of(
                progress(ODS_RELEASE, DeliveryStatus.APPROVED, List.of(WorkspaceAction.PUBLISH), List.of(), ODS),
                progress(DWD_RELEASE, DeliveryStatus.PARTIAL, List.of(WorkspaceAction.RETRY_PUBLICATION),
                    List.of(new UpstreamRef(ODS, "ods_patent_register")), DWD)));
        ProgressView odsDone = view(
            List.of(row(ODS, DataState.PUBLISHED, ODS_RELEASE), row(DWD, DataState.PUBLISHING, DWD_RELEASE)),
            List.of(
                progress(ODS_RELEASE, DeliveryStatus.PUBLISHED, List.of(), List.of(), ODS),
                progress(DWD_RELEASE, DeliveryStatus.PARTIAL, List.of(WorkspaceAction.RETRY_PUBLICATION), List.of(), DWD)));
        ProgressView allDone = view(
            List.of(row(ODS, DataState.PUBLISHED, ODS_RELEASE), row(DWD, DataState.PUBLISHED, DWD_RELEASE)),
            List.of(
                progress(ODS_RELEASE, DeliveryStatus.PUBLISHED, List.of(), List.of(), ODS),
                progress(DWD_RELEASE, DeliveryStatus.PUBLISHED, List.of(), List.of(), DWD)));
        CommandResult published = result(DeliveryStatus.PUBLISHED);
        doReturn(start, odsDone, allDone).when(ordered).progress(TENANT, ACTOR, PLAN, "dev", List.of(DWD, ODS));
        when(candidates.publish(eq(TENANT), eq(ACTOR), eq(PLAN), eq(ODS_RELEASE), eq(4), anyString(), anyString()))
            .thenReturn(published);
        when(candidates.retryPublication(eq(TENANT), eq(ACTOR), eq(PLAN), eq(DWD_RELEASE), eq(4), anyString(), anyString()))
            .thenReturn(published);

        var outcome = ordered.publish(TENANT, ACTOR, PLAN, "intent-1", new PublishCommand("dev", List.of(DWD, ODS), null));

        var order = inOrder(candidates);
        order.verify(candidates).publish(eq(TENANT), eq(ACTOR), eq(PLAN), eq(ODS_RELEASE), eq(4), anyString(),
            eq(ModelReleaseProgressService.PUBLISH_REASON));
        order.verify(candidates).retryPublication(eq(TENANT), eq(ACTOR), eq(PLAN), eq(DWD_RELEASE), eq(4), anyString(),
            eq(ModelReleaseProgressService.PUBLISH_REASON));
        assertThat(outcome.published()).extracting(step -> step.candidateId()).containsExactly(ODS_RELEASE, DWD_RELEASE);
        assertThat(outcome.failure()).isNull();
        assertThat(outcome.progress()).isSameAs(allDone);
    }

    @Test
    void stopsAtTheFirstReleaseThatDoesNotPublishAndKeepsWhatWasDone() {
        ModelReleaseProgressService ordered = spy(service);
        ProgressView start = view(
            List.of(row(ODS, DataState.TRIAL_PASSED, ODS_RELEASE), row(DWD, DataState.TRIAL_PASSED, DWD_RELEASE),
                row(ADS, DataState.TRIAL_PASSED, ADS_RELEASE)),
            List.of(
                progress(ODS_RELEASE, DeliveryStatus.QUALITY_PASSED, List.of(WorkspaceAction.PUBLISH), List.of(), ODS),
                progress(DWD_RELEASE, DeliveryStatus.QUALITY_PASSED, List.of(WorkspaceAction.PUBLISH),
                    List.of(new UpstreamRef(ODS, "ods_patent_register")), DWD),
                progress(ADS_RELEASE, DeliveryStatus.QUALITY_PASSED, List.of(WorkspaceAction.PUBLISH),
                    List.of(new UpstreamRef(DWD, "biz_dwd_patent_register")), ADS)));
        ProgressView odsDone = view(
            List.of(row(ODS, DataState.PUBLISHED, ODS_RELEASE), row(DWD, DataState.TRIAL_PASSED, DWD_RELEASE),
                row(ADS, DataState.TRIAL_PASSED, ADS_RELEASE)),
            List.of(
                progress(ODS_RELEASE, DeliveryStatus.PUBLISHED, List.of(), List.of(), ODS),
                progress(DWD_RELEASE, DeliveryStatus.QUALITY_PASSED, List.of(WorkspaceAction.PUBLISH), List.of(), DWD),
                progress(ADS_RELEASE, DeliveryStatus.QUALITY_PASSED, List.of(WorkspaceAction.PUBLISH),
                    List.of(new UpstreamRef(DWD, "biz_dwd_patent_register")), ADS)));
        CommandResult published = result(DeliveryStatus.PUBLISHED);
        doReturn(start, odsDone, odsDone).when(ordered).progress(TENANT, ACTOR, PLAN, "dev", List.of(ODS, DWD, ADS));
        when(candidates.publish(eq(TENANT), eq(ACTOR), eq(PLAN), eq(ODS_RELEASE), eq(4), anyString(), anyString()))
            .thenReturn(published);
        when(candidates.publish(eq(TENANT), eq(ACTOR), eq(PLAN), eq(DWD_RELEASE), eq(4), anyString(), anyString()))
            .thenThrow(new ModelReleaseCandidateException("MODEL_RELEASE_PUBLICATION_COMMIT_CONFLICT", "数据目录登记失败",
                ModelReleaseCandidateException.Kind.CONFLICT));

        var outcome = ordered.publish(TENANT, ACTOR, PLAN, "intent-2", new PublishCommand("dev", List.of(ODS, DWD, ADS), "首发"));

        assertThat(outcome.published()).extracting(step -> step.candidateId()).containsExactly(ODS_RELEASE);
        assertThat(outcome.failure()).isEqualTo("dwd 发布未完成：数据目录登记失败");
        verify(candidates, never()).publish(eq(TENANT), eq(ACTOR), eq(PLAN), eq(ADS_RELEASE), anyInt(), anyString(), anyString());
    }

    @Test
    void refusesWhenNothingIsReadyToPublish() {
        ModelReleaseProgressService ordered = spy(service);
        ProgressView waiting = view(
            List.of(row(ADS, DataState.PUBLISHING, ADS_RELEASE)),
            List.of(progress(ADS_RELEASE, DeliveryStatus.PARTIAL, List.of(WorkspaceAction.RETRY_PUBLICATION),
                List.of(new UpstreamRef(DWD, "biz_dwd_patent_register")), ADS)));
        doReturn(waiting).when(ordered).progress(TENANT, ACTOR, PLAN, "dev", List.of(ADS));

        assertThatThrownBy(() -> ordered.publish(TENANT, ACTOR, PLAN, "intent-3", new PublishCommand("dev", List.of(ADS), null)))
            .isInstanceOf(ModelReleaseCandidateException.class)
            .hasMessageContaining("需先发布上游模型：biz_dwd_patent_register");
        verify(candidates, never()).retryPublication(any(), any(), any(), any(), anyInt(), any(), any());
    }

    private static ProgressView view(List<ModelProgress> rows, List<CandidateProgress> releases) {
        return new ProgressView("dev", "", ModelReleaseProgressService.primary(rows, releases), rows, releases);
    }

    private static CandidateProgress progress(UUID id, DeliveryStatus status, List<WorkspaceAction> actions,
        List<UpstreamRef> waiting, UUID... modelIds) {
        return new CandidateProgress(id, 4, CandidateOrigin.BATCH_WORKBENCH, status, List.of(modelIds), actions, null, false, waiting);
    }

    private static ModelProgress row(UUID model, DataState data, UUID candidate) {
        String name = model.equals(ODS) ? "ods" : model.equals(DWD) ? "dwd" : model.equals(DWS) ? "dws" : "ads";
        return new ModelProgress(model, name, 1, StructureState.READY, data, List.of(), candidate, null);
    }

    private static CommandResult result(DeliveryStatus status) {
        CandidateView candidate = mock(CandidateView.class);
        when(candidate.status()).thenReturn(status);
        return new CommandResult(candidate, false, List.of());
    }

    private static ModelSpecView spec(UUID id, String name, Layer layer, UUID... upstreams) {
        ModelSpecView model = mock(ModelSpecView.class);
        when(model.id()).thenReturn(id);
        when(model.name()).thenReturn(name);
        when(model.revision()).thenReturn(1);
        when(model.layer()).thenReturn(layer);
        when(model.dependsOn()).thenReturn(java.util.Arrays.stream(upstreams).map(up -> new ModelRevisionRef(up, 1)).toList());
        return model;
    }

    private void model(UUID id, String name, Layer layer, UUID... upstreams) {
        ModelSpecView model = spec(id, name, layer, upstreams);
        when(models.get(TENANT, id)).thenReturn(model);
    }

    private void release(UUID id, DeliveryStatus status, List<WorkspaceAction> actions, UUID model) {
        EntryView entry = mock(EntryView.class);
        when(entry.modelSpecId()).thenReturn(model);
        when(entry.revision()).thenReturn(1);
        CandidateView candidate = mock(CandidateView.class);
        when(candidate.id()).thenReturn(id);
        when(candidate.version()).thenReturn(4);
        when(candidate.status()).thenReturn(status);
        when(candidate.entries()).thenReturn(List.of(entry));
        when(candidate.executionTargetKey()).thenReturn("target-1");
        WorkbenchView workspace = mock(WorkbenchView.class);
        when(workspace.candidate()).thenReturn(candidate);
        when(workspace.allowedActions()).thenReturn(actions);
        when(candidates.workspaceForCandidate(TENANT, ACTOR, PLAN, id)).thenReturn(workspace);
    }
}
