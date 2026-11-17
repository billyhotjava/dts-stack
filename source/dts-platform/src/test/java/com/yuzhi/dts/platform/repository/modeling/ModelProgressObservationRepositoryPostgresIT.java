package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.anyList;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.*;
import java.sql.DriverManager;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Real canonical-ledger SQL in an explicitly supplied disposable database. */
@EnabledIfEnvironmentVariable(named="DTS_F2_PG_URL",matches=".+")
class ModelProgressObservationRepositoryPostgresIT {
    private String url,user,password,schema;
    private JdbcTemplate jdbc;
    private ModelProgressObservationRepository repository;
    private final ObjectMapper json=new ObjectMapper();
    private final OdsIngestionEvidenceClient ingestion=mock(OdsIngestionEvidenceClient.class);
    private final List<com.fasterxml.jackson.databind.node.ObjectNode> executions=new ArrayList<>();
    private final UUID model=UUID.randomUUID(),plan=UUID.randomUUID(),candidate=UUID.randomUUID(),
        physical=UUID.randomUUID(),source=UUID.randomUUID();
    private static final String TENANT="progress",CHECKSUM="a".repeat(64);

    @BeforeEach void prepare() throws Exception {
        url=System.getenv("DTS_F2_PG_URL"); user=System.getenv("DTS_F2_PG_USER"); password=System.getenv("DTS_F2_PG_PASSWORD");
        schema="qa_progress_"+UUID.randomUUID().toString().replace("-","");
        try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){
            try(var r=s.executeQuery("select current_database()")){r.next();assertThat(r.getString(1)).startsWith("f2_");}
            s.execute("create schema "+schema);
        }
        jdbc=new JdbcTemplate(new DriverManagerDataSource(url+"?currentSchema="+schema,user,password));
        jdbc.execute("create table modeling_model_spec(id uuid,tenant_id text,plan_id uuid,name text,model_type text,layer text,revision int,current_checksum text,contract_version int,status text,import_reset_id uuid)");
        jdbc.execute("create table modeling_model_implementation(tenant_id text,model_spec_id uuid,model_revision int,model_checksum text,status text,implementation_revision int,current_implementation_checksum text)");
        jdbc.execute("create table modeling_ods_target(id uuid,tenant_id text,model_spec_id uuid,execution_target_key text,data_source_id uuid,database_name text,schema_name text,identifier text,object_id bigint,physical_version uuid,data_state text,updated_at timestamptz,schema_fingerprint text default 'fingerprint')");
        jdbc.execute("create table modeling_model_release_candidate(id uuid,tenant_id text,plan_id uuid,environment text,execution_target_key text,status text)");
        jdbc.execute("create table modeling_model_release_candidate_entry(candidate_id uuid,tenant_id text,plan_id uuid,model_spec_id uuid,revision int,checksum text,implementation_revision int,implementation_checksum text)");
        jdbc.execute("create table modeling_ods_generation_fence(tenant_id text,model_spec_id uuid,suspended boolean)");
        jdbc.execute("create table modeling_ods_ingestion_evidence(id uuid,target_id uuid,physical_version uuid,object_id bigint,execution_id bigint,task_revision_id bigint,effective_checksum text,completed_at timestamptz,rows_written bigint,evidence_checksum text,unique(target_id,physical_version,execution_id))");
        jdbc.update("insert into modeling_model_spec values (?,?,?,'ods_quality_issue_v2','SOURCE','ODS',1,?,2,'ACTIVE',null)",model,TENANT,plan,CHECKSUM);
        jdbc.update("insert into modeling_model_implementation values (?,?,1,?,'ACTIVE',1,?)",TENANT,model,CHECKSUM,CHECKSUM);
        jdbc.update("insert into modeling_ods_target values (?,?,?,'postgres-primary',?,'biadmin','public','ods_quality_issue_v2',123,?,'READY_INGESTED',now(),'fingerprint')",
            UUID.randomUUID(),TENANT,model,source,physical);
        jdbc.update("insert into modeling_model_release_candidate values (?,?,?,'dev','postgres-primary','STRUCTURE_READY')",candidate,TENANT,plan);
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,?,?,?,1,?,1,?)",candidate,TENANT,plan,model,CHECKSUM,CHECKSUM);
        repository=new ModelProgressObservationRepository(jdbc,ingestion);
        when(ingestion.observations(anyList())).thenAnswer(call -> {
            List<OdsIngestionEvidenceClient.ObservationScope> scopes=call.getArgument(0);
            var result=json.createArrayNode();
            for(var scope:scopes) {
                var row=result.addObject().put("scopeId",scope.scopeId().toString());
                var current=executions.stream().filter(e->scope.environment()!=null && scope.environment().equals(e.path("binding").path("environment").asText())).reduce((a,b)->b).orElse(null);
                var physicalBatch=executions.stream().filter(e->scope.physicalTarget()!=null &&
                    java.util.stream.StreamSupport.stream(((Iterable<String>)scope.physicalTarget()::fieldNames).spliterator(),false)
                        .allMatch(key->scope.physicalTarget().get(key).asText().equals(e.path("binding").path(key).asText()))).reduce((a,b)->b).orElse(null);
                row.set("latest",current); row.set("physical",physicalBatch);
                var task=current==null?null:json.createObjectNode().put("id",current.path("task_id").asLong());
                if(task!=null)task.set("binding",current.path("binding"));
                row.set("task",task);
            }
            return result.toString();
        });
    }
    @AfterEach void cleanup() throws Exception {
        if(schema!=null)try(var c=DriverManager.getConnection(url,user,password);var s=c.createStatement()){s.execute("drop schema "+schema+" cascade");}
    }
    @Test void successfulSealedCurrentBatchIsReady() throws Exception {
        execution(1,10,10,0,"success",Map.of());
        var observed=load();
        assertThat(observed.currentStructure()).isTrue();
        assertThat(observed.currentBinding()).isTrue();
        assertThat(observed.currentExecution()).isTrue();
        assertThat(ModelCurrentProgressResolver.ods(observed).state()).isEqualTo(ModelCurrentProgress.State.READY);
    }
    @Test void latestPartialBatchOverridesAnOlderSuccessfulReceipt() throws Exception {
        execution(1,10,10,0,"success",Map.of()); execution(2,10,9,1,"failed",Map.of());
        var result=ModelCurrentProgressResolver.ods(load());
        assertThat(result.state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
        assertThat(result.message()).isEqualTo("字段超长，拒绝 1 行");
        assertThat(result.executionId()).isEqualTo(2);
        assertThat(result.message()).doesNotContain("PRIVATE");
    }
    @Test void successfulEmptyBatchIsDifferentFromNotRun() throws Exception {
        assertThat(ModelCurrentProgressResolver.ods(load()).state()).isEqualTo(ModelCurrentProgress.State.NOT_READY);
        execution(1,0,0,0,"success",Map.of());
        assertThat(ModelCurrentProgressResolver.ods(load()).message()).isEqualTo("接入成功，数据为空");
    }
    @Test void everyPhysicalAndDesignPinMustMatch() throws Exception {
        for(var mismatch:List.of(Map.<String,Object>of("objectId",999L),
            Map.<String,Object>of("physicalVersion",UUID.randomUUID().toString()),
            Map.<String,Object>of("modelRevision",2),Map.<String,Object>of("modelChecksum","old"),
            Map.<String,Object>of("implementationRevision",2),Map.<String,Object>of("implementationChecksum","old"),
            Map.<String,Object>of("dataSourceId",UUID.randomUUID().toString()),Map.<String,Object>of("schemaName","other"),
            Map.<String,Object>of("candidateId",UUID.randomUUID().toString()))) {
            jdbc.update("delete from modeling_ods_ingestion_evidence");
            executions.clear();
            execution(1,10,10,0,"success",mismatch);
            assertThat(load().currentExecution()).as(mismatch.toString()).isFalse();
            assertThat(ModelCurrentProgressResolver.ods(load()).state()).isNotEqualTo(ModelCurrentProgress.State.READY);
        }
    }
    @Test void anotherTenantOrEnvironmentCannotSupplyProof() throws Exception {
        execution(1,10,10,0,"success",Map.of("environment","prod"));
        assertThat(load().executionId()).isNull();
        assertThat(repository.observations("other","dev",List.of(model))).isEmpty();
        assertThat(repository.roots("other",List.of(model))).isEmpty();
    }
    @Test void unsealedOrChecksumMismatchIsNotReady() throws Exception {
        execution(1,10,10,0,"success",Map.of());
        executions.getFirst().put("sealed",false);
        assertThat(ModelCurrentProgressResolver.ods(load()).reasonCode()).isEqualTo("ODS_EXECUTION_UNVERIFIED");
        executions.getFirst().put("sealed",true).put("revision_checksum","old");
        assertThat(ModelCurrentProgressResolver.ods(load()).state()).isEqualTo(ModelCurrentProgress.State.NEEDS_ATTENTION);
    }
    @Test void archivedOrResetModelsDoNotReturnCurrentData() throws Exception {
        execution(1,10,10,0,"success",Map.of());
        jdbc.update("update modeling_model_spec set import_reset_id=?",UUID.randomUUID());
        assertThat(repository.observations(TENANT,"dev",List.of(model))).isEmpty();
        assertThat(repository.roots(TENANT,List.of(model))).isEmpty();
    }
    @Test void changedImplementationInvalidatesTheStructure() throws Exception {
        execution(1,10,10,0,"success",Map.of());
        jdbc.update("update modeling_model_implementation set current_implementation_checksum='new'");
        assertThat(load().currentStructure()).isFalse();
    }
    @Test void newSuccessWaitsForItsOwnReceiptAndCanBeReconciled() throws Exception {
        execution(1,10,10,0,"success",Map.of());
        execution(2,10,10,0,"success",Map.of());
        jdbc.update("delete from modeling_ods_ingestion_evidence where execution_id=2");
        assertThat(ModelCurrentProgressResolver.ods(load()).reasonCode()).isEqualTo("ODS_RECEIPT_PENDING");
        var readiness=new OdsPreparationRepository(jdbc,ingestion);
        assertThat(readiness.unconfirmedIngestion(TENANT,"postgres-primary",List.of(model))).containsExactly(model);
        var evidence=new OdsIngestionEvidenceRepository(jdbc,ingestion);
        assertThat(evidence.next(null).pending()).hasSize(1);
        receipt(2);
        assertThat(readiness.unconfirmedIngestion(TENANT,"postgres-primary",List.of(model))).isEmpty();
        assertThat(evidence.next(null).pending()).isEmpty();
        assertThat(ModelCurrentProgressResolver.ods(load()).state()).isEqualTo(ModelCurrentProgress.State.READY);
    }
    @Test void latestFailureAlsoStopsTheActualReadinessGate() throws Exception {
        execution(1,10,10,0,"success",Map.of());
        execution(2,10,9,1,"failed",Map.of());
        assertThat(new OdsPreparationRepository(jdbc,ingestion).unconfirmedIngestion(TENANT,"postgres-primary",List.of(model))).containsExactly(model);
    }
    @Test void platformProgressDoesNotRequireIngestionPrivateTables() {
        assertThat(jdbc.queryForObject("select count(*) from pg_tables where schemaname=current_schema() and tablename like 'ingestion_%'",Integer.class)).isZero();
        assertThat(repository.observations(TENANT,"dev",List.of(model))).containsKey(model);
    }
    @Test void readinessPollingAdvancesPastAnAlreadyReadyWindowInOneBatch() throws Exception {
        execution(1,10,10,0,"success",Map.of());
        execution(2,10,10,0,"success",Map.of());
        jdbc.update("delete from modeling_ods_ingestion_evidence where execution_id=2");
        for(int n=1;n<=100;n++) jdbc.update("""
            insert into modeling_ods_target values (?,?,?,'postgres-primary',?,'biadmin','public',?,123,?,'READY_CONFIRMED',now(),'fingerprint')
            """,new UUID(0,n),TENANT,UUID.randomUUID(),source,"ready_"+n,UUID.randomUUID());
        var evidence=new OdsIngestionEvidenceRepository(jdbc,ingestion);
        var first=evidence.next(null);
        assertThat(first.pending()).isEmpty(); assertThat(first.cursor()).isEqualTo(new UUID(0,100));
        assertThat(evidence.next(first.cursor()).pending()).extracting(OdsIngestionEvidenceRepository.Pending::model).containsExactly(model);
        verify(ingestion,times(2)).observations(anyList());
    }
    @Test void unavailableIngestionCannotBeTreatedAsReadyByTheAdmissionQuery() throws Exception {
        execution(1,10,10,0,"success",Map.of());
        when(ingestion.observations(anyList())).thenThrow(new org.springframework.web.client.ResourceAccessException("offline"));
        assertThatThrownBy(()->new OdsPreparationRepository(jdbc,ingestion).unconfirmedIngestion(TENANT,"postgres-primary",List.of(model)))
            .isInstanceOf(org.springframework.web.client.ResourceAccessException.class);
    }
    private ModelOdsIngestionObservation load(){return repository.observations(TENANT,"dev",List.of(model)).get(model);}
    private void execution(long id,long read,long written,long rejected,String status,Map<String,Object> overrides) throws Exception {
        Map<String,Object> binding=new LinkedHashMap<>();
        binding.put("schemaVersion",1); binding.put("modelSpecId",model.toString()); binding.put("modelRevision",1);
        binding.put("modelChecksum",CHECKSUM); binding.put("implementationRevision",1);binding.put("implementationChecksum",CHECKSUM);
        binding.put("environment","dev");binding.put("dataSourceId",source.toString());binding.put("databaseName","biadmin");
        binding.put("schemaName","public");binding.put("tableName","ods_quality_issue_v2");binding.put("objectId",123);
        binding.put("physicalVersion",physical.toString()); binding.put("candidateId",candidate.toString()); binding.putAll(overrides);
        var batch=json.createObjectNode().put("id",id).put("task_id",id).put("task_revision_id",id)
            .put("effective_config_checksum",CHECKSUM).put("revision_checksum",CHECKSUM).put("sealed",true)
            .put("sync_mode","full_refresh").put("status",status).put("rows_read",read).put("rows_written",written)
            .put("rows_failed",rejected).put("overflow",rejected>0).put("end_time",java.time.Instant.now().toString());
        batch.set("binding",json.valueToTree(binding));
        executions.add(batch);
        if(status.equals("success") && rejected==0) receipt(id);
    }
    private void receipt(long execution) {
        jdbc.update("insert into modeling_ods_ingestion_evidence select ?,id,physical_version,object_id,?,?,?,now(),10,? from modeling_ods_target",
            UUID.randomUUID(),execution,execution,CHECKSUM,CHECKSUM);
    }
}
