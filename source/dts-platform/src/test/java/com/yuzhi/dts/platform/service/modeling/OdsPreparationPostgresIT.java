package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.OdsPreparationRepository;
import com.yuzhi.dts.platform.service.etl.DbtTargetConnectionFactory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Real PostgreSQL, bounded to a named test database and a fresh schema per test. */
@EnabledIfEnvironmentVariable(named="DTS_F2_PG_URL",matches=".+")
class OdsPreparationPostgresIT {
    private String url,user,password,schema;
    private final UUID source=UUID.randomUUID(), model=UUID.randomUUID(), candidate=UUID.randomUUID();
    private OdsTargetSchemaInspector schemas;
    private OdsNativeStructureCreator creator;
    private OdsPreparationRepository registry;
    private JdbcTemplate jdbc;
    private Connection open() throws Exception { return DriverManager.getConnection(url,user,password); }
    @BeforeEach void setup() throws Exception {
        url=System.getenv("DTS_F2_PG_URL");user=System.getenv("DTS_F2_PG_USER");password=System.getenv("DTS_F2_PG_PASSWORD");
        try(var c=open();var s=c.createStatement();var r=s.executeQuery("select current_database()")) {
            r.next();assertThat(r.getString(1)).startsWith("f2_");
        }
        schema="qa_f2_"+UUID.randomUUID().toString().replace("-","");
        try(var c=open();var s=c.createStatement()) {
            s.execute("create schema "+schema);s.execute("set search_path to "+schema);
            s.execute("create table modeling_model_spec(id uuid primary key,tenant_id text,model_type text,layer text,status text)");
            s.execute("create table modeling_model_release_candidate(id uuid primary key,tenant_id text,execution_target_key text)");
            var db=DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(c));
            db.setDefaultSchemaName(schema);db.setLiquibaseSchemaName(schema);
            try(var migration=new Liquibase("config/liquibase/changelog/20261102_01_modeling_ods_preparation.xml",
                new ClassLoaderResourceAccessor(),db)) { migration.update(new Contexts(),new LabelExpression()); }
        }
        var ds=new DriverManagerDataSource(url+(url.contains("?")?"&":"?")+"currentSchema="+schema,user,password);
        jdbc=new JdbcTemplate(ds);
        jdbc.execute("""
            alter table modeling_model_spec add column revision int default 1, add column current_checksum text default 'checksum',
              add column import_reset_id uuid, add column name text, add column plan_id uuid
            """);
        jdbc.execute("""
            create table modeling_model_implementation(tenant_id text,model_spec_id uuid,model_revision int,model_checksum text,status text,
              implementation_revision int,current_implementation_checksum text,id uuid,settings_json jsonb)
            """);
        jdbc.execute("create table modeling_warehouse_plan(id uuid,tenant_id text,owner_department_id text)");
        jdbc.execute("""
            create table modeling_dbt_artifact(model_spec_id uuid,revision int,model_checksum text,implementation_revision int,
              node_kind text,artifact_type text,status text,materialization text,dbt_unique_id text,content text)
            """);
        jdbc.execute("create table ingestion_task_revision(id bigint,task_id bigint,task_snapshot jsonb,runtime_snapshot bytea,runtime_snapshot_iv bytea,effective_config_checksum text)");
        jdbc.execute("create table ingestion_execution(id bigint,task_id bigint,task_revision_id bigint,status text,rows_read bigint,rows_written bigint,rows_failed bigint,end_time timestamptz,effective_config_checksum text)");
        jdbc.execute("create table modeling_ods_ingestion_evidence(target_id uuid,physical_version uuid,object_id bigint,execution_id bigint,task_revision_id bigint,effective_checksum text)");
        jdbc.update("insert into modeling_model_spec(id,tenant_id) values (?,'tenant')",model);
        jdbc.update("insert into modeling_model_release_candidate(id) values (?)",candidate);
        registry=new OdsPreparationRepository(jdbc,org.mockito.Mockito.mock(OdsIngestionEvidenceClient.class));
        jdbc.execute("create table modeling_ods_rebuild(id uuid primary key,target_id uuid references modeling_ods_target(id),state text)");
        jdbc.execute("""
            create table modeling_physical_relation_observation(model_spec_id uuid,release_candidate_id uuid,tenant_id text,database_name text,
              schema_name text,identifier text,verified boolean,relation_exists boolean,data_source_id uuid,actual_type text,
              model_revision int,model_checksum text,implementation_revision int,implementation_checksum text)
            """);
        var factory=mock(DbtTargetConnectionFactory.class);
        var runtime=new DbtTargetConnectionFactory.RuntimeTarget(source,"f2_ods_probe",schema,"postgres",url,user,password,"credential-v1");
        when(factory.resolveRuntimeTarget()).thenReturn(runtime);when(factory.open(runtime)).thenAnswer(ignored->open());
        schemas=new OdsTargetSchemaInspector(factory);creator=new OdsNativeStructureCreator(factory,schemas);
    }
    @AfterEach void cleanup() throws Exception {
        if(schema!=null) try(var c=open();var s=c.createStatement()) { s.execute("drop schema "+schema+" cascade"); }
    }
    private List<OdsSchemaDiff.Column> columns() {
        return List.of(new OdsSchemaDiff.Column("id","bigint",false,true,"GENERATED",null),
            new OdsSchemaDiff.Column("name","varchar(40)",true,false,"NONE",null),
            new OdsSchemaDiff.Column("source","text",false,false,"NONE","EXCEL_SOURCE"),
            new OdsSchemaDiff.Column("created_at","timestamp with time zone",false,false,"NONE","CURRENT_TIMESTAMP"));
    }
    private OdsPreparationService.Preparation plan() {
        var observed=schemas.inspect(List.of("ods_probe")).get("ods_probe");
        return new OdsPreparationService.Preparation(model,"贴源表",source,"pg-main","f2_ods_probe",schema,"ods_probe",
            observed.structure().objectId(),observed.fingerprint(),observed.ingestionFingerprint(),"a".repeat(64),false,null,"WAITING_INGESTION",
            OdsSchemaDiff.Action.CREATE,columns(),List.of(),List.of(),List.of(),Instant.now());
    }
    @Test void nativeCreationUsesReviewedIdentityDefaultsAndLeavesDataWaiting() {
        var operation=UUID.randomUUID();var result=creator.create(plan(),operation);
        assertThat(OdsSchemaDiff.plan(columns(),result.structure(),true).action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
        assertThat(creator.createdBy(plan(),operation)).isTrue();
        assertThat(creator.createdBy(plan(),UUID.randomUUID())).isFalse();
        jdbc.update("insert into ods_probe(name) values ('new')");
        var row=jdbc.queryForMap("select id,name,source,created_at from ods_probe");
        assertThat(((Number)row.get("id")).longValue()).isEqualTo(1L);
        assertThat(row.get("source")).isEqualTo("excel");assertThat(row.get("created_at")).isNotNull();
    }
    @Test void legacyFileTechnicalDefaultsAreCompatibleOnlyAfterOwnershipConfirmation() {
        jdbc.execute("""
            create table ods_probe (
                id bigint generated by default as identity primary key,
                _dts_source_system varchar(500) default 'excel',
                _dts_source_table varchar(500) default 'patent_sheet',
                _dts_batch_id varchar(500) default 'batch-1',
                _dts_execution_id varchar(500) default 'execution-1',
                _dts_task_id varchar(500) default 'task-1',
                _dts_source_file varchar(500) default 'patent.xlsx',
                _dts_source_sheet varchar(500) default 'Sheet1',
                _dts_file_hash varchar(500) default 'file-hash-1',
                _dts_import_time timestamp default timezone('Asia/Shanghai',now())
            )
            """);
        jdbc.update("insert into ods_probe default values");
        var before=schemas.inspect(List.of("ods_probe")).get("ods_probe");
        var row=jdbc.queryForMap("select * from ods_probe");
        var expected=new java.util.ArrayList<OdsSchemaDiff.Column>();
        expected.add(new OdsSchemaDiff.Column("id","bigint",false,true,"GENERATED",null));
        for(String name:List.of("_dts_source_system","_dts_source_table","_dts_batch_id","_dts_execution_id",
            "_dts_task_id","_dts_source_file","_dts_source_sheet","_dts_file_hash"))
            expected.add(new OdsSchemaDiff.Column(name,"varchar(500)",true,false,"NONE",null));
        expected.add(new OdsSchemaDiff.Column("_dts_import_time","timestamp",true,false,"NONE","CURRENT_TIMESTAMP"));
        var unowned=OdsSchemaDiff.plan(expected,before.structure(),false);
        assertThat(unowned.action()).isEqualTo(OdsSchemaDiff.Action.BLOCKED);
        assertThat(unowned.blockers()).containsExactly("ODS_TARGET_OWNERSHIP_REQUIRED");
        var adopted=OdsSchemaDiff.plan(expected,before.structure(),true);
        assertThat(adopted.action()).isEqualTo(OdsSchemaDiff.Action.REUSE);
        assertThat(adopted.blockers()).isEmpty();
        assertThat(adopted.changes()).isEmpty();
        var after=schemas.inspect(List.of("ods_probe")).get("ods_probe");
        assertThat(after.structure().objectId()).isEqualTo(before.structure().objectId());
        assertThat(after.fingerprint()).isEqualTo(before.fingerprint());
        assertThat(after.structure().columns()).isEqualTo(before.structure().columns());
        assertThat(jdbc.queryForMap("select * from ods_probe")).isEqualTo(row);
    }
    @Test void businessDefaultsAndTechnicalExpressionsRemainBlocked() {
        jdbc.execute("create table ods_probe (business_name text default 'legacy', _dts_batch_id text default lower('RUN'))");
        var expected=List.of(new OdsSchemaDiff.Column("business_name","text",true,false,"NONE",null),
            new OdsSchemaDiff.Column("_dts_batch_id","text",true,false,"NONE",null));
        var observed=schemas.inspect(List.of("ods_probe")).get("ods_probe");
        var compared=OdsSchemaDiff.plan(expected,observed.structure(),true);
        assertThat(compared.action()).isEqualTo(OdsSchemaDiff.Action.BLOCKED);
        assertThat(compared.blockers()).contains("ODS_COLUMN_DEFAULT_DIFFERENCE:business_name",
            "ODS_COLUMN_DEFAULT_DIFFERENCE:_dts_batch_id");
        assertThat(compared.changes()).isEmpty();
    }
    @Test void sameNameExternalCreationIsNeverReusedAsOurCreation() {
        var preview=plan();jdbc.execute("create table ods_probe(external text)");
        assertThatThrownBy(()->creator.create(preview,UUID.randomUUID())).hasMessageContaining("ODS_SCHEMA_PREVIEW_STALE");
        assertThat(creator.createdBy(plan(),UUID.randomUUID())).isFalse();
        assertThat(schemas.inspect(List.of("ods_probe")).get("ods_probe").structure().columns())
            .extracting(OdsSchemaDiff.Column::name).containsExactly("external");
    }
    @Test void unsupportedDefaultRollsBackTheEntireNewTable() {
        var p=plan();
        var unsafe=new OdsPreparationService.Preparation(p.modelSpecId(),p.modelName(),p.dataSourceId(),p.executionTargetKey(),
            p.databaseName(),p.schemaName(),p.tableName(),p.objectId(),p.fingerprint(),p.ingestionFingerprint(),p.definitionChecksum(),p.managed(),
            p.physicalVersion(),p.dataState(),p.action(),List.of(new OdsSchemaDiff.Column("name","text",true,false,"NONE","arbitrary()")),
            p.actualColumns(),p.changes(),p.blockers(),p.inspectedAt());
        assertThatThrownBy(()->creator.create(unsafe,UUID.randomUUID())).hasMessageContaining("ODS_COLUMN_DEFAULT_UNSUPPORTED");
        assertThat(schemas.inspect(List.of("ods_probe")).get("ods_probe").structure().exists()).isFalse();
    }
    @Test void ownershipIsExclusiveAcrossTenantAndModelAndRetainsItsPhysicalVersion() {
        assertThat(claim("tenant",model,10L,"f1","EXISTING_UNVERIFIED")).isTrue();
        var first=target();
        assertThat(claim("other",model,10L,"f1","READY_CONFIRMED")).isFalse();
        var otherModel=UUID.randomUUID();jdbc.update("insert into modeling_model_spec(id,tenant_id) values (?,'tenant')",otherModel);
        assertThat(claim("tenant",otherModel,10L,"f1","READY_CONFIRMED")).isFalse();
        assertThat(claim("tenant",model,10L,"f2","READY_CONFIRMED")).isTrue();
        assertThat(target().physicalVersion()).isEqualTo(first.physicalVersion());
        assertThat(target().dataState()).isEqualTo("EXISTING_UNVERIFIED");
    }
    @Test void physicalReplacementInvalidatesReadinessAndChangesGeneration() {
        assertThat(claim("tenant",model,10L,"f1","EXISTING_UNVERIFIED")).isTrue();
        var before=target();registry.confirmData(before.id(),"f1","owner");
        assertThat(target().dataState()).isEqualTo("READY_CONFIRMED");
        assertThat(claim("tenant",model,11L,"f2","READY_CONFIRMED")).isTrue();
        assertThat(target().dataState()).isEqualTo("EXISTING_UNVERIFIED");
        assertThat(target().physicalVersion()).isNotEqualTo(before.physicalVersion());
        assertThatThrownBy(()->registry.confirmData(before.id(),"f1","owner")).hasMessageContaining("ODS_DATA_CONFIRMATION_STALE");
    }
    private void deleteModelAndRegistration() {
        jdbc.update("delete from modeling_ods_target where model_spec_id=?",model);
        jdbc.update("delete from modeling_model_spec where id=?",model);
    }

    @Test void deletionFreesNameAndRetainsWarehouseObjectAndRowsForTheSuccessor() {
        jdbc.execute("create table ods_probe(name text)");
        jdbc.update("insert into ods_probe values ('original')");
        var observed=schemas.inspect(List.of("ods_probe")).get("ods_probe");
        long oid=observed.structure().objectId();
        assertThat(claim("tenant",model,oid,observed.ingestionFingerprint(),"READY_INGESTED")).isTrue();
        var old=target();
        deleteModelAndRegistration();
        assertThat(allowed()).isTrue();
        var successor=UUID.randomUUID();
        jdbc.update("insert into modeling_model_spec(id,tenant_id) values (?,'tenant')",successor);
        assertThat(claim("tenant",successor,oid,observed.ingestionFingerprint(),"EXISTING_UNVERIFIED")).isTrue();
        assertThat(target().modelId()).isEqualTo(successor);
        assertThat(target().physicalVersion()).isNotEqualTo(old.physicalVersion());
        assertThat(target().dataState()).isEqualTo("EXISTING_UNVERIFIED");
        assertThat(schemas.inspect(List.of("ods_probe")).get("ods_probe").structure().objectId()).isEqualTo(oid);
        assertThat(jdbc.queryForList("select name from ods_probe",String.class)).containsExactly("original");
    }

    @Test void unchangedPhysicalTableRejectsASecondHandoffBasedOnTheFormerMaintenanceVersion() {
        assertThat(claim("tenant",model,10L,"f1","READY_CONFIRMED")).isTrue();
        var before=target();
        var first=UUID.randomUUID();
        var second=UUID.randomUUID();
        for(var id:List.of(first,second)) jdbc.update("insert into modeling_model_spec(id,tenant_id) values (?,'tenant')",id);
        registry.transfer(before,"tenant",first,"pg-main","f1","reviewer","EXISTING_UNVERIFIED");
        assertThatThrownBy(()->registry.transfer(before,"tenant",second,"pg-main","f1","other","EXISTING_UNVERIFIED"))
                .hasMessageContaining("ODS_MAINTAINER_PREVIEW_STALE");
        assertThat(target().objectId()).isEqualTo(before.objectId());
        assertThat(target().modelId()).isEqualTo(first);
        assertThat(target().physicalVersion()).isNotEqualTo(before.physicalVersion());
    }

    @Test void handoffAllowsOnlyReviewedSourceTasksToWriteTheSamePhysicalVersion() throws Exception {
        assertThat(claim("tenant",model,10L,"f1","EXISTING_UNVERIFIED")).isTrue();
        var preparation = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode()
                .put("effectiveVersion",target().physicalVersion().toString()).put("dataSourceId",source.toString())
                .put("databaseName","f2_ods_probe").put("schemaName",schema).put("tableName","ods_probe");
        preparation.putArray("existingSourceTaskIds").add("69");
        registry.approve("tenant",candidate,model,"a".repeat(64),"b".repeat(64),"REUSE",10L,preparation.toString(),"user");
        var approved=registry.approvals("tenant",candidate).getFirst();
        registry.begin(approved.id(),approved.fingerprint());
        registry.complete(approved.id(),"a".repeat(64));
        var table=new OdsManagedTargetPolicy.Target("f2_ods_probe",schema,"ods_probe");
        var permitted=new OdsManagedTargetPolicy.Request(source,List.of(table),69L);
        var decision=policy().inspect(permitted);
        assertThat(decision.category()).isEqualTo(OdsManagedTargetPolicy.CATEGORY_INGESTION_ALLOWED);
        assertThat(decision.ingestionAllowed()).isTrue();
        assertThat(decision.structureMutationAllowed()).isTrue();
        assertThat(decision.compatibleWriteObjectId()).isNull();
    }

    @Test void downstreamReuseIsStoredWithItsCandidateAndBecomesStaleOnColumnChanges() throws Exception {
        jdbc.execute("create table modeling_model_release_candidate_entry(tenant_id text,candidate_id uuid,model_spec_id uuid)");
        try(var connection=open(); var stmt=connection.createStatement()) {
            stmt.execute("set search_path to "+schema);
            var db=DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            db.setDefaultSchemaName(schema);db.setLiquibaseSchemaName(schema);
            try(var migration=new Liquibase("config/liquibase/changelog/20261118_04_reviewed_downstream_table.xml",
                    new ClassLoaderResourceAccessor(),db)) { migration.update(new Contexts(),new LabelExpression()); }
        }
        jdbc.update("insert into modeling_model_release_candidate_entry(tenant_id,candidate_id,model_spec_id) values('tenant',?,?)",candidate,model);
        jdbc.execute("create table dwd_probe(id bigint primary key, name text)");
        jdbc.update("insert into dwd_probe values(1,'original')");
        var observed=schemas.inspect(List.of("dwd_probe")).get("dwd_probe");
        var reviewed=new ReviewedDownstreamTable(source,observed.database(),schema,"dwd_probe",observed.structure().objectId(),
                observed.columnSignature(),observed.fingerprint());
        var store=new ReviewedDownstreamTableRepository(jdbc);
        store.confirm("tenant",candidate,model,reviewed);
        assertThat(store.confirmed("tenant",candidate)).containsEntry(model,reviewed);
        assertThat(store.confirmed("other",candidate)).isEmpty();
        assertThat(reviewed.matches(observed)).isTrue();
        jdbc.execute("alter table dwd_probe alter column name set not null");
        assertThat(reviewed.matches(schemas.inspect(List.of("dwd_probe")).get("dwd_probe"))).isFalse();
        assertThat(jdbc.queryForObject("select name from dwd_probe",String.class)).isEqualTo("original");
    }

    @Test void reviewedReplacementBacksUpCommittedRowsAndKeepsOid() {
        jdbc.execute("create table ods_probe(name varchar(40), legacy text)");
        jdbc.update("insert into ods_probe values ('one','history')");
        var before=schemas.inspect(List.of("ods_probe")).get("ods_probe");
        jdbc.update("insert into ods_probe values ('two','latest')");
        var expected=List.of(new OdsSchemaDiff.Column("name","varchar(4)",true,false,"NONE",null));
        var approval=UUID.randomUUID();
        var after=schemas.migrate("ods_probe",expected,before.fingerprint(),approval);
        assertThat(after.structure().objectId()).isEqualTo(before.structure().objectId());
        assertThat(after.structure().columns()).extracting(OdsSchemaDiff.Column::name).containsExactly("name");
        assertThat(jdbc.queryForList("select name from ods_probe order by name",String.class)).containsExactly("one","two");
        String backup="_dts_ods_backup_"+approval.toString().replace("-","");
        assertThat(jdbc.queryForList("select legacy from "+backup+" order by name",String.class)).containsExactly("history","latest");
    }

    @Test void lockContentionDoesNotLeaveABackupOrChangeTheTable() throws Exception {
        jdbc.execute("create table ods_probe(name varchar(40), legacy text)");
        var before=schemas.inspect(List.of("ods_probe")).get("ods_probe");
        var expected=List.of(new OdsSchemaDiff.Column("name","varchar(4)",true,false,"NONE",null));
        org.springframework.test.util.ReflectionTestUtils.setField(schemas,"lockTimeoutMs",100);
        try(var writer=open(); var sql=writer.createStatement()) {
            writer.setAutoCommit(false);
            sql.execute("insert into "+schema+".ods_probe values ('one','concurrent')");
            assertThatThrownBy(()->schemas.migrate("ods_probe",expected,before.fingerprint(),UUID.randomUUID()))
                    .isInstanceOfSatisfying(OdsPreparationFailure.class,failure->assertThat(failure.code()).isEqualTo("ODS_TARGET_BUSY"));
            writer.commit();
        }
        assertThat(schemas.inspect(List.of("ods_probe")).get("ods_probe").fingerprint()).isEqualTo(before.fingerprint());
        assertThat(jdbc.queryForObject("select legacy from ods_probe",String.class)).isEqualTo("concurrent");
    }

    @Test void failedNarrowingRestoresOriginalColumnsAndTheLatestCommittedRows() {
        jdbc.execute("create table ods_probe(name varchar(40), legacy text)");
        var before=schemas.inspect(List.of("ods_probe")).get("ods_probe");
        jdbc.update("insert into ods_probe values ('too long','just committed')");
        var expected=List.of(new OdsSchemaDiff.Column("name","varchar(4)",true,false,"NONE",null));
        var approval=UUID.randomUUID();
        assertThatThrownBy(()->schemas.migrate("ods_probe",expected,before.fingerprint(),approval)).isInstanceOf(OdsPreparationFailure.class);
        assertThat(schemas.inspect(List.of("ods_probe")).get("ods_probe").fingerprint()).isEqualTo(before.fingerprint());
        assertThat(jdbc.queryForObject("select legacy from ods_probe",String.class)).isEqualTo("just committed");
        assertThat(jdbc.queryForObject("select to_regclass(?) is null",Boolean.class,"_dts_ods_backup_"+approval.toString().replace("-",""))).isTrue();
    }

    @Test void aDeletedModelsTableUnderRebuildIsNotTakenOver() {
        jdbc.update("update modeling_model_spec set tenant_id='tenant',status='ARCHIVED' where id=?",model);
        assertThat(claim("tenant",model,10L,"f1","READY_INGESTED")).isTrue();
        var successor=UUID.randomUUID();jdbc.update("insert into modeling_model_spec(id,tenant_id) values (?,'tenant')",successor);
        jdbc.update("insert into modeling_ods_rebuild(id,target_id,state) values (?,?,'ACTIVE')",UUID.randomUUID(),target().id());
        assertThat(claim("tenant",successor,10L,"f1","EXISTING_UNVERIFIED")).isFalse();
        assertThat(target().modelId()).isEqualTo(model);
    }
    @Test void liveOwnerKeepsTheNameEvenWhenItsTableIsGone() {
        jdbc.update("update modeling_model_spec set tenant_id='tenant',status='PUBLISHED' where id=?",model);
        assertThat(claim("tenant",model,10L,"f1","READY_INGESTED")).isTrue();
        var successor=UUID.randomUUID();jdbc.update("insert into modeling_model_spec(id,tenant_id) values (?,'tenant')",successor);
        assertThat(target().holding("tenant",successor,"pg-main",null)).isEqualTo(OdsPreparationRepository.Holding.OTHER);
        assertThat(claim("tenant",successor,null,"f0","WAITING_INGESTION")).isFalse();
    }
    @Test void initialCreationKeepsReservedPhysicalGenerationAndWaitsForIngestion() {
        assertThat(claim("tenant",model,null,"f0","WAITING_INGESTION")).isTrue();
        var before=target();
        assertThat(claim("tenant",model,11L,"f1","EXISTING_UNVERIFIED")).isTrue();
        assertThat(target().physicalVersion()).isEqualTo(before.physicalVersion());
        assertThat(target().dataState()).isEqualTo("WAITING_INGESTION");
    }
    @Test void approvalIsIdempotentButCannotOverwriteAnExecutingPreparation() {
        approve();approve();
        var a=registry.approvals("tenant",candidate).getFirst();
        assertThat(registry.begin(a.id(),"wrong")).isFalse();
        assertThat(registry.begin(a.id(),"a".repeat(64))).isTrue();
        assertThat(registry.begin(a.id(),"a".repeat(64))).isFalse();
        assertThatThrownBy(this::approve).hasMessageContaining("ODS_PREPARATION_BUSY");
        registry.fail(a.id(),"TEST_RETRY");
        assertThat(registry.begin(a.id(),"a".repeat(64))).isTrue();
        registry.complete(a.id(),"b".repeat(64));
        var complete=registry.approvals("tenant",candidate).getFirst();
        assertThat(complete.state()).isEqualTo("SUCCEEDED");assertThat(complete.resultFingerprint()).isEqualTo("b".repeat(64));
        assertThat(registry.approvals("other",candidate)).isEmpty();
    }
    @Test void policyAllowsOdsTargetsAndBlocksDerivedModelTargets() {
        assertThat(claim("tenant",model,10L,"f1","READY_CONFIRMED")).isTrue();
        var odsTarget=new OdsManagedTargetPolicy.Target("f2_ods_probe",schema,"ods_probe");
        var odsDecision=policy().inspect(new OdsManagedTargetPolicy.Request(source,List.of(odsTarget)));
        assertThat(odsDecision.category()).isEqualTo(OdsManagedTargetPolicy.CATEGORY_INGESTION_ALLOWED);
        assertThat(odsDecision.ingestionAllowed()).isTrue();
        assertThat(odsDecision.structureMutationAllowed()).isTrue();

        jdbc.update("update modeling_model_spec set tenant_id='tenant',model_type='FACT',layer='DWD',status='PUBLISHED' where id=?",model);
        jdbc.update("update modeling_model_release_candidate set tenant_id='tenant',execution_target_key='pg-main' where id=?",candidate);
        jdbc.update("insert into modeling_physical_relation_observation values (?,?,'tenant','f2_ods_probe',?,'dwd_orders',true,true)",model,candidate,schema);
        var dwdTarget=new OdsManagedTargetPolicy.Target("f2_ods_probe",schema,"dwd_orders");
        var dwdDecision=policy().inspect(new OdsManagedTargetPolicy.Request(source,List.of(dwdTarget)));
        assertThat(dwdDecision.category()).isEqualTo(OdsManagedTargetPolicy.CATEGORY_MODEL_DERIVED);
        assertThat(dwdDecision.ingestionAllowed()).isFalse();
        assertThat(dwdDecision.structureMutationAllowed()).isFalse();
    }

    @Test void rebuildPolicyProtectsRegisteredOdsAcrossDataSourceAliasesAndKeepsExactPhysicalNames() {
        jdbc.execute("create table ods_probe(id bigint)");
        jdbc.execute("create table \"Ods_Probe\"(id bigint)");
        long oid = jdbc.queryForObject("select 'ods_probe'::regclass::oid::bigint", Long.class);
        long caseVariantOid = jdbc.queryForObject("select '\"Ods_Probe\"'::regclass::oid::bigint", Long.class);
        assertThat(claim("tenant", model, oid, "f1", "READY_CONFIRMED")).isTrue();

        var activeTarget = new OdsManagedTargetPolicy.Target("f2_ods_probe", schema, "ods_probe", oid);
        var unknownOid = new OdsManagedTargetPolicy.Target("f2_ods_probe", schema, "ods_probe");
        var replacedOid = new OdsManagedTargetPolicy.Target("f2_ods_probe", schema, "ods_probe", caseVariantOid);
        var differentTable = new OdsManagedTargetPolicy.Target("f2_ods_probe", schema, "Ods_Probe", caseVariantOid);
        var differentDatabase = new OdsManagedTargetPolicy.Target("F2_ODS_PROBE", schema, "ods_probe", oid);
        var decision = policy().inspect(new OdsManagedTargetPolicy.Request(
            UUID.randomUUID(), List.of(activeTarget, unknownOid, replacedOid, differentTable, differentDatabase)
        ));
        assertThat(decision.items()).extracting(OdsManagedTargetPolicy.TargetDecision::modelOwnedOds)
            .containsExactly(true, null, null, false, false);
        assertThat(decision.items()).extracting(OdsManagedTargetPolicy.TargetDecision::objectId)
            .containsExactly(oid, null, caseVariantOid, caseVariantOid, oid);
        assertThat(decision.items().get(3).table()).isEqualTo("Ods_Probe");
        assertThat(decision.items().get(4).database()).isEqualTo("F2_ODS_PROBE");
    }

    @Test void rebuildPolicyOnlyAuthorizesStgArtifactsAndPhysicalEvidenceOfTheActiveImplementation() {
        jdbc.update("update modeling_model_spec set layer='DWD',status='PUBLISHED' where id=?", model);
        jdbc.update("""
            insert into modeling_dbt_artifact values (? ,1,'checksum',1,'STG','SQL','IMPORTED','view','model.dts.stg_orders','select 1')
            """, model);
        var artifact = new OdsManagedTargetPolicy.Target("f2_ods_probe", "public", "stg_orders");
        var request = new OdsManagedTargetPolicy.Request(source, List.of(artifact));
        var policy = policy();
        assertThat(policy.inspect(request).items().getFirst().managedStg()).isFalse();

        jdbc.update("""
            insert into modeling_model_implementation values ('tenant',?,1,'checksum','ACTIVE',2,'implementation-2',?,null)
            """, model, UUID.randomUUID());
        assertThat(policy.inspect(request).items().getFirst().managedStg()).isFalse();
        jdbc.update("update modeling_dbt_artifact set implementation_revision=2,materialization='ephemeral'");
        assertThat(policy.inspect(request).items().getFirst().managedStg()).isFalse();
        jdbc.update("update modeling_dbt_artifact set materialization='view'");
        assertThat(policy.inspect(request).items().getFirst().managedStg()).isTrue();

        jdbc.update("update modeling_model_spec set layer='STG' where id=?", model);
        jdbc.update("""
            insert into modeling_physical_relation_observation
            values (?,?,'tenant','f2_ods_probe','Sales','Stg_Orders',true,true,?,'view',1,'checksum',1,'implementation-1')
            """, model, candidate, source);
        var observed = new OdsManagedTargetPolicy.Target("f2_ods_probe", "Sales", "Stg_Orders");
        var wrongCase = new OdsManagedTargetPolicy.Target("f2_ods_probe", "Sales", "stg_orders");
        var observedRequest = new OdsManagedTargetPolicy.Request(source, List.of(observed, wrongCase));
        assertThat(policy.inspect(observedRequest).items()).extracting(OdsManagedTargetPolicy.TargetDecision::managedStg)
            .containsExactly(false, false);
        jdbc.update("update modeling_physical_relation_observation set implementation_revision=2,implementation_checksum='implementation-2'");
        assertThat(policy.inspect(observedRequest).items()).extracting(OdsManagedTargetPolicy.TargetDecision::managedStg)
            .containsExactly(true, false);
    }

    private boolean allowed() {
        var target=new OdsManagedTargetPolicy.Target("f2_ods_probe",schema,"ods_probe");
        return policy().inspect(new OdsManagedTargetPolicy.Request(source,List.of(target))).structureMutationAllowed();
    }
    private OdsManagedTargetPolicy policy() {
        var config=mock(com.yuzhi.dts.platform.service.etl.DbtConfigService.class);
        var target=mock(com.yuzhi.dts.platform.service.etl.DbtConfigService.DbtWorkspaceConfig.class);
        when(config.loadRuntimeConfig()).thenReturn(target);when(target.targetDataSourceId()).thenReturn(source);
        var properties=new com.yuzhi.dts.platform.config.ModelMaterializationProperties();properties.setExecutionTargetKey("pg-main");
        return new OdsManagedTargetPolicy(jdbc,config,properties);
    }
    private void approve() { registry.approve("tenant",candidate,model,"a".repeat(64),"b".repeat(64),"CREATE",null,"{}","owner"); }
    private boolean claim(String tenant,UUID id,Long oid,String fingerprint,String state) {
        return registry.claim(tenant,id,source,"pg-main","f2_ods_probe",schema,"ods_probe",oid,fingerprint,"owner",state);
    }
    private OdsPreparationRepository.Target target() { return registry.targets(source,"f2_ods_probe",schema,List.of("ods_probe")).getFirst(); }
}
