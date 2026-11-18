package com.yuzhi.dts.ingestion.service.etl;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.domain.*;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named="DTS_F2_PG_URL",matches=".+")
class AtomicModelRefreshPostgresIT {
 private String url,user,password,schema,target,stage;
 private JdbcTemplate jdbc;
 private IngestionTask task;
 private IngestionExecution execution;
 private ObjectNode binding;
 private AtomicModelRefreshService service;
 private final ObjectMapper json=new ObjectMapper();
 @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;
 @BeforeEach void prepare() throws Exception {
  url=System.getenv("DTS_F2_PG_URL");user=System.getenv("DTS_F2_PG_USER");password=System.getenv("DTS_F2_PG_PASSWORD");
  try(var c=DriverManager.getConnection(url,user,password)){assertThat(c.getCatalog()).startsWith("f2_");}
  schema="qa_refresh_"+UUID.randomUUID().toString().replace("-","");
  jdbc=new JdbcTemplate(new DriverManagerDataSource(url,user,password));jdbc.execute("create schema "+schema);
  jdbc=new JdbcTemplate(new DriverManagerDataSource(url+"?currentSchema="+schema,user,password));
  target=AtomicModelRefreshPlan.quote(schema)+".ods_demo";
  stage=AtomicModelRefreshPlan.quote(schema)+"."+AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(10));
  jdbc.execute("create table "+target+"(id bigint primary key,content varchar(5))");
  jdbc.execute("insert into "+target+" values(1,'old')");
  jdbc.execute("create view "+AtomicModelRefreshPlan.quote(schema)+".stg_demo as select * from "+target);
  jdbc.execute("create table "+stage+"(like "+target+" including defaults including constraints)");
  jdbc.execute("insert into "+stage+" values(2,'new')");
  jdbc.execute("create table ingestion_task_revision(id bigint,task_id bigint,task_snapshot jsonb)");
  jdbc.execute("create table ingestion_execution(id bigint,task_id bigint,task_revision_id bigint,status text default 'running',created_at timestamptz not null default now())");
  binding=json.createObjectNode().put("modelSpecId",UUID.randomUUID().toString()).put("physicalVersion",UUID.randomUUID().toString())
    .put("dataSourceId",UUID.randomUUID().toString()).put("databaseName",jdbc.queryForObject("select current_database()",String.class)).put("schemaName",schema).put("tableName","ods_demo")
    .put("objectId",jdbc.queryForObject("select ?::regclass::oid::bigint",Long.class,target));
  jdbc.execute("comment on table "+stage+" is \'"+AtomicModelRefreshPlan.marker(binding.path("modelSpecId").asText(),binding.path("physicalVersion").asText(),10)+"\'");
  jdbc.update("insert into ingestion_task_revision values(1,1,?::jsonb)",json.writeValueAsString(Map.of("destinationConfig",Map.of("modelTarget",binding))));
  jdbc.update("insert into ingestion_execution(id,task_id,task_revision_id) values(10,1,1)");
  task=new IngestionTask();task.setSyncMode("full_refresh");task.setDestinationConfig(json.createObjectNode().set("modelTarget",binding));
  execution=new IngestionExecution();execution.setId(10L);execution.setRowsRead(1L);execution.setRowsWritten(1L);execution.setRowsFailed(0L);
  var sources=mock(IngestionSourceResolver.class);var metadata=mock(JdbcMetadataService.class);var platform=mock(PlatformInfraClient.class);
  var info=new JdbcMetadataService.JdbcConnectionInfo(url,user,password,"org.postgresql.Driver",null,Map.of());
  when(sources.resolveJdbcInfo(any())).thenReturn(info);
  when(metadata.openConnection(info)).thenAnswer(call->DriverManager.getConnection(url,user,password));
  service=new AtomicModelRefreshService(sources,metadata,platform,jdbc);
 }
 @AfterEach void cleanup(){if(jdbc!=null && schema!=null)jdbc.execute("drop schema "+schema+" cascade");}
 @Test void fileTaskReplacesOnlyItsOwnRowsEvenAfterAnotherTaskWroteTheSameModel() throws Exception {
  for(String table:List.of(target,stage)) jdbc.execute("alter table "+table+" add column _dts_task_id varchar(64), add column _dts_execution_id varchar(128), add column _dts_file_hash varchar(128)");
  jdbc.update("update "+target+" set _dts_task_id='1'");
  jdbc.update("insert into "+target+"(id,content,_dts_task_id) values(3,'other','2')");
  jdbc.update("insert into ingestion_task_revision values(2,2,?::jsonb)",json.writeValueAsString(Map.of("destinationConfig",Map.of("modelTarget",binding))));
  jdbc.update("insert into ingestion_execution(id,task_id,task_revision_id) values(11,2,2)");
  task.setId(1L);
  task.setSourceConfig(json.valueToTree(Map.of("_fileHash","hash-1","_fileLanding",Map.of("landingMode","create_new","loadMode","replace"))));
  execution.setBatchId("batch-10");
  ((ObjectNode)task.getDestinationConfig()).put("targetDataSourceId",binding.path("dataSourceId").asText());
  var fields=binding.putArray("columns");
  fields.addObject().put("name","id").put("dataType","bigint").put("primaryKey",true).put("nullable",false);
  fields.addObject().put("name","content").put("dataType","varchar(5)").put("nullable",true);
  var metadata = new JdbcMetadataService();
  var platform = mock(PlatformInfraClient.class);
  var settings = mock(com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService.class);
  when(settings.getSettings(anyString())).thenReturn(new com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService.SettingsSnapshot(
      Map.of("jobDir",directory.toString(),"dagsDir",directory.toString(),"layerDir","")));
  var security = new com.yuzhi.dts.ingestion.config.InfraSecurityProperties();
  security.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
  security.setKeyVersion("test");
  var crypto = new com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService(security);
  crypto.init();
  var jobs = new AddaxJobService(new com.yuzhi.dts.ingestion.config.AddaxProperties(),settings,json,metadata,
      new AddaxJdbcConfigNormalizer(json),new org.springframework.mock.env.MockEnvironment(),crypto);
  org.springframework.test.util.ReflectionTestUtils.setField(jobs,"managedWriterGuard",new ManagedModelWriterGuard(metadata,new ModelTargetGuard(platform)));
  Map<String,Object> writer=Map.of("jdbcUrl",url,"username",user,"password",password,"table",schema+".ods_demo",
      "modelTarget",json.convertValue(binding,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
  var reader=Map.<String,Object>of("_fileType","csv","path",List.of("/tmp/ods-test.csv"),"_fileColumns",List.of(
      Map.of("safeName","id","type","long"),Map.of("safeName","content","type","string")));
  var result=jobs.createJob("ods_replace","txtfilereader",reader,"postgresqlwriter",writer,null,"full_refresh",null,Map.of("executionId",10));
  jdbc.execute("create table "+AtomicModelRefreshPlan.quote(schema)+".odsxdemo(dummy text)");
  jobs.resolveWriterColumnsIfNeeded(result.jobPath(),task,execution);
  var prep=json.valueToTree(result.jobConfig()).at("/job/content/0/writer/parameter/preSql/0");
  jdbc.execute(prep.asText());
  jdbc.update("insert into "+stage+"(id,content) values(2,'new')");
  service.commit(task,execution);
  assertThat(jdbc.queryForList("select content from "+target+" order by id",String.class)).containsExactly("new","other");
  assertThat(jdbc.queryForMap("select _dts_task_id,_dts_execution_id,_dts_file_hash from "+target+" where content='new'"))
    .containsEntry("_dts_task_id","1").containsEntry("_dts_execution_id","10").containsEntry("_dts_file_hash","hash-1");
 }
 @Test void precheckListsOnlyLiveSourceAndModelWritersForThisTarget() {
  jdbc.execute("create table ingestion_task(id bigint,name text,owner_dept text,destination_config jsonb,status text)");
  jdbc.execute("create table ingestion_schema_snapshot(id bigint,task_id bigint,ods_table text,ods_schema text,schema_fingerprint text,columns_json jsonb,snapshot_version int)");
  UUID source=UUID.fromString(binding.path("dataSourceId").asText());
  jdbc.update("insert into ingestion_task values(1,'original','dept',jsonb_build_object('targetDataSourceId',?::text),'active'),(2,'bound','dept',jsonb_build_object('modelTarget',?::jsonb),'active'),(3,'deleted','dept','{}','deleted')", source.toString(),binding.toString());
  jdbc.update("insert into ingestion_schema_snapshot select id,id,'ods_demo',?,'version','[{\"odsName\":\"id\"}]'::jsonb,1 from ingestion_task",schema);
  var resource=new com.yuzhi.dts.ingestion.web.rest.OdsMaintenanceResource(jdbc,null);
  var writers=resource.sourceMaintainers(new com.yuzhi.dts.ingestion.web.rest.OdsMaintenanceResource.Targets(source,schema,List.of("ods_demo")));
  assertThat(writers).extracting(w -> w.taskName()).containsExactly("original","bound");
  assertThat(writers).extracting(w -> w.sourceManaged()).containsExactly(true,false);
  assertThat(writers.getFirst().columns()).containsExactly("id");
 }
 @Test void scopedReplacementRejectsUnregisteredRowsFromTheSameTaskBeforeStaging() throws Exception {
  jdbc.execute("alter table "+target+" add column _dts_task_id text, add column _dts_execution_id text, add column _dts_batch_id text");
  jdbc.update("update "+target+" set _dts_task_id='1',_dts_batch_id='unregistered'");
  task.setId(1L);
  task.setSourceConfig(json.valueToTree(Map.of("_fileHash","hash-1","_fileLanding",Map.of("landingMode","create_new","loadMode","replace_scope",
      "scopeCode","budget","periodCode","2026","scopeConfirmed",true,"expectedBatchId","old-batch"))));
  execution.setEffectiveConfigChecksum("b".repeat(64));
  assertThatThrownBy(()->service.prepare(task,execution)).hasMessageContaining("FILE_SCOPE_LEGACY_ROWS");
  assertOld();
 }
 @Test void successfulReplacementPreservesOidAndDependentViewAndCanReplay() throws Exception {
  long oid=binding.path("objectId").asLong();
  service.commit(task,execution);service.commit(task,execution);
  assertThat(jdbc.queryForList("select content from "+target,String.class)).containsExactly("new");
  assertThat(jdbc.queryForObject("select ?::regclass::oid::bigint",Long.class,target)).isEqualTo(oid);
  assertThat(jdbc.queryForObject("select content from "+AtomicModelRefreshPlan.quote(schema)+".stg_demo",String.class)).isEqualTo("new");
 }
 @Test void rejectedBatchDoesNotTouchLastValidRows() {
  execution.setRowsRead(2L);execution.setRowsWritten(1L);execution.setRowsFailed(1L);
  assertThatThrownBy(()->service.commit(task,execution)).hasMessageContaining("INCOMPLETE_BATCH");
  assertOld();
 }
 @Test void rowCountMismatchDoesNotReplaceData() {
  execution.setRowsRead(2L);execution.setRowsWritten(2L);
  assertThatThrownBy(()->service.commit(task,execution)).hasMessageContaining("ROW_COUNT_MISMATCH");
  assertOld();
 }
 @Test void insertFailureRollsBackTheDelete() {
  jdbc.execute("insert into "+stage+" values(2,'dup')");execution.setRowsRead(2L);execution.setRowsWritten(2L);
  assertThatThrownBy(()->service.commit(task,execution)).isInstanceOf(SQLException.class);
  assertOld();
 }
 @Test void successfulEmptyBatchClearsOldDataWithoutDroppingTheTable() throws Exception {
  jdbc.execute("delete from "+stage);execution.setRowsRead(0L);execution.setRowsWritten(0L);
  service.commit(task,execution);
  execution.setRowsRead(null);execution.setRowsWritten(null);execution.setRowsFailed(null);
  service.commit(task,execution);
  assertThat(execution.getRowsRead()).isZero();assertThat(execution.getRowsWritten()).isZero();
  assertThat(jdbc.queryForObject("select count(*) from "+target,Long.class)).isZero();
  assertThat(jdbc.queryForObject("select ?::regclass::oid::bigint",Long.class,target)).isEqualTo(binding.path("objectId").asLong());
 }
 @Test void olderBatchCannotOverwriteNewerExecution() {
  jdbc.execute("insert into ingestion_execution(id,task_id,task_revision_id) values(11,1,1)");
  assertThatThrownBy(()->service.commit(task,execution)).hasMessageContaining("SUPERSEDED");
  assertOld();
 }
 @Test void changedPhysicalObjectCannotBeOverwritten() {
  binding.put("objectId",-1);
  assertThatThrownBy(()->service.commit(task,execution)).hasMessageContaining("TARGET_CHANGED");
  assertOld();
 }
 @Test void cancelledExecutionCannotPublishItsStagedData() {
  jdbc.update("update ingestion_execution set status='cancel_requested' where id=10");
  assertThatThrownBy(()->service.commit(task,execution)).hasMessageContaining("EXECUTION_NOT_RUNNING");
  assertOld();
 }
 @Test void aCommittedBatchReplayDoesNotFireTargetWritesTwice() throws Exception {
  jdbc.execute("create table "+AtomicModelRefreshPlan.quote(schema)+".writes(n int)");
  jdbc.execute("create function "+AtomicModelRefreshPlan.quote(schema)+".count_write() returns trigger language plpgsql as $$ begin insert into "+AtomicModelRefreshPlan.quote(schema)+".writes values(1); return new; end $$");
  jdbc.execute("create trigger count_write after insert on "+target+" for each row execute function "+AtomicModelRefreshPlan.quote(schema)+".count_write()");
  service.commit(task,execution);service.commit(task,execution);
  assertThat(jdbc.queryForObject("select count(*) from "+AtomicModelRefreshPlan.quote(schema)+".writes",Long.class)).isEqualTo(1);
 }
 @Test void cleanupRemovesOnlyTheOwnedStageAndIsIdempotent() throws Exception {
  service.commit(task,execution);
  service.cleanup(task,10L);service.cleanup(task,10L);
  assertThat(jdbc.queryForList("select content from "+target,String.class)).containsExactly("new");
  assertThat(jdbc.queryForObject("select to_regclass(?) is null",Boolean.class,stage)).isTrue();
 }
 @Test void unownedStageCannotBePublishedOrCleaned() {
  jdbc.execute("comment on table "+stage+" is 'customer-owned'");
  assertThatThrownBy(()->service.commit(task,execution)).hasMessageContaining("STAGE_COLLISION");
  assertThatThrownBy(()->service.cleanup(task,10L)).hasMessageContaining("STAGE_COLLISION");
  assertOld();
 }
 @Test @SuppressWarnings("unchecked")
 void generatedPreparationRefusesUnownedCollisionAndCanResetItsOwnStage() throws Exception {
  Map<String,Object> parameters=new HashMap<>();parameters.put("connection",List.of(new HashMap<>(Map.of("table",List.of(target)))));
  Map<String,Object> job=Map.of("job",Map.of("content",List.of(Map.of("writer",Map.of("name","postgresqlwriter","parameter",parameters)))));
  Map<String,Object> pins=json.convertValue(binding,Map.class);
  AtomicModelRefreshPlan.configure(job,pins,Map.of("executionId","10"));
  String prepare=((List<String>)parameters.get("preSql")).getFirst();
  jdbc.execute(prepare);
  assertThat(jdbc.queryForObject("select count(*) from "+stage,Long.class)).isZero();
  assertOld();
  jdbc.execute("comment on table "+stage+" is 'customer-owned'");
  assertThatThrownBy(()->jdbc.execute(prepare)).hasMessageContaining("MODEL_REFRESH_STAGE_COLLISION");
  assertOld();
 }
 @Test void preparesTheScratchTableBeforeAddaxInspectsItsMetadata() throws Exception {
  jdbc.execute("drop table "+stage);
  service.prepare(task,execution);
  assertThat(jdbc.queryForObject("select to_regclass(?) is not null",Boolean.class,stage)).isTrue();
  assertThat(jdbc.queryForObject("select count(*) from "+stage,Long.class)).isZero();
  assertOld();
 }
 @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(longs={1,50})
 void replacementAdvancesGeneratedKeysWithoutRecreatingTheTarget(long issued) throws Exception {
  jdbc.execute("alter table "+target+" alter column id add generated by default as identity");
  jdbc.queryForObject("select setval(pg_get_serial_sequence(?,\'id\'),?,true)",Long.class,target,issued);
  service.commit(task,execution);
  jdbc.execute("insert into "+target+"(content) values('more')");
  assertThat(jdbc.queryForObject("select id from "+target+" where content='more'",Long.class)).isGreaterThan(Math.max(2L,issued));
 }
 private void assertOld(){assertThat(jdbc.queryForList("select content from "+target,String.class)).containsExactly("old");}

 @Test void committedBatchCanReplayAfterANewerExecutionWasAdmitted() throws Exception {
  service.commit(task,execution);
  jdbc.execute("insert into ingestion_execution(id,task_id,task_revision_id) values(11,1,1)");
  service.commit(task,execution);
  assertThat(jdbc.queryForList("select content from "+target,String.class)).containsExactly("new");
  assertThat(jdbc.queryForObject("select ?::regclass::oid::bigint",Long.class,target)).isEqualTo(binding.path("objectId").asLong());
 }
 @Test void committedBatchCanBeRecognizedAfterCancellationIntentWonTheMetadataLock() throws Exception {
  service.commit(task,execution);
  jdbc.update("update ingestion_execution set status='cancel_requested' where id=10");
  service.commit(task,execution);
  assertThat(jdbc.queryForList("select content from "+target,String.class)).containsExactly("new");
 }
 @Test void committedBatchRestoresStatisticsWithoutDependingOnAirflowLogs() throws Exception {
  service.commit(task,execution);
  execution.setRowsRead(null);execution.setRowsWritten(null);execution.setRowsFailed(null);
  service.commit(task,execution);
  assertThat(execution.getRowsRead()).isEqualTo(1L);
  assertThat(execution.getRowsWritten()).isEqualTo(1L);
  assertThat(execution.getRowsFailed()).isZero();
  assertThat(jdbc.queryForObject("select content from "+AtomicModelRefreshPlan.quote(schema)+".stg_demo",String.class)).isEqualTo("new");
 }
}
