package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.yuzhi.dts.platform.repository.modeling.*;
import com.yuzhi.dts.platform.repository.modeling.CandidatePublicationRepository.PublishedModelBinding;
import com.yuzhi.dts.platform.repository.modeling.PlanExecutionDeploymentRepository.Binding;
import com.yuzhi.dts.platform.service.etl.AirflowClient;
import com.yuzhi.dts.platform.service.etl.DbtScopedProjectService;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.CandidateView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.PlanExecutionDeploymentService.DeployRequest;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PlanExecutionDeploymentServiceTest {
    final PlanExecutionDeploymentRepository deployments = mock(PlanExecutionDeploymentRepository.class);
    final ModelReleaseCandidateRepository candidates = mock(ModelReleaseCandidateRepository.class);
    final CandidatePublicationRepository publications = mock(CandidatePublicationRepository.class);
    final ModelSpecApplicationService models = mock(ModelSpecApplicationService.class);
    final ModelSpecPlanWriteAccessPort access = mock(ModelSpecPlanWriteAccessPort.class);
    final ReleaseDutyResolver duties = mock(ReleaseDutyResolver.class);
    final PlanExecutionHealthService health = mock(PlanExecutionHealthService.class);
    final AirflowClient airflow = mock(AirflowClient.class);
    final DbtScopedProjectService projects = mock(DbtScopedProjectService.class);
    final GeneratedModelDependencyPins dependencyPins = mock(GeneratedModelDependencyPins.class);
    final ModelScheduleAutoFollowService scheduleScopes = mock(ModelScheduleAutoFollowService.class);
    final PlanExecutionDeploymentService service = new PlanExecutionDeploymentService(deployments, candidates, publications,
        models, access, duties, health, airflow, projects, dependencyPins, scheduleScopes);
    final UUID plan = UUID.randomUUID(), id = UUID.randomUUID(), release = UUID.randomUUID(), model = UUID.randomUUID(), deploymentId = UUID.randomUUID();
    final CandidateView candidate = mock(CandidateView.class);
    final ModelSpecContract.ModelSpecView visibleModel = mock(ModelSpecContract.ModelSpecView.class);
    final PublishedModelBinding entry = new PublishedModelBinding(model, release, 2, "model.dts.a", "a", "a".repeat(64), "b".repeat(64), UUID.randomUUID());
    @BeforeEach void setup() {
        when(dependencyPins.prepareDeployment(anyString(), any(), anyString(), anyString(), anyList(), anyMap(),
            eq(deployments), eq(projects))).thenAnswer(call -> projects.prepareDeployment(call.getArgument(4), List.of()));
        when(dependencyPins.prepareDeployment(anyString(), any(), anyString(), anyString(), anyList(), anyMap(),
            eq(deployments), eq(projects), anyList())).thenAnswer(call -> projects.prepareDeployment(call.getArgument(4), List.of()));
        when(duties.currentDuties()).thenReturn(Set.of(DeliveryActorRole.RELEASE_OPERATOR));
        when(access.canMaintain("t", plan, "a")).thenReturn(true);
        when(candidates.find("t", id)).thenReturn(Optional.of(candidate));
        when(candidate.tenantId()).thenReturn("t"); when(candidate.planId()).thenReturn(plan); when(candidate.id()).thenReturn(id);
        when(candidate.status()).thenReturn(DeliveryStatus.PUBLISHED); when(candidate.version()).thenReturn(9);
        when(candidate.environment()).thenReturn("prod"); when(candidate.executionTargetKey()).thenReturn("target");
        when(visibleModel.id()).thenReturn(model);
        when(visibleModel.name()).thenReturn("预算汇总");
        when(visibleModel.modelType()).thenReturn(ModelSpecContract.ModelType.SUMMARY);
        when(visibleModel.layer()).thenReturn(ModelSpecContract.Layer.DWS);
        when(models.list("t", plan, null, null, null)).thenReturn(List.of(visibleModel));
        when(publications.loadPublishedScope(candidate)).thenReturn(List.of(entry));
        when(deployments.artifacts(candidate, List.of(entry))).thenReturn(List.of());
        when(projects.prepareDeployment(List.of(), List.of())).thenReturn(new DbtScopedProjectService.ScopedCandidateProject(
            "/frozen/project", "a", "f".repeat(64), List.of()));
        when(deployments.createSnapshot(eq(candidate), eq(List.of(entry)), eq(List.of(release)), eq(deploymentId), eq("a"), any(), eq("f".repeat(64))))
            .thenReturn(new PlanExecutionDeploymentRepository.Deployment(deploymentId, 1, "c".repeat(64), false));
    }
    DeployRequest request() { return new DeployRequest(id, 9, List.of(release), deploymentId); }

    @Test
    void defaultScopeRequiresCurrentConfirmationAndExplicitlyAdoptsChosenTask() {
        var target = new PlanExecutionDeploymentRepository.DeploymentTarget("t", plan, "prod", "target");
        var verified = new PlanExecutionDeploymentRepository.StructureBuildBinding(release, id, model, 2, "a".repeat(64),
            UUID.randomUUID(), 2, "b".repeat(64), "model.dts.a", "a", "c".repeat(64), "d".repeat(64));
        UUID active = UUID.randomUUID();
        var prior = new PlanExecutionDeploymentRepository.PlanningBinding(active, 3, 1, "e".repeat(64), false, true, List.of(model));
        when(deployments.planningBindings(target)).thenReturn(List.of(prior));
        when(deployments.loadVerifiedStructureScope("t", plan, "prod", "target")).thenReturn(List.of(verified));
        var preview = service.planningDefault("t", "a", plan, "prod", "target");
        assertThat(preview.bindingId()).isNull();
        assertThat(preview.eligibleExistingBindings()).singleElement().satisfies(item -> assertThat(item.bindingId()).isEqualTo(active));
        clearInvocations(access, deployments);

        var stale = new PlanExecutionDeploymentService.PlanningDefaultSync("prod", "target", active, 3, "0".repeat(64), deploymentId);
        assertThatThrownBy(() -> service.syncPlanningDefault("t", "a", plan, stale)).isInstanceOfSatisfying(PlanExecutionException.class,
            failure -> assertThat(failure.code()).isEqualTo("MODEL_PLANNING_SYNC_CHANGED"));
        verifyNoInteractions(scheduleScopes);

        var request = new PlanExecutionDeploymentService.PlanningDefaultSync("prod", "target", active, 3, preview.previewChecksum(), deploymentId);
        var deployed = new PlanExecutionDeploymentRepository.Deployment(active, 1, "d".repeat(64), false);
        when(scheduleScopes.syncPlanningScope(eq(target), eq(prior), eq(List.of(PlanExecutionDeploymentRepository.structureEntry(verified))),
            eq("f".repeat(64)), eq("a"), any())).thenReturn(deployed);
        assertThat(service.syncPlanningDefault("t", "a", plan, request)).isEqualTo(deployed);
        verify(access).requireBindingOperation("t", plan, active, "a");
        verify(access).requireOperation("t", List.of(model), "a");
        verify(deployments).recordPlanningSync(eq(target), eq(deploymentId), eq("a"), anyString(), eq(deployed));
        verifyNoInteractions(airflow);
    }

    @Test
    void defaultPreviewAndSyncIncludeElevenTablesAndTwoVerifiedViews() {
        var tables = new ArrayList<PlanExecutionDeploymentRepository.StructureBuildBinding>();
        var views = new ArrayList<PlanExecutionDeploymentRepository.StructureBuildBinding>();
        var visible = new ArrayList<ModelSpecContract.ModelSpecView>();
        for (int i = 0; i < 13; i++) {
            var spec = mock(ModelSpecContract.ModelSpecView.class);
            UUID specId = UUID.randomUUID();
            String name = i == 11 ? "biz_dwd_quality_goal_period" : i == 12 ? "biz_ads_quality_goal_exception" : "output_" + i;
            when(spec.id()).thenReturn(specId);
            when(spec.name()).thenReturn(name);
            visible.add(spec);
            (i < 11 ? tables : views).add(new PlanExecutionDeploymentRepository.StructureBuildBinding(
                UUID.randomUUID(), id, specId, 1, "a".repeat(64), UUID.randomUUID(), 1, "b".repeat(64), "model.quality." + name,
                name, "c".repeat(64), "d".repeat(64)));
        }
        when(models.list("t", plan, null, null, null)).thenReturn(visible);
        when(deployments.loadVerifiedStructureScope("t", plan, "prod", "target")).thenReturn(tables);
        when(deployments.loadVerifiedViewScope("t", plan, "prod", "target")).thenReturn(views);
        var preview = service.planningDefault("t", "a", plan, "prod", "target");
        assertThat(preview.canSync()).isTrue();
        assertThat(preview.models()).hasSize(13).filteredOn(PlanExecutionDeploymentService.PlanningDefaultModel::view)
            .extracting(PlanExecutionDeploymentService.PlanningDefaultModel::name)
            .containsExactlyInAnyOrder("biz_dwd_quality_goal_period", "biz_ads_quality_goal_exception");
        var target = new PlanExecutionDeploymentRepository.DeploymentTarget("t", plan, "prod", "target");
        UUID newId = UUID.randomUUID();
        when(deployments.createSnapshot(eq(target), anyList(), any(), eq("a"), any(), anyString(), isNull()))
            .thenReturn(new PlanExecutionDeploymentRepository.Deployment(newId, 1, "s", false));
        service.syncPlanningDefault("t", "a", plan, new PlanExecutionDeploymentService.PlanningDefaultSync(
            "prod", "target", null, null, preview.previewChecksum(), deploymentId));
        verify(deployments).replaceBindingViews(eq("t"),eq(newId),argThat(members -> members.size() == 2));
        verify(dependencyPins).prepareDeployment(eq("t"), eq(plan), eq("prod"), eq("target"), anyList(),
            argThat(fixed -> fixed.size() == 11), eq(deployments), eq(projects),
            argThat(fixed -> fixed.size() == 2 && fixed.stream().map(PlanningViewMember::targetIdentifier)
                .collect(java.util.stream.Collectors.toSet()).equals(Set.of("biz_dwd_quality_goal_period", "biz_ads_quality_goal_exception"))));
    }

    @Test
    void explicitStructureDeploymentWritesSelectedTableAndStoresSelectedLeafViewSeparately() {
        when(candidate.status()).thenReturn(DeliveryStatus.STRUCTURE_READY);
        UUID viewId = UUID.randomUUID(), viewEntry = UUID.randomUUID();
        var output = new PlanExecutionDeploymentRepository.StructureBuildBinding(release, id, model, 1, "a".repeat(64),
            UUID.randomUUID(), 1, "b".repeat(64), "model.dts.output", "output", "c".repeat(64), "d".repeat(64));
        var leaf = new PlanExecutionDeploymentRepository.StructureBuildBinding(viewEntry, id, viewId, 2, "a".repeat(64),
            UUID.randomUUID(), 2, "b".repeat(64), "model.dts.leaf", "leaf", "c".repeat(64), "d".repeat(64));
        var member = new PlanningViewMember(viewId, "叶子视图", "leaf", 2, leaf.modelChecksum(), 2, leaf.implementationChecksum(),leaf.artifactChecksum());
        var leafSpec = mock(ModelSpecContract.ModelSpecView.class);
        when(leafSpec.id()).thenReturn(viewId);
        when(leafSpec.name()).thenReturn("叶子视图");
        when(models.list("t", plan, null, null, null)).thenReturn(List.of(visibleModel,leafSpec));
        when(deployments.loadVerifiedStructureScope("t", plan, "prod", "target")).thenReturn(List.of(output));
        when(deployments.loadVerifiedViewScope("t", plan, "prod", "target")).thenReturn(List.of(leaf));
        var selection = List.of(release,viewEntry);
        when(deployments.createStructureSnapshot(eq(candidate),eq(List.of(output)),eq(selection),eq(deploymentId),eq("a"),any(),anyString()))
            .thenReturn(new PlanExecutionDeploymentRepository.Deployment(deploymentId,1,"x",false));
        service.deploy("t","a",plan,new DeployRequest(id,9,selection,deploymentId));
        verify(deployments).replaceBindingViews("t", deploymentId, List.of(member));
        verify(dependencyPins).prepareDeployment("t",plan,"prod","target",List.of(),Map.of(model,id),deployments,projects,List.of(member));
        assertThatThrownBy(() -> service.deploy("t","a",plan,new DeployRequest(id,9,List.of(viewEntry),UUID.randomUUID())))
            .isInstanceOfSatisfying(PlanExecutionException.class, ex -> assertThat(ex.code()).isEqualTo("MODEL_PLAN_DEPLOY_SELECTION_REQUIRED"));
    }

    @Test
    void publishedViewIsPinnedAndIncludedInTheReplayKeyButNeverDeployedAsAWrite() {
        UUID viewId = UUID.randomUUID(), viewRelease = UUID.randomUUID();
        var viewSpec = mock(ModelSpecContract.ModelSpecView.class);
        when(viewSpec.id()).thenReturn(viewId);
        when(viewSpec.name()).thenReturn("质量目标");
        when(models.list("t", plan, null, null, null)).thenReturn(List.of(visibleModel,viewSpec));
        var view = new PlanningViewMember(viewId,"质量目标","goal_period",1,"c".repeat(64),2,"d".repeat(64),"e".repeat(64));
        var viewBuild = new PlanExecutionDeploymentRepository.StructureBuildBinding(UUID.randomUUID(),id,viewId,1,view.modelChecksum(),
            UUID.randomUUID(),2,view.implementationChecksum(),"model.dts.goal_period","goal_period",view.artifactChecksum(),"a".repeat(64));
        var published = new PublishedModelBinding(viewId,viewRelease,1,"model.dts.goal_period","goal_period",view.artifactChecksum(),"a".repeat(64));
        var selected = List.of(release,viewRelease);
        when(publications.loadPublishedScope(candidate)).thenReturn(List.of(entry,published));
        when(deployments.publishedViewMembers("t",plan,selected)).thenReturn(List.of(view));
        when(deployments.loadVerifiedViewScope("t",plan,"prod","target")).thenReturn(List.of(viewBuild));
        when(deployments.createSnapshot(eq(candidate),eq(List.of(entry)),eq(selected),eq(deploymentId),eq("a"),any(),anyString()))
            .thenReturn(new PlanExecutionDeploymentRepository.Deployment(deploymentId,1,"x",false));
        var request = new DeployRequest(id,9,selected,deploymentId);
        service.deploy("t","a",plan,request);
        verify(deployments).replaceBindingViews("t",deploymentId,List.of(view));
        verify(deployments).artifacts(candidate,List.of(entry));
        when(deployments.loadVerifiedViewScope("t",plan,"prod","target")).thenReturn(List.of());
        assertThatThrownBy(() -> service.deploy("t","a",plan,request)).isInstanceOf(PlanExecutionException.class);
    }

    @Test
    void defaultTaskRemainsSyncableWhenModelRemovedOrTargetRenamed() {
        var target = new PlanExecutionDeploymentRepository.DeploymentTarget("t", plan, "prod", "target");
        UUID removedId = UUID.randomUUID();
        var verified = new PlanExecutionDeploymentRepository.StructureBuildBinding(release, id, model, 3, "a".repeat(64),
            UUID.randomUUID(), 2, "b".repeat(64), "model.dts.a", "a_v2", "c".repeat(64), "d".repeat(64));
        UUID defaultId = UUID.randomUUID();
        var current = new PlanExecutionDeploymentRepository.PlanningBinding(defaultId, 5, 2, "e".repeat(64), true, true, List.of(model, removedId));
        when(deployments.planningBindings(target)).thenReturn(List.of(current));
        when(deployments.loadVerifiedStructureScope("t", plan, "prod", "target")).thenReturn(List.of(verified));
        when(deployments.bindingModelDescriptors("t", plan, defaultId)).thenReturn(Map.of(
            model, new PlanExecutionDeploymentRepository.BindingModelInfo(model, "预算汇总", "a"),
            removedId, new PlanExecutionDeploymentRepository.BindingModelInfo(removedId, "已删除模型", "old_removed")
        ));

        var preview = service.planningDefault("t", "a", plan, "prod", "target");
        assertThat(preview.canSync()).isTrue();
        assertThat(preview.blockerReason()).isNull();
        assertThat(preview.removedModels()).singleElement().satisfies(removed -> {
            assertThat(removed.modelSpecId()).isEqualTo(removedId);
            assertThat(removed.name()).isEqualTo("已删除模型");
            assertThat(removed.targetIdentifier()).isEqualTo("old_removed");
        });
        assertThat(preview.models()).singleElement().satisfies(item -> {
            assertThat(item.targetIdentifier()).isEqualTo("a_v2");
            assertThat(item.previousTargetIdentifier()).isEqualTo("a");
        });

        var request = new PlanExecutionDeploymentService.PlanningDefaultSync("prod", "target", defaultId, 5, preview.previewChecksum(), deploymentId);
        var pendingModels = List.of(model, removedId);
        when(deployments.pendingResyncMembers("t",plan,defaultId)).thenReturn(Optional.of(pendingModels));
        doThrow(new ModelSpecException("MODEL_OPERATION_SCOPE_DENIED","denied",ModelSpecException.Kind.FORBIDDEN))
            .doNothing().when(access).requireOperation("t",pendingModels,"a");
        assertThatThrownBy(() -> service.syncPlanningDefault("t","a",plan,request)).isInstanceOf(ModelSpecException.class);
        verifyNoInteractions(scheduleScopes);
        var synced = new PlanExecutionDeploymentRepository.Deployment(defaultId, 2, "f".repeat(64), false);
        when(scheduleScopes.syncPlanningScope(eq(target), eq(current), eq(List.of(PlanExecutionDeploymentRepository.structureEntry(verified))),
            eq("f".repeat(64)), eq("a"), any())).thenReturn(synced);
        assertThat(service.syncPlanningDefault("t", "a", plan, request)).isEqualTo(synced);
    }

    @Test
    void defaultPreviewOnlyOffersNonDefaultBindingsWithMatchingMemberRoles() {
        var target = new PlanExecutionDeploymentRepository.DeploymentTarget("t", plan, "prod", "target");
        UUID convertedId = UUID.randomUUID();
        var convertedSpec = mock(ModelSpecContract.ModelSpecView.class);
        when(convertedSpec.id()).thenReturn(convertedId);
        when(convertedSpec.name()).thenReturn("转为视图的旧表");

        var tableBuild = new PlanExecutionDeploymentRepository.StructureBuildBinding(release, id, model, 2, "a".repeat(64),
            UUID.randomUUID(), 2, "b".repeat(64), "model.dts.a", "a", "c".repeat(64), "d".repeat(64));
        var viewBuild = new PlanExecutionDeploymentRepository.StructureBuildBinding(UUID.randomUUID(), id, convertedId, 2, "a".repeat(64),
            UUID.randomUUID(), 2, "b".repeat(64), "model.dts.v", "v", "c".repeat(64), "d".repeat(64));
        when(deployments.loadVerifiedViewScope("t", plan, "prod", "target")).thenReturn(List.of(viewBuild));

        UUID stableId = UUID.randomUUID();
        var stableSpec = mock(ModelSpecContract.ModelSpecView.class);
        when(stableSpec.id()).thenReturn(stableId);
        when(stableSpec.name()).thenReturn("保留的写表");
        when(models.list("t", plan, null, null, null)).thenReturn(List.of(visibleModel, convertedSpec, stableSpec));
        var stableBuild = new PlanExecutionDeploymentRepository.StructureBuildBinding(release, id, stableId, 2, "a".repeat(64),
            UUID.randomUUID(), 2, "b".repeat(64), "model.dts.s", "s", "c".repeat(64), "d".repeat(64));
        when(deployments.loadVerifiedStructureScope("t", plan, "prod", "target")).thenReturn(List.of(tableBuild, stableBuild));

        UUID incompatibleId = UUID.randomUUID();
        UUID compatibleId = UUID.randomUUID();
        var incompatible = new PlanExecutionDeploymentRepository.PlanningBinding(
            incompatibleId, 2, 1, "e".repeat(64), false, true, List.of(model, convertedId), List.of(model, convertedId), "f".repeat(64));
        var compatible = new PlanExecutionDeploymentRepository.PlanningBinding(
            compatibleId, 3, 1, "e".repeat(64), false, true, List.of(model, convertedId), List.of(model), "f".repeat(64));
        var oldViewNowTable = new PlanExecutionDeploymentRepository.PlanningBinding(
            UUID.randomUUID(), 2, 1, "e".repeat(64), false, true, List.of(stableId, model), List.of(stableId), "f".repeat(64));
        when(deployments.planningBindings(target)).thenReturn(List.of(incompatible, compatible, oldViewNowTable));

        var preview = service.planningDefault("t", "a", plan, "prod", "target");
        assertThat(preview.canSync()).isTrue();
        assertThat(preview.eligibleExistingBindings()).singleElement()
            .satisfies(item -> assertThat(item.bindingId()).isEqualTo(compatibleId));
        var staleChoice = new PlanExecutionDeploymentService.PlanningDefaultSync("prod", "target",
            oldViewNowTable.id(), oldViewNowTable.version(), preview.previewChecksum(), deploymentId);
        assertThatThrownBy(() -> service.syncPlanningDefault("t", "a", plan, staleChoice))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure -> assertThat(failure.code()).isEqualTo("MODEL_PLANNING_SYNC_CHANGED"));
        verifyNoInteractions(scheduleScopes);
    }

    @Test
    void defaultPreviewExplainsWhySyncIsBlockedWhenDefaultTaskIsDeploying() {
        var target = new PlanExecutionDeploymentRepository.DeploymentTarget("t", plan, "prod", "target");
        var verified = new PlanExecutionDeploymentRepository.StructureBuildBinding(release, id, model, 2, "a".repeat(64),
            UUID.randomUUID(), 2, "b".repeat(64), "model.dts.a", "a", "c".repeat(64), "d".repeat(64));
        UUID defaultId = UUID.randomUUID();
        var deploying = new PlanExecutionDeploymentRepository.PlanningBinding(defaultId, 1, 1, "e".repeat(64), true, false, List.of(model));
        when(deployments.planningBindings(target)).thenReturn(List.of(deploying));
        when(deployments.loadVerifiedStructureScope("t", plan, "prod", "target")).thenReturn(List.of(verified));

        var preview = service.planningDefault("t", "a", plan, "prod", "target");
        assertThat(preview.canSync()).isFalse();
        assertThat(preview.blockerReason()).contains("部署更新");
    }

    @Test
    void publishedScopeKeepsVisibleModelsWhenHistoricalSourcesAreMissing() {
        UUID retiredOds = UUID.randomUUID();
        UUID retiredRelease = UUID.randomUUID();
        UUID privateModel = UUID.randomUUID();
        UUID privateRelease = UUID.randomUUID();
        UUID activeOds = UUID.randomUUID();
        UUID activeOdsRelease = UUID.randomUUID();
        var source = mock(ModelSpecContract.ModelSpecView.class);
        when(source.id()).thenReturn(activeOds);
        when(source.name()).thenReturn("ODS 来源");
        when(source.modelType()).thenReturn(ModelSpecContract.ModelType.SOURCE);
        when(source.layer()).thenReturn(ModelSpecContract.Layer.ODS);
        when(deployments.publishedTargets("t", plan, Set.of(model))).thenReturn(List.of(id));
        when(publications.loadPublishedScope(candidate)).thenReturn(List.of(
            new PublishedModelBinding(retiredOds, retiredRelease, 1, null, null, null, null, null),
            entry,
            new PublishedModelBinding(privateModel, privateRelease, 1, null, null, null, null, null),
            new PublishedModelBinding(activeOds, activeOdsRelease, 1, null, null, null, null, null)
        ));
        when(models.list("t", plan, null, null, null)).thenReturn(List.of(visibleModel, source));

        assertThat(service.publications("t", "a", plan)).singleElement().satisfies(publication -> {
            assertThat(publication.releaseIds()).containsExactly(release);
            assertThat(publication.models()).containsExactly("预算汇总 · V2");
            assertThat(publication.entries()).containsExactly(new PlanExecutionDeploymentService.PublicationEntry(release, model, 2, "预算汇总"));
        });
        verify(health).requireReadAccess("t", "a", plan);
    }

    @Test
    void cannotDeployAnOdsReleaseFromAHistoricalPublication() {
        when(visibleModel.modelType()).thenReturn(ModelSpecContract.ModelType.SOURCE);
        when(visibleModel.layer()).thenReturn(ModelSpecContract.Layer.ODS);

        assertThatThrownBy(() -> service.deploy("t", "a", plan, request()))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure ->
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT));

        verify(access).requireOperation("t", List.of(model), "a");
        verifyNoInteractions(projects, airflow);
    }

    @Test void deploymentRequiresAnExplicitFrozenSelection() {
        service.deploy("t", "a", plan, request());
        verify(access).requireOperation("t", List.of(model), "a");
        verify(deployments).createSnapshot(eq(candidate), eq(List.of(entry)), eq(List.of(release)), eq(deploymentId), eq("a"), any(), eq("f".repeat(64)));
        verify(projects).retainDeploymentProject("f".repeat(64));
        verifyNoInteractions(airflow);
    }
    @Test void changedReleaseScopeCannotSilentlyDeploy() {
        assertThatThrownBy(() -> service.deploy("t", "a", plan, new DeployRequest(id, 9, List.of(UUID.randomUUID()), deploymentId)))
            .isInstanceOf(PlanExecutionException.class);
        verify(deployments, never()).createSnapshot(any(CandidateView.class), anyList(), anyList(), any(), anyString(), any(), anyString());
    }
    @Test void newPausedDeploymentDoesNotReplaceAnExistingActiveTask() {
        service.deploy("t", "a", plan, request());
        verify(deployments).createSnapshot(eq(candidate), eq(List.of(entry)), eq(List.of(release)), eq(deploymentId), eq("a"), any(), eq("f".repeat(64)));
        verify(deployments, never()).bindings(anyString(), any(), anyBoolean());
        verifyNoInteractions(airflow);
    }
    @Test void repeatedRequestUsesItsFixedTaskAndRechecksAuthorization() {
        var fixed = new PlanExecutionDeploymentRepository.Deployment(deploymentId, 2, "c".repeat(64), true);
        when(deployments.replay("t", plan, deploymentId, "a", List.of(release))).thenReturn(Optional.of(fixed));
        org.assertj.core.api.Assertions.assertThat(service.deploy("t", "a", plan, request())).isSameAs(fixed);
        verify(access).requireBindingOperation("t", plan, deploymentId, "a");
        verifyNoInteractions(publications, projects, airflow);
    }
    @Test void publisherWithoutOperatorDutyCannotDeploy() {
        when(duties.currentDuties()).thenReturn(Set.of());
        assertThatThrownBy(() -> service.deploy("t", "a", plan, request())).isInstanceOf(PlanExecutionException.class);
        verifyNoInteractions(candidates, publications, airflow);
    }
    @Test void enableRequiresVersionAndServerReadyAction() {
        UUID bindingId = UUID.randomUUID();
        var binding = new Binding(bindingId, 3, "prod", "target", "dag", "ACTIVE", false);
        when(deployments.bindings("t", plan, true)).thenReturn(List.of(binding));
        var view = mock(PlanExecutionHealthService.BindingView.class);
        when(view.id()).thenReturn(bindingId); when(view.allowedActions()).thenReturn(List.of("ENABLE"));
        when(health.workspace("t", "a", plan)).thenReturn(new PlanExecutionHealthService.WorkspaceView(plan, "READY", List.of(view)));
        when(airflow.setDagPaused("dag", false)).thenReturn(Optional.of(Map.of("is_paused", false)));
        when(deployments.enable("t", binding, "a")).thenReturn(true);
        assertThatThrownBy(() -> service.enable("t", "a", plan, bindingId, 2)).isInstanceOf(PlanExecutionException.class);
        verifyNoInteractions(airflow);
        service.enable("t", "a", plan, bindingId, 3);
        verify(access).requireBindingOperation("t", plan, bindingId, "a");
        verify(deployments).enable("t", binding, "a");
    }

    @ParameterizedTest
    @EnumSource(value = DeliveryStatus.class, names = {"STRUCTURE_READY", "STRUCTURE_FAILED"})
    void deploysStructureReadyCandidateWithoutFormalPublication(DeliveryStatus status) {
        when(candidate.status()).thenReturn(status);
        when(candidate.origin()).thenReturn(ModelReleaseCandidateContract.CandidateOrigin.STRUCTURE_BUILD);
        when(deployments.publishedTargets("t", plan, Set.of(model))).thenReturn(List.of(id));
        when(deployments.hasVerifiedPartialStructure("t", plan, id, Set.of(model))).thenReturn(true);
        var structureEntry = new PlanExecutionDeploymentRepository.StructureBuildBinding(
            release, id, model, 2, "m".repeat(64), UUID.randomUUID(), 1, "i".repeat(64),
            "model.dts.a", "a", "a".repeat(64), "b".repeat(64)
        );
        when(deployments.loadVerifiedStructureScope("t", plan, "prod", "target")).thenReturn(List.of(structureEntry));
        when(deployments.artifactsForPins(eq("t"), eq(plan), anyList())).thenReturn(List.of());
        when(deployments.createStructureSnapshot(eq(candidate), eq(List.of(structureEntry)), eq(List.of(release)), eq(deploymentId), eq("a"), any(), eq("f".repeat(64))))
            .thenReturn(new PlanExecutionDeploymentRepository.Deployment(deploymentId, 1, "c".repeat(64), false));

        assertThat(service.publications("t", "a", plan)).singleElement()
            .satisfies(publication -> assertThat(publication.releaseIds()).containsExactly(release));
        var deployed = service.deploy("t", "a", plan, request());

        org.assertj.core.api.Assertions.assertThat(deployed.bindingId()).isEqualTo(deploymentId);
        verify(deployments, times(2)).loadVerifiedStructureScope("t", plan, "prod", "target");
        verify(publications, never()).loadPublishedScope(candidate);
        verify(dependencyPins).prepareDeployment("t", plan, "prod", "target", List.of(), Map.of(model, id), deployments, projects, List.of());
        verify(deployments).createStructureSnapshot(eq(candidate), eq(List.of(structureEntry)), eq(List.of(release)), eq(deploymentId), eq("a"), any(), eq("f".repeat(64)));
    }

    @Test
    void partialCandidateWithoutReadableVerifiedChildrenCannotDeploy() {
        when(candidate.status()).thenReturn(DeliveryStatus.STRUCTURE_FAILED);

        assertThatThrownBy(() -> service.deploy("t", "a", plan, request()))
            .isInstanceOfSatisfying(PlanExecutionException.class, failure ->
                assertThat(failure.kind()).isEqualTo(PlanExecutionException.Kind.CONFLICT));

        verify(deployments).hasVerifiedPartialStructure("t", plan, id, Set.of(model));
        verify(deployments, never()).loadVerifiedStructureScope(anyString(), any(), anyString(), anyString());
        verifyNoInteractions(projects, dependencyPins);
    }
}
