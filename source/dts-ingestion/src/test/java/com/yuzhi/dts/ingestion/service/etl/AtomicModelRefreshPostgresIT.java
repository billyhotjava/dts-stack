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
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
  var properties = new com.yuzhi.dts.ingestion.config.AddaxProperties();
  properties.setJobDir(directory.toString());
  var jobs = new AddaxJobService(properties,settings,json,metadata,
      new AddaxJdbcConfigNormalizer(json),new org.springframework.mock.env.MockEnvironment(),crypto);
  org.springframework.test.util.ReflectionTestUtils.setField(jobs,"managedWriterGuard",new ManagedModelWriterGuard(metadata,new ModelTargetGuard(platform)));
  Map<String,Object> writer=Map.of("jdbcUrl",url,"username",user,"password",password,"table",schema+".ods_demo",
      "modelTarget",json.convertValue(binding,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
  var reader=Map.<String,Object>of("_fileType","csv","path",List.of("/tmp/ods-test.csv"),"_fileColumns",List.of(
      Map.of("safeName","id","type","long"),Map.of("safeName","content","type","string")));
  var result=jobs.createJob("ods_replace","txtfilereader",reader,"postgresqlwriter",writer,null,"full_refresh",null,Map.of("executionId",10));
  var writerColumns = json.valueToTree(result.jobConfig()).at("/job/content/0/writer/parameter/column");
  assertThat(json.convertValue(writerColumns, String[].class)).containsExactly("\"id\"", "\"content\"");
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

 @ParameterizedTest
 @ValueSource(booleans = {false, true})
 void fileBatchUsesTargetIdentityUnlessMapped(boolean mapsId) throws Exception {
  jdbc.execute("alter table " + target + " alter column id add generated by default as identity");
  jdbc.queryForObject("select setval(pg_get_serial_sequence(?, 'id'), 1)", Long.class, target);
  jdbc.execute("alter table " + target + " add column _dts_task_id text, add column _dts_execution_id text");
  jdbc.execute("update " + target + " set _dts_task_id='2'");
  jdbc.execute("drop table " + stage);

  task.setId(1L);
  ObjectNode source = json.createObjectNode().put("_autoId", false);
  source.putObject("_fileLanding").put("loadMode", "replace").put("independentSourceConfirmed", true);
  var fileColumns = source.putArray("_fileColumns");
  if (mapsId) {
   fileColumns.addObject().put("safeName", "id");
  }
  fileColumns.addObject().put("safeName", "content");
  task.setSourceConfig(source);

  service.prepare(task, execution);
  if (mapsId) {
   jdbc.update("insert into " + stage + " (id, content) values (7, 'new')");
  } else {
   jdbc.update("insert into " + stage + " (content) values ('new')");
   assertThat(jdbc.queryForObject("select id from " + stage, Long.class)).isEqualTo(1L);
  }

  service.commit(task, execution);

  assertThat(jdbc.queryForObject("select content from " + target + " where id=1 and _dts_task_id='2'", String.class))
      .isEqualTo("old");
  assertThat(jdbc.queryForMap("select id, content, _dts_execution_id from " + target + " where _dts_task_id='1'"))
      .containsEntry("id", mapsId ? 7L : 2L).containsEntry("content", "new").containsEntry("_dts_execution_id", "10");
 }

 @ParameterizedTest
 @ValueSource(booleans = {false, true})
 void unboundFileBatchUsesNativeTargetIdentityUnlessMapped(boolean mapsId) throws Exception {
  jdbc.execute("alter table " + target + " rename column id to row_id");
  jdbc.execute("alter table " + target + " alter column row_id add generated by default as identity");
  jdbc.queryForObject("select setval(pg_get_serial_sequence(?, 'row_id'), 1)", Long.class, target);
  jdbc.execute("alter table " + target + " add column _dts_task_id text, add column _dts_execution_id text, add column _dts_file_hash text");
  jdbc.execute("update " + target + " set _dts_task_id='2'");
  jdbc.execute("drop table " + stage);

  task.setId(1L);
  task.setDestinationConfig(json.createObjectNode());
  ObjectNode source = json.createObjectNode().put("_autoId", false).put("_fileHash", "hash-1");
  source.putObject("_fileLanding").put("landingMode", "create_new").put("loadMode", "append");
  var fileColumns = source.putArray("_fileColumns");
  if (mapsId) fileColumns.addObject().put("safeName", "ROW_ID");
  fileColumns.addObject().put("safeName", "content");
  task.setSourceConfig(source);
  prepareUnboundFileStage(task, execution);
  if (mapsId) {
   jdbc.update("insert into " + stage + " (row_id, content) values (7, 'new')");
  } else {
   jdbc.update("insert into " + stage + " (content) values ('new')");
   assertThat(jdbc.queryForObject("select row_id from " + stage, Long.class)).isEqualTo(1L);
  }

  service.commit(task, execution);

  assertThat(jdbc.queryForMap("select row_id, content from " + target + " where _dts_task_id='2'"))
      .containsEntry("row_id", 1L).containsEntry("content", "old");
  assertThat(jdbc.queryForMap("select row_id, content, _dts_execution_id from " + target + " where _dts_task_id='1'"))
      .containsEntry("row_id", mapsId ? 7L : 2L).containsEntry("content", "new").containsEntry("_dts_execution_id", "10");
 }

 @Test
 @SuppressWarnings("unchecked")
 void unboundFileBatchPublishesSourceIdAndAllocatesItsOwnPrimaryKey() throws Exception {
  jdbc.execute("alter table " + target + " alter column id add generated by default as identity");
  jdbc.queryForObject("select setval(pg_get_serial_sequence(?, 'id'), 1)", Long.class, target);
  jdbc.execute("alter table " + target + " add column id_2 bigint, add column _dts_task_id text, add column _dts_execution_id text");
  jdbc.execute("update " + target + " set _dts_task_id='2',id_2=703");
  jdbc.execute("drop table " + stage);

  ObjectNode source = json.createObjectNode().put("_autoId", true).put("_fileType", "xlsx").put("path", "/tmp/ods-input.xlsx");
  source.putObject("_fileLanding").put("landingMode", "create_new").put("loadMode", "replace")
      .put("independentSourceConfirmed", true).put("targetTable", schema+".ods_demo");
  var fileColumns = source.putArray("_fileColumns");
  fileColumns.addObject().put("safeName", "id").put("type", "long");
  fileColumns.addObject().put("safeName", "content").put("type", "string");
  task.setId(1L);
  task.setSourceConfig(source);
  task.setDestinationConfig(json.createObjectNode());
  prepareUnboundFileStage(task, execution);

  var properties = new com.yuzhi.dts.ingestion.config.AddaxProperties();
  properties.setJobDir(directory.toString());
  var security = new com.yuzhi.dts.ingestion.config.InfraSecurityProperties();
  security.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
  security.setKeyVersion("test");
  var crypto = new com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService(security);
  crypto.init();
  var jobs = new AddaxJobService(properties, mock(com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService.class),
      json, new JdbcMetadataService(), new AddaxJdbcConfigNormalizer(json), new org.springframework.mock.env.MockEnvironment(), crypto);
  var job = jobs.createJob("file-id", "excelreader", json.convertValue(source, Map.class), "postgresqlwriter",
      Map.of("jdbcUrl", url, "username", user, "password", password, "table", schema+".ods_demo"), null, "full_refresh",
      null, Map.of("executionId", 10L, "fileWriteBinding", json.convertValue(ManagedFileTargetBinding.get(execution), Map.class)));
  var parameters = json.valueToTree(job.jobConfig()).at("/job/content/0/writer/parameter");
  List<String> writerColumns = json.convertValue(parameters.get("column"), List.class);
  jdbc.update("insert into " + stage + " (" + String.join(",", writerColumns) + ") values (?,?)", 9401L, "new");
  service.commit(task, execution);

  assertThat(jdbc.queryForMap("select id,id_2,content from " + target + " where _dts_task_id='2'"))
      .containsEntry("id", 1L).containsEntry("id_2", 703L).containsEntry("content", "old");
  assertThat(jdbc.queryForMap("select id,id_2,content from " + target + " where _dts_task_id='1'"))
      .containsEntry("id", 2L).containsEntry("id_2", 9401L).containsEntry("content", "new");
 }

 @Test
 void firstFileReplacementRequiresSourceConfirmationAndPreservesLegacyRows() throws Exception {
  jdbc.execute("alter table " + target + " alter column id add generated by default as identity");
  jdbc.execute("alter table " + target + " add column _dts_task_id text, add column _dts_execution_id text");
  jdbc.execute("insert into " + target + " (id, content, _dts_task_id, _dts_execution_id) values (3, 'other', '77', '9')");
  jdbc.queryForObject("select setval(pg_get_serial_sequence(?, 'id'), 3)", Long.class, target);
  jdbc.execute("drop table " + stage);

  var newTask = fileReplacementTask(1L, false);
  prepareUnboundFileStage(newTask, execution);
  jdbc.update("insert into " + stage + " (id, content) values (7, 'new')");
  var oldRows = jdbc.queryForList("select * from " + target + " order by id");

  assertThatThrownBy(() -> service.commit(newTask, execution))
      .hasMessageContaining("FILE_TARGET_SOURCE_CONFIRMATION_REQUIRED");
  assertThat(jdbc.queryForList("select * from " + target + " order by id")).isEqualTo(oldRows);
 }

 @Test
 void concurrentFileTasksCannotPublishTheSameBatchTwice() throws Exception {
  jdbc.execute("delete from " + target);
  jdbc.execute("alter table " + target + " alter column id add generated by default as identity");
  jdbc.execute("alter table " + target + " add column _dts_task_id text, add column _dts_execution_id text,"
      + " add column _dts_file_hash text, add column _dts_source_sheet text");
  jdbc.execute("drop table " + stage);
  jdbc.update("insert into ingestion_task_revision values (2, 2, '{}'::jsonb)");
  jdbc.update("insert into ingestion_execution(id, task_id, task_revision_id) values (11, 2, 2)");
  var competingExecution = new IngestionExecution();
  competingExecution.setId(11L);
  competingExecution.setRowsRead(1L);
  competingExecution.setRowsWritten(1L);
  competingExecution.setRowsFailed(0L);
  var firstTask = fileReplacementTask(1L, true);
  var secondTask = fileReplacementTask(2L, true);
  prepareUnboundFileStage(firstTask, execution);
  prepareUnboundFileStage(secondTask, competingExecution);
  String competingStage = AtomicModelRefreshPlan.quote(schema) + "."
      + AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(11L));
  jdbc.update("insert into " + stage + " (id, content) values (100, 'same')");
  jdbc.update("insert into " + competingStage + " (id, content) values (200, 'same')");

  var readyToCommit = new CyclicBarrier(2);
  try (var workers = Executors.newFixedThreadPool(2)) {
   var firstCommit = workers.submit(() -> {
    readyToCommit.await(5, TimeUnit.SECONDS);
    service.commit(firstTask, execution);
    return "1";
   });
   var secondCommit = workers.submit(() -> {
    readyToCommit.await(5, TimeUnit.SECONDS);
    service.commit(secondTask, competingExecution);
    return "2";
   });
   var committedOwners = new ArrayList<String>();
   var rejectedBatches = new ArrayList<Throwable>();
   for (var commit : List.of(firstCommit, secondCommit)) {
    try {
     committedOwners.add(commit.get(15, TimeUnit.SECONDS));
    } catch (ExecutionException failedCommit) {
     rejectedBatches.add(failedCommit.getCause());
    }
   }

   assertThat(committedOwners).hasSize(1);
   assertThat(rejectedBatches).singleElement().satisfies(failure -> assertThat(failure)
       .isInstanceOf(IllegalStateException.class).hasMessageContaining("FILE_BATCH_ALREADY_IMPORTED"));
   assertThat(jdbc.queryForList("select content from " + target, String.class)).containsExactly("same");
   assertThat(jdbc.queryForList("select _dts_task_id from " + target, String.class)).containsExactlyElementsOf(committedOwners);
   assertThat(jdbc.queryForList("select content from " + AtomicModelRefreshPlan.quote(schema) + ".stg_demo", String.class))
       .containsExactly("same");
  }
 }

 private IngestionTask fileReplacementTask(long taskId, boolean independentSourceConfirmed) {
  var fileTask = new IngestionTask();
  fileTask.setId(taskId);
  fileTask.setSyncMode("full_refresh");
  fileTask.setDestinationConfig(json.createObjectNode());
  var source = json.createObjectNode().put("_fileHash", "same-file").put("_sheetName", "Sheet1").put("_autoId", true);
  source.putObject("_fileLanding").put("landingMode", "create_new").put("loadMode", "replace")
      .put("independentSourceConfirmed", independentSourceConfirmed);
  source.putArray("_fileColumns").addObject().put("safeName", "content");
  fileTask.setSourceConfig(source);
  return fileTask;
 }

 private void prepareUnboundFileStage(IngestionTask fileTask, IngestionExecution fileExecution) throws Exception {
  jdbc.execute("alter table ingestion_execution add column if not exists target_tables jsonb");
  try (var connection = DriverManager.getConnection(url, user, password)) {
   ManagedFileTargetBinding.capture(connection, false, fileExecution, binding.path("dataSourceId").asText(), schema, "ods_demo", Map.of());
  }
  jdbc.update("update ingestion_execution set target_tables=?::jsonb where id=?", fileExecution.getTargetTables().toString(), fileExecution.getId());
  service.prepare(fileTask, fileExecution);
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

 @Test void inFlightR1LockSerializesR2ColumnDropThenNextExecutionFollowsR2() throws Exception {
  // Drop view depending on select * so R2 can drop legacy_col on the physical table
  jdbc.execute("drop view "+AtomicModelRefreshPlan.quote(schema)+".stg_demo");
  jdbc.execute("alter table "+target+" add column legacy_col varchar(20)");
  jdbc.execute("alter table "+stage+" add column legacy_col varchar(20)");
  jdbc.update("update "+stage+" set legacy_col='r1-val'");

  var ddlStarted = new java.util.concurrent.CountDownLatch(1);
  var r1LockAcquired = new java.util.concurrent.CountDownLatch(1);
  var releaseR1Lock = new java.util.concurrent.CountDownLatch(1);
  var ddlCompleted = new java.util.concurrent.atomic.AtomicBoolean(false);

  // Hold SHARE ROW EXCLUSIVE lock on target (simulating R1 replace window) while R2 DDL tries DROP COLUMN
  Thread r1Holder = new Thread(() -> {
   try (Connection c1 = DriverManager.getConnection(url, user, password); var st = c1.createStatement()) {
    c1.setAutoCommit(false);
    st.execute("LOCK TABLE " + target + " IN SHARE ROW EXCLUSIVE MODE");
    r1LockAcquired.countDown();
    releaseR1Lock.await(5, java.util.concurrent.TimeUnit.SECONDS);
    c1.rollback();
   } catch (Exception e) {
    throw new RuntimeException(e);
   }
  });
  Thread r2Ddl = new Thread(() -> {
   try (Connection c2 = DriverManager.getConnection(url, user, password); var st = c2.createStatement()) {
    r1LockAcquired.await(5, java.util.concurrent.TimeUnit.SECONDS);
    ddlStarted.countDown();
    st.execute("ALTER TABLE " + target + " DROP COLUMN legacy_col");
    ddlCompleted.set(true);
   } catch (Exception e) {
    throw new RuntimeException(e);
   }
  });
  r1Holder.start();
  r2Ddl.start();
  assertThat(ddlStarted.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
  Thread.sleep(150);
  // R2 DROP COLUMN must wait while R1 holds SHARE ROW EXCLUSIVE
  assertThat(ddlCompleted.get()).isFalse();
  releaseR1Lock.countDown();
  r1Holder.join(5000);
  r2Ddl.join(5000);
  assertThat(ddlCompleted.get()).isTrue();

  // Re-add legacy_col to verify end-to-end R1 commit -> R2 drop column + auto-follow -> R1 frozen cleanup -> R2 commit
  jdbc.execute("alter table "+target+" add column legacy_col varchar(20)");
  service.commit(task, execution);
  assertThat(jdbc.queryForObject("select legacy_col from "+target+" where id=2", String.class)).isEqualTo("r1-val");

  // Now R2 builds: drops legacy_col and advances physicalVersion on task head
  jdbc.execute("alter table "+target+" drop column legacy_col");
  String pv2 = UUID.randomUUID().toString();
  ObjectNode bindingR2 = binding.deepCopy().put("physicalVersion", pv2).put("modelRevision", 2);
  task.setDestinationConfig(json.createObjectNode().set("modelTarget", bindingR2));

  // R1 cleanup uses frozen revision 1 snapshot (pv1), succeeding without STAGE_COLLISION even though task head is pv2
  service.cleanup(task, 10L);
  assertThat(jdbc.queryForObject("select to_regclass(?) is null", Boolean.class, stage)).isTrue();

  // Next execution (11) seals revision 2 (R2) and writes cleanly without legacy_col
  jdbc.update("insert into ingestion_task_revision values(2,1,?::jsonb)",
      json.writeValueAsString(Map.of("destinationConfig", Map.of("modelTarget", bindingR2))));
  jdbc.update("insert into ingestion_execution(id,task_id,task_revision_id) values(11,1,2)");
  var execR2 = new IngestionExecution();
  execR2.setId(11L); execR2.setRowsRead(1L); execR2.setRowsWritten(1L); execR2.setRowsFailed(0L);
  service.prepare(task, execR2);
  String stage11 = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(11));
  jdbc.execute("insert into " + stage11 + "(id,content) values(9,'r2')");
  service.commit(task, execR2);
  service.cleanup(task, 11L);

  assertThat(jdbc.queryForList("select content from " + target, String.class)).containsExactly("r2");
  assertThat(jdbc.queryForObject("select r.task_snapshot#>>'{destinationConfig,modelTarget,physicalVersion}' from ingestion_execution e join ingestion_task_revision r on r.id=e.task_revision_id where e.id=10", String.class))
      .isEqualTo(binding.path("physicalVersion").asText());
  assertThat(jdbc.queryForObject("select r.task_snapshot#>>'{destinationConfig,modelTarget,physicalVersion}' from ingestion_execution e join ingestion_task_revision r on r.id=e.task_revision_id where e.id=11", String.class))
      .isEqualTo(pv2);
 }

 @Test void inFlightR1StagingBeforeR2SchemaChangeHandlesAddAndDropDeterministically() throws Exception {
  jdbc.execute("drop view "+AtomicModelRefreshPlan.quote(schema)+".stg_demo");
  // Case A: R2 adds a nullable column while R1 is still in stage -> R1 still commits via stage column intersection
  jdbc.execute("alter table "+target+" add column added_in_r2 varchar(20)");
  String pv2 = UUID.randomUUID().toString();
  ObjectNode bindingR2 = binding.deepCopy().put("physicalVersion", pv2).put("modelRevision", 2);
  task.setDestinationConfig(json.createObjectNode().set("modelTarget", bindingR2));

  service.commit(task, execution);
  service.cleanup(task, 10L);
  assertThat(jdbc.queryForList("select content from "+target, String.class)).containsExactly("new");
  assertThat(jdbc.queryForObject("select added_in_r2 from "+target+" where id=2", String.class)).isNull();

  // Case B: R2 drops a column that an in-flight execution already staged -> aborts cleanly preserving target rows, frozen cleanup succeeds
  jdbc.execute("alter table "+target+" add column dropped_col varchar(20)");
  jdbc.update("update "+target+" set dropped_col='keep'");
  String stage12 = AtomicModelRefreshPlan.quote(schema) + "." + AtomicModelRefreshPlan.quote(AtomicModelRefreshPlan.stageName(12));
  jdbc.execute("create table " + stage12 + "(id bigint primary key, content varchar(5), dropped_col varchar(20))");
  jdbc.execute("insert into " + stage12 + " values(7,'bad','drop')");
  jdbc.execute("comment on table " + stage12 + " is '" + AtomicModelRefreshPlan.marker(bindingR2.path("modelSpecId").asText(), pv2, 12) + "'");
  jdbc.update("insert into ingestion_task_revision values(2,1,?::jsonb)",
      json.writeValueAsString(Map.of("destinationConfig", Map.of("modelTarget", bindingR2))));
  jdbc.update("insert into ingestion_execution(id,task_id,task_revision_id) values(12,1,2)");
  var exec12 = new IngestionExecution();
  exec12.setId(12L); exec12.setRowsRead(1L); exec12.setRowsWritten(1L); exec12.setRowsFailed(0L);

  // R3 drops dropped_col before exec12 commits
  jdbc.execute("alter table "+target+" drop column dropped_col");
  String pv3 = UUID.randomUUID().toString();
  task.setDestinationConfig(json.createObjectNode().set("modelTarget", bindingR2.deepCopy().put("physicalVersion", pv3).put("modelRevision", 3)));

  assertThatThrownBy(() -> service.commit(task, exec12)).hasMessageContaining("MODEL_INGESTION_TARGET_SCHEMA_CHANGED");
  assertThat(jdbc.queryForList("select content from "+target, String.class)).containsExactly("new");
  service.cleanup(task, 12L);
  assertThat(jdbc.queryForObject("select to_regclass(?) is null", Boolean.class, stage12)).isTrue();
 }
}
