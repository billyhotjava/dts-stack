package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.ingestion.web.rest.OdsObservationResource;
import java.sql.DriverManager;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@EnabledIfEnvironmentVariable(named="DTS_F2_PG_URL",matches=".+")
class OdsObservationPostgresIT {
    private JdbcTemplate jdbc;
    private String schema;
    private OdsObservationResource resource;
    private final ObjectMapper json=new ObjectMapper();
    private final UUID model=UUID.randomUUID(), physical=UUID.randomUUID(),source=UUID.randomUUID();
    @BeforeEach void prepare() throws Exception {
        String url=System.getenv("DTS_F2_PG_URL"),user=System.getenv("DTS_F2_PG_USER"),password=System.getenv("DTS_F2_PG_PASSWORD");
        try(var c=DriverManager.getConnection(url,user,password)) {
            assertThat(c.getCatalog()).startsWith("f2_");
            schema="qa_observation_"+UUID.randomUUID().toString().replace("-","");
            c.createStatement().execute("create schema "+schema);
        }
        jdbc=new JdbcTemplate(new DriverManagerDataSource(url+"?currentSchema="+schema,user,password));
        jdbc.execute("create table ingestion_task(id bigint,status text,destination_config jsonb,last_modified_date timestamptz)");
        jdbc.execute("create table ingestion_task_revision(id bigint,task_id bigint,task_snapshot jsonb,runtime_snapshot bytea,runtime_snapshot_iv bytea,effective_config_checksum text)");
        jdbc.execute("create table ingestion_execution(id bigint,task_id bigint,task_revision_id bigint,status text,rows_read bigint,rows_written bigint,rows_failed bigint,error_message text,end_time timestamptz,effective_config_checksum text)");
        resource=new OdsObservationResource(jdbc,json);
    }
    @AfterEach void cleanup() { if(schema!=null)jdbc.execute("drop schema "+schema+" cascade"); }
    private JsonNode binding(String env) {
        return json.createObjectNode().put("schemaVersion",1).put("modelSpecId",model.toString()).put("modelRevision",1)
            .put("modelChecksum","a".repeat(64)).put("implementationRevision",1).put("implementationChecksum","b".repeat(64))
            .put("environment",env).put("candidateId",UUID.randomUUID().toString()).put("physicalVersion",physical.toString())
            .put("objectId",123).put("dataSourceId",source.toString()).put("databaseName","warehouse").put("schemaName","public")
            .put("tableName","ods_probe").put("password","PRIVATE_PASSWORD");
    }
    private void execution(long id,String env,String status,long read,long written,long rejected) {
        var target=binding(env);
        var snapshot=json.createObjectNode().put("syncMode","full_refresh");
        snapshot.putObject("destinationConfig").set("modelTarget",target);
        jdbc.update("insert into ingestion_task values (?,'active',jsonb_build_object('modelTarget',?::jsonb),now())",id,target.toString());
        jdbc.update("insert into ingestion_task_revision values (?,?,?::jsonb,decode('aa','hex'),decode('bb','hex'),?)",id,id,snapshot.toString(),"a".repeat(64));
        jdbc.update("insert into ingestion_execution values (?,?,?,?,?,?,?, ?,now(),?)",id,id,id,status,read,written,rejected,
            rejected>0?"value too long: PRIVATE_VALUE":null,"a".repeat(64));
    }
    private OdsObservationResource.Scope scope(String env,boolean physicalTarget) {
        var pin=json.createObjectNode();
        var binding=binding(env);
        for(String key:List.of("modelSpecId","physicalVersion","objectId","dataSourceId","databaseName","schemaName","tableName"))pin.set(key,binding.get(key));
        return new OdsObservationResource.Scope(model,model,env,physicalTarget?pin:null);
    }
    private JsonNode observe(String env,boolean physicalTarget) throws Exception {
        return resource.observations(new OdsObservationResource.Request(List.of(scope(env,physicalTarget)))).get(0);
    }
    @Test void newestFailureOverridesSuccessWithoutExposingPrivateSnapshotsOrValues() throws Exception {
        execution(1,"dev","success",10,10,0); execution(2,"dev","failed",10,9,1);
        var result=observe("dev",true);
        assertThat(result.path("latest").path("id").asLong()).isEqualTo(2);
        assertThat(result.path("physical").path("id").asLong()).isEqualTo(2);
        assertThat(result.path("latest").path("overflow").asBoolean()).isTrue();
        assertThat(result.toString()).doesNotContain("PRIVATE", "runtime_snapshot", "error_message", "password");
    }
    @Test void scopeHasAnExplicitEmptyResultAndEnvironmentIsIndependent() throws Exception {
        execution(1,"prod","success",0,0,0);
        var dev=observe("dev",false);
        assertThat(dev.path("task").isNull()).isTrue(); assertThat(dev.path("latest").isNull()).isTrue();
        assertThat(observe("prod",false).path("latest").path("rows_written").asLong()).isZero();
        var missing=new OdsObservationResource.Scope(UUID.randomUUID(),UUID.randomUUID(),"dev",null);
        assertThat(resource.observations(new OdsObservationResource.Request(List.of(scope("prod",false),missing)))).hasSize(2);
    }
    @Test void immutableExecutionBindingIsSeparateFromTheCurrentTaskAndItsGeneration() throws Exception {
        execution(1,"dev","success",0,0,0);
        jdbc.update("update ingestion_task set destination_config=jsonb_set(destination_config,'{modelTarget,modelRevision}','2')");
        execution(2,"dev","failed",1,0,1);
        jdbc.update("update ingestion_task_revision set task_snapshot=jsonb_set(task_snapshot,'{destinationConfig,modelTarget,physicalVersion}',to_jsonb(?::text)) where id=2",UUID.randomUUID().toString());
        var result=observe("dev",true);
        assertThat(result.path("latest").path("id").asLong()).isEqualTo(2);
        assertThat(result.path("physical").path("id").asLong()).isEqualTo(1);
    }
    @Test void unsealedAndChecksumMismatchRemainUnverified() throws Exception {
        execution(1,"dev","success",0,0,0);
        jdbc.update("update ingestion_task_revision set runtime_snapshot=null,effective_config_checksum='old'");
        var result=observe("dev",true).path("latest");
        assertThat(result.path("sealed").asBoolean()).isFalse();
        assertThat(result.path("revision_checksum").asText()).isEqualTo("old");
    }
    @Test void batchWindowAndEveryScopeAreValidated() {
        try(var factory=jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator=factory.getValidator();
            assertThat(validator.validate(new OdsObservationResource.Request(Collections.nCopies(501,scope("dev",false))))).isNotEmpty();
            assertThat(validator.validate(new OdsObservationResource.Request(List.of(new OdsObservationResource.Scope(null,model,"dev",null))))).isNotEmpty();
        }
        assertThatThrownBy(()->resource.observations(new OdsObservationResource.Request(List.of(scope(null,false)))))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }
}
