package com.yuzhi.dts.ingestion.service;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.*;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.etl.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.util.ReflectionTestUtils;
class ScheduledModelRefreshJobTest {
 private final IngestionExecutionRepository executions=mock(IngestionExecutionRepository.class);
 private final IngestionAccessContractService contracts=mock(IngestionAccessContractService.class);
 private final TargetTableProvisioner targets=mock(TargetTableProvisioner.class);
 private final AtomicModelRefreshService atomic=mock(AtomicModelRefreshService.class);
 private final AddaxJobService jobs=mock(AddaxJobService.class);
 private final IngestionTaskService service=mock(IngestionTaskService.class,CALLS_REAL_METHODS);
 private IngestionTask canonical,runtime;
 private IngestionExecution execution;
 @BeforeEach void setup() {
  canonical=new IngestionTask();canonical.setId(8L);
  runtime=new IngestionTask();runtime.setId(8L);runtime.setName("sealed-runtime");runtime.setSourceType("csv");runtime.setSyncMode("full_refresh");
  var destination=new ObjectMapper().createObjectNode();destination.putObject("modelTarget").put("schemaVersion",1);runtime.setDestinationConfig(destination);
  execution=new IngestionExecution();execution.setId(42L);execution.setTask(canonical);execution.setTaskRevisionId(7L);execution.setStatus("running");
  when(executions.findByIdForUpdate(42L)).thenReturn(Optional.of(execution));
  when(contracts.materializeExecutionTask(canonical,7L)).thenReturn(runtime);
  var manager=mock(org.springframework.transaction.PlatformTransactionManager.class);
  when(manager.getTransaction(any())).thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
  ReflectionTestUtils.setField(service,"txTemplate",new org.springframework.transaction.support.TransactionTemplate(manager));
  ReflectionTestUtils.setField(service,"resourceAdmission",mock(IngestionResourceAdmission.class));
  ReflectionTestUtils.setField(service,"fileExecutionSources",mock(FileExecutionSourceService.class));
  ReflectionTestUtils.setField(service,"executionRepository",executions);
  ReflectionTestUtils.setField(service,"accessContractService",contracts);
  ReflectionTestUtils.setField(service,"targetTableProvisioner",targets);
  ReflectionTestUtils.setField(service,"runtimeArtifacts",mock(IngestionRuntimeArtifactService.class));
  ReflectionTestUtils.setField(service,"atomicModelRefresh",atomic);
  ReflectionTestUtils.setField(service,"addaxJobService",jobs);
 }
 @Test void writerMetadataIsReadOnlyAfterTheSealedTargetAndScratchArePrepared() throws Exception {
  when(jobs.createJobFromTask(eq(runtime),isNull(),isNull(),isNull(),anyMap()))
   .thenReturn(new AddaxJobService.AddaxJobResult("job","/server/job.json",Map.of()));
  when(jobs.toContainerJobPath("/server/job.json")).thenReturn("/opt/addax/jobs/job.json");
  assertThat(service.scheduledModelRefreshJob(42L)).isEqualTo("/opt/addax/jobs/job.json");
  var ordered=inOrder(targets,atomic,jobs);
  ordered.verify(targets).ensureTargetTables(runtime,null,execution);
  ordered.verify(atomic).prepare(runtime,execution);
  ordered.verify(jobs).createJobFromTask(eq(runtime),isNull(),isNull(),isNull(),argThat(context->"42".equals(context.get("executionId"))));
  assertThat(runtime.getName()).isEqualTo("sealed-runtime");
  verify(contracts).materializeExecutionTask(canonical,7L);
 }
 @Test void aTerminalExecutionCannotRegenerateAndOverwriteItsScratch() {
  execution.setStatus("success");
  assertThatThrownBy(()->service.scheduledModelRefreshJob(42L)).hasMessageContaining("EXECUTION_NOT_RUNNING");
  verifyNoInteractions(atomic,targets,jobs);
 }
}
