package com.yuzhi.dts.platform.service.modeling;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelProgressObservationRepository.Root;
import com.yuzhi.dts.platform.service.modeling.ModelCurrentProgressQueryService.Request;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.dao.DataAccessResourceFailureException;
class ModelCurrentProgressQueryServiceTest {
 private final ModelProgressObservationRepository facts=mock(ModelProgressObservationRepository.class);
 private final ModelSpecApplicationService models=mock(ModelSpecApplicationService.class);
 private final com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository moduleFacts=mock(com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.class);
 private final com.yuzhi.dts.platform.config.ModelMaterializationProperties properties=new com.yuzhi.dts.platform.config.ModelMaterializationProperties();
 private final ModelCurrentProgressQueryService service=new ModelCurrentProgressQueryService(facts,models,moduleFacts,properties);
 private final UUID plan=UUID.randomUUID(),ods=UUID.randomUUID(),dwd=UUID.randomUUID(),ads=UUID.randomUUID();
 private static final String TENANT="tenant",HASH="hash";
 @Test void oneBatchReadForFiftyOdsModels() {
  List<Request> requests=new ArrayList<>(); Map<UUID,Root> roots=new LinkedHashMap<>();
  for(int n=0;n<50;n++){UUID id=UUID.randomUUID(); requests.add(request(id)); roots.put(id,root(id,true));}
  when(facts.roots(eq(TENANT),anyList())).thenReturn(roots);
  when(facts.observations(eq(TENANT),eq("dev"),anyList())).thenReturn(Map.of());
  assertThat(service.current(TENANT,"dev",requests)).hasSize(50);
  verify(facts,times(1)).roots(eq(TENANT),anyList());
  verify(facts,times(1)).observations(eq(TENANT),eq("dev"),argThat(ids->ids.size()==50));
  verifyNoInteractions(models);
 }
 @Test void waitingConsumersShareOneAuthorizedGraphReadAndNameTheFailure() {
  when(facts.roots(eq(TENANT),anyList())).thenReturn(Map.of(dwd,root(dwd,false),ads,root(ads,false)));
  var upstream=mock(ModelSpecView.class);
  when(upstream.id()).thenReturn(ods);when(upstream.modelType()).thenReturn(ModelType.SOURCE);
  when(upstream.layer()).thenReturn(Layer.ODS);when(upstream.status()).thenReturn(ModelStatus.DRAFT);
  when(models.listForRelationshipGraph(TENANT,plan,501)).thenReturn(List.of(upstream));
  when(facts.observations(TENANT,"dev",List.of(ods))).thenReturn(Map.of(ods,rejected()));
  var result=service.current(TENANT,"dev",List.of(waiting(dwd),waiting(ads)));
  assertThat(result.values()).allSatisfy(value->{
   assertThat(value.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
   assertThat(value.message()).contains("ods_quality_issue_v2","拒绝 1 行");
   assertThat(value.upstreams().getFirst().taskId()).isEqualTo(48);
  });
  verify(models,times(1)).listForRelationshipGraph(TENANT,plan,501);
  verify(facts,times(1)).observations(TENANT,"dev",List.of(ods));
 }
 @Test void unreadableUpstreamDoesNotLeakTaskOrBecomeNormalWaiting() {
  when(facts.roots(eq(TENANT),anyList())).thenReturn(Map.of(dwd,root(dwd,false)));
  when(models.listForRelationshipGraph(TENANT,plan,501)).thenReturn(List.of());
  when(facts.observations(TENANT,"dev",List.of())).thenReturn(Map.of());
  var result=service.current(TENANT,"dev",List.of(waiting(dwd))).get(dwd);
  assertThat(result.reasonCode()).isEqualTo("MODEL_PROGRESS_READ_FAILED");
  assertThat(result.upstreams()).isEmpty(); assertThat(result.taskId()).isNull();
 }
 @Test void databaseFailureIsExplicitAtTheQueryBoundary() {
  when(facts.roots(eq(TENANT),anyList())).thenThrow(new DataAccessResourceFailureException("test"));
  var result=service.current(TENANT,"dev",List.of(request(ods))).get(ods);
  assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
  assertThat(result.reasonCode()).isEqualTo("MODEL_PROGRESS_READ_FAILED");
 }
 @Test void ingestionHttpFailureIsExplicitRatherThanReusingAnOldSuccess() {
  when(facts.roots(eq(TENANT),anyList())).thenReturn(Map.of(ods,root(ods,true)));
  when(facts.observations(eq(TENANT),eq("dev"),anyList())).thenThrow(new org.springframework.web.client.ResourceAccessException("offline"));
  var result=service.current(TENANT,"dev",List.of(request(ods))).get(ods);
  assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
  assertThat(result.reasonCode()).isEqualTo("MODEL_ODS_SOURCE_UNAVAILABLE");
 }
 @Test void anOfflineIngestionServiceDoesNotChangeAnIndependentModelsState() {
  when(facts.roots(eq(TENANT),anyList())).thenReturn(Map.of(ods,root(ods,true),dwd,root(dwd,false)));
  when(facts.observations(eq(TENANT),eq("dev"),anyList())).thenThrow(new org.springframework.web.client.ResourceAccessException("offline"));
  var result=service.current(TENANT,"dev",List.of(request(ods),request(dwd)));
  assertThat(result.get(ods).reasonCode()).isEqualTo("MODEL_ODS_SOURCE_UNAVAILABLE");
  assertThat(result.get(dwd).reasonCode()).isEqualTo("MODEL_BUILD_REQUIRED");
 }
 @Test void onlineRevisionStillReportsItsOwnSuccessfulRunDuringAnIngestionOutage() {
  var active = Map.of(dwd, new ModelProgressObservationRepository.Deployment(1,"deployed",1,"implementation"));
  when(facts.roots(eq(TENANT),anyList())).thenReturn(Map.of(ods,root(ods,true),
      dwd,new Root(dwd,plan,"consumer","DETAIL","DWD",2,HASH)));
  when(facts.observations(TENANT,"dev",List.of(ods))).thenThrow(new org.springframework.web.client.ResourceAccessException("offline"));
  when(facts.deployments(TENANT,"dev",properties.getExecutionTargetKey(),List.of(dwd))).thenReturn(active);
  var run = mock(ModelModuleFactsContract.Run.class);
  when(run.status()).thenReturn("SUCCEEDED");
  when(run.pipelineRunId()).thenReturn(UUID.randomUUID());
  var runs = new com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns(run,run);
  when(moduleFacts.currentRuns(eq(TENANT),eq("dev"),anyString(),anyList(),eq(active))).thenReturn(Map.of(dwd,runs));
  var result = service.current(TENANT,"dev",List.of(request(ods),new Request(dwd,2,HASH,"dev","NONE","NONE",List.of())));
  assertThat(result.get(ods).reasonCode()).isEqualTo("MODEL_ODS_SOURCE_UNAVAILABLE");
  assertThat(result.get(dwd).state()).isEqualTo(ModelCurrentProgress.State.READY);
  assertThat(result.get(dwd).message()).isEqualTo("最近一次运行已提交并核验");
 }
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.CsvSource({
     "BUILDING,NONE,PROCESSING,MODEL_STRUCTURE_RUNNING",
     "FAILED,NONE,NEEDS_ATTENTION,MODEL_STRUCTURE_FAILED",
     "READY,NONE,NOT_READY,MODEL_BUILD_REQUIRED",
     "READY,FAILED,NEEDS_ATTENTION,MODEL_BUILD_FAILED",
     "NONE,FAILED,NEEDS_ATTENTION,MODEL_BUILD_FAILED",
     "NONE,RUNNING,PROCESSING,MODEL_BUILD_RUNNING"
 })
 void newRevisionReportsItsOwnAttempt(String structure, String runStatus, ModelCurrentProgress.State state, String reason) {
  var active = Map.of(dwd, new ModelProgressObservationRepository.Deployment(1, "deployed", 1, "implementation"));
  when(facts.roots(TENANT, List.of(dwd))).thenReturn(Map.of(dwd, new Root(dwd, plan, "detail", "DETAIL", "DWD", 2, HASH)));
  when(facts.deployments(TENANT, "dev", properties.getExecutionTargetKey(), List.of(dwd))).thenReturn(active);
  if (!"NONE".equals(runStatus)) {
   var run = mock(ModelModuleFactsContract.Run.class);
   when(run.status()).thenReturn(runStatus);
   when(moduleFacts.currentRuns(TENANT, "dev", properties.getExecutionTargetKey(),
       List.of(new ModelModuleFactsContract.ModelRef(dwd, 2, HASH)))).thenReturn(Map.of(dwd,
           new com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns(run, null)));
  }
  var progress = service.current(TENANT, "dev", List.of(new Request(dwd, 2, HASH, "dev", structure, "NONE", List.of()))).get(dwd);
  assertThat(progress.state()).isEqualTo(state);
  assertThat(progress.reasonCode()).isEqualTo(reason);
  assertThat(progress.message()).doesNotContain("r1", "r2");
  verify(moduleFacts, never()).currentRuns(anyString(), anyString(), anyString(), anyList(), anyMap());
 }

 @Test void moreThanFiveHundredOdsSourcesReportsTheQueryLimitOnlyForDependentModels() {
  List<ModelSpecView> sources = new ArrayList<>();
  for (int i = 0; i < 500; i++) {
   var source = mock(ModelSpecView.class);
   when(source.modelType()).thenReturn(ModelType.SOURCE);
   when(source.layer()).thenReturn(Layer.ODS);
   when(source.id()).thenReturn(UUID.randomUUID());
   sources.add(source);
  }
  when(models.listForRelationshipGraph(TENANT, plan, 501)).thenReturn(sources);
  when(facts.roots(eq(TENANT), anyList())).thenReturn(Map.of(ods, root(ods, true), dwd, root(dwd, false), ads, root(ads, false)));
  var result = service.current(TENANT, "dev", List.of(request(ods), waiting(dwd), request(ads)));
  for (var id : List.of(ods, dwd)) {
   assertThat(result.get(id).reasonCode()).isEqualTo("MODEL_ODS_QUERY_LIMIT");
   assertThat(result.get(id).message()).contains("500");
  }
  assertThat(result.get(ads).reasonCode()).isEqualTo("MODEL_BUILD_REQUIRED");
  verify(facts, never()).observations(anyString(), anyString(), anyList());
 }

 @Test void unexpectedFailurePropagatesRatherThanBecomingEmpty() {
  when(facts.roots(eq(TENANT),anyList())).thenThrow(new IllegalStateException("contract"));
  assertThatThrownBy(()->service.current(TENANT,"dev",List.of(request(ods)))).hasMessage("contract");
 }
 @Test void changedRootRevisionCannotBorrowTheOldSuccess() {
  when(facts.roots(eq(TENANT),anyList())).thenReturn(Map.of(ods,new Root(ods,plan,"ods","SOURCE","ODS",2,HASH)));
  when(facts.observations(eq(TENANT),eq("dev"),anyList())).thenReturn(Map.of());
  assertThat(service.current(TENANT,"dev",List.of(request(ods))).get(ods).reasonCode())
   .isEqualTo("MODEL_PROGRESS_VERSION_CHANGED");
 }
 @Test void readWindowIsBoundedBeforeSql() {
  assertThatThrownBy(()->service.current(TENANT,"dev",Collections.nCopies(101,request(ods))))
   .isInstanceOf(ModelSpecException.class);
  verifyNoInteractions(facts,models);
 }
 @Test void aSucceededSchemaBuildIsNotACompletedDataBuild() {
  var build=mock(ModelDeliveryStatusQueryService.ModelingResultView.class);
  when(build.state()).thenReturn("SUCCEEDED");when(build.buildMode()).thenReturn("SCHEMA_ONLY");
  var row=new ModelDeliveryStatusQueryService.WorkbenchSummaryView(dwd,1,HASH,"OK",null,build,"OK",null,List.of());
  var request=ModelCurrentProgressQueryService.workbenchRequest(row);
  assertThat(request.structure()).isEqualTo("READY");
  assertThat(request.data()).isEqualTo("NONE");
 }
 @Test void aFailedLatestAttemptDoesNotBorrowAnOlderCommittedSuccess() {
  var latest=mock(ModelModuleFactsContract.Run.class); when(latest.status()).thenReturn("FAILED");
  var committed=mock(ModelModuleFactsContract.Run.class); when(committed.status()).thenReturn("SUCCEEDED");
  assertThat(ModelCurrentProgressQueryService.runState(new com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns(latest,committed))).isEqualTo("FAILED");
 }
 @Test void aTrialSuccessAndAnUnverifiedSuccessNeverBecomeAProductionCommit() {
  var latest=mock(ModelModuleFactsContract.Run.class); when(latest.status()).thenReturn("SUCCEEDED");
  when(latest.mode()).thenReturn("TRIAL");
  var facts=new com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns(latest,null);
  assertThat(ModelCurrentProgressQueryService.runState(facts)).isEqualTo("TRIAL_SUCCEEDED");
  when(latest.mode()).thenReturn("INITIALIZE");
  assertThat(ModelCurrentProgressQueryService.runState(facts)).isEqualTo("UNVERIFIED");
 }
 @Test void theActualTrialAndCommitStagingStatusesRemainDistinct() {
  var latest=mock(ModelModuleFactsContract.Run.class);
  var facts=new com.yuzhi.dts.platform.repository.modeling.ModelModuleFactsRepository.CurrentRuns(latest,null);
  when(latest.status()).thenReturn("TRIAL_FAILED"); assertThat(ModelCurrentProgressQueryService.runState(facts)).isEqualTo("FAILED");
  when(latest.status()).thenReturn("BUILT"); assertThat(ModelCurrentProgressQueryService.runState(facts)).isEqualTo("RUNNING");
  when(latest.status()).thenReturn("CANCEL_REQUESTED"); assertThat(ModelCurrentProgressQueryService.runState(facts)).isEqualTo("RUNNING");
 }
 private Root root(UUID id,boolean source){return new Root(id,plan,source?"ods_quality_issue_v2":"consumer",
  source?"SOURCE":"DETAIL",source?"ODS":"DWD",1,HASH);}
 private Request request(UUID id){return new Request(id,1,HASH,"dev","READY","SUCCEEDED",List.of());}
 private Request waiting(UUID id){return new Request(id,1,HASH,"dev","READY","WAITING_DATA",List.of("ods_quality_issue_v2"));}
 private ModelOdsIngestionObservation rejected(){return new ModelOdsIngestionObservation(ods,"ods_quality_issue_v2",
  "WAITING_INGESTION",true,false,48L,true,71L,true,true,"full_refresh","failed",10L,9L,1L,true,null);}
}
