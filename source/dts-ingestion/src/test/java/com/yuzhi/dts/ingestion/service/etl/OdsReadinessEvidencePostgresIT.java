package com.yuzhi.dts.ingestion.service.etl;
import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.web.rest.OdsReadinessEvidenceResource;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
@EnabledIfEnvironmentVariable(named="DTS_F2_PG_URL",matches=".+")
class OdsReadinessEvidencePostgresIT {
 private String url,user,password,schema;
 private JdbcTemplate jdbc;
 private OdsReadinessEvidenceResource resource;
 private final UUID model=UUID.randomUUID(),version=UUID.randomUUID();
 private final ObjectMapper json=new ObjectMapper();
 @BeforeEach void setup()throws Exception{
  url=System.getenv("DTS_F2_PG_URL");user=System.getenv("DTS_F2_PG_USER");password=System.getenv("DTS_F2_PG_PASSWORD");
  try(var c=DriverManager.getConnection(url,user,password)){assertThat(c.getCatalog()).startsWith("f2_");}
  schema="qa_f2_"+UUID.randomUUID().toString().replace("-","");
  try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){s.execute("create schema "+schema);}
  jdbc=new JdbcTemplate(new DriverManagerDataSource(url+"?currentSchema="+schema,user,password));
  jdbc.execute("create table ingestion_task_revision(id bigint primary key,task_id bigint,effective_config_checksum text,task_snapshot jsonb,runtime_snapshot bytea,runtime_snapshot_iv bytea)");
  jdbc.execute("create table ingestion_execution(id bigint primary key,task_id bigint,task_revision_id bigint,effective_config_checksum text,end_time timestamptz,status text,rows_read bigint,rows_written bigint,rows_failed bigint)");
  String snapshot=json.writeValueAsString(Map.of("destinationConfig",Map.of("modelTarget",Map.of("modelSpecId",model,"physicalVersion",version,"objectId",11L)),"syncMode","full_refresh"));
  jdbc.update("insert into ingestion_task_revision values(1,8,?,?::jsonb,decode('01','hex'),decode('02','hex'))","a".repeat(64),snapshot);
  jdbc.update("insert into ingestion_execution values(1,8,1,?,current_timestamp,'success',0,0,0)","a".repeat(64));
  resource=new OdsReadinessEvidenceResource(jdbc,json);
 }
 @AfterEach void cleanup()throws Exception{
  if(schema!=null)try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){s.execute("drop schema "+schema+" cascade");}
 }
 private OdsReadinessEvidenceResource.Evidence proof(){return resource.latest(new OdsReadinessEvidenceResource.Request(model,version,11L));}
 @Test void validZeroRowExecutionProducesEvidenceForItsSealedPhysicalGeneration(){
  var e=proof();assertThat(e.found()).isTrue();assertThat(e.rowsWritten()).isZero();assertThat(e.executionId()).isEqualTo(1);
  assertThat(e.target().path("physicalVersion").asText()).isEqualTo(version.toString());
 }
 @Test void laterFailedExecutionCannotFallBackToEarlierSuccess(){
  jdbc.update("insert into ingestion_execution values(2,8,1,?,current_timestamp,'failed',10,3,7)","a".repeat(64));
  assertThat(proof().found()).isFalse();
 }
 @Test void latestUntrustedChecksumCannotResurrectAnOlderSuccessfulReceipt(){
  jdbc.update("insert into ingestion_execution values(2,8,1,?,current_timestamp,'success',0,0,0)","b".repeat(64));
  assertThat(proof().found()).isFalse();
 }
 @Test void incrementalOrIncompleteStatisticsDoNotMeanAFullLanding(){
  jdbc.update("update ingestion_task_revision set task_snapshot=jsonb_set(task_snapshot,'{syncMode}','\"incremental\"')");
  assertThat(proof().found()).isFalse();
  jdbc.update("update ingestion_task_revision set task_snapshot=jsonb_set(task_snapshot,'{syncMode}','\"full_refresh\"')");
  jdbc.update("update ingestion_execution set rows_read=2,rows_written=1");
  assertThat(proof().found()).isFalse();
 }
 @Test void anotherOidOrGenerationCannotBorrowTheSameNamedTargetsSuccess(){
  assertThat(resource.latest(new OdsReadinessEvidenceResource.Request(model,UUID.randomUUID(),11L)).found()).isFalse();
  assertThat(resource.latest(new OdsReadinessEvidenceResource.Request(model,version,12L)).found()).isFalse();
 }
}
