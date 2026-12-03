package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class S17ModelingUpgradePostgresIT {
    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17.6");

    private static final String MASTER = "config/liquibase/master.xml";
    private static final String S17 = "config/liquibase/changelog/20261202_02_s17_modeling.xml";
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path workspace;
    private final UUID source = UUID.randomUUID();
    private final UUID plan = UUID.randomUUID();

    @Test
    @org.junit.jupiter.api.Timeout(180)
    void upgradesLegacyDraftsFreezesDeployedOutputAndProtectsRecoveryAfterIdentityReuse() throws Exception {
        migrate(MASTER, false, false);
        migrate(S17, true, false);
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
        jdbc.update("""
            insert into modeling_warehouse_plan(id,tenant_id,code,name,onboarding_mode,lifecycle_status,status)
            values(?,'s17','plan','plan','BUSINESS_FIRST','DRAFT','DRAFT')
            """,plan);
        UUID a = model(jdbc,"alpha"), b = model(jdbc,"bravo");
        writer(jdbc,a,"old_output");
        writer(jdbc,b,"old_output");

        assertThatThrownBy(() -> migrate(S17,false,false)).hasStackTraceContaining("MODEL_PHYSICAL_TARGET_UNRESOLVED");
        java.nio.file.Files.writeString(workspace.resolve("dbt.json"),
            "{\"targetDataSourceId\":\"" + source + "\",\"schema\":\"warehouse_reporting\"}");
        assertThatThrownBy(() -> migrate(S17,false,true)).hasStackTraceContaining("does not match the active default lake");
        jdbc.update("""
            insert into infra_data_source(id,name,type,status,jdbc_url,props)
            values(?,'S17-test-warehouse','POSTGRESQL','ACTIVE','jdbc:postgresql://warehouse.local/warehouse?ssl=true',
                '{"source":"admin-default-data-lake","defaultLake":true,"adminDataLakeId":"test"}')
            """,source);
        assertThatThrownBy(() -> migrate(S17,false,true)).hasStackTraceContaining("MODEL_PHYSICAL_TARGET_CONFLICT");
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_implementation",Integer.class)).isEqualTo(2);
        assertThat(hasCutover(jdbc)).isFalse();

        jdbc.update("update modeling_model_implementation set settings_json='{\"targetPhysicalName\":\"bravo_output\"}' where model_spec_id=?",b);
        UUID queuedRun = queueRunFromArchivedScope(jdbc, a);
        assertThat(preflight()).isEmpty();
        jdbc.update("update modeling_pipeline_run set scope_checksum=repeat('f',64) where id=?", queuedRun);
        assertThat(preflight()).contains("PHYSICAL_TARGET_UNRESOLVED", queuedRun.toString());
        assertThatThrownBy(() -> migrate(S17,false,true)).hasStackTraceContaining("MODEL_PHYSICAL_TARGET_UNRESOLVED");
        assertThat(hasCutover(jdbc)).isFalse();
        jdbc.update("update modeling_pipeline_run set scope_checksum=repeat('a',64) where id=?", queuedRun);
        pg("pg_dump","-U",PG.getUsername(),"-Fc","-f","/tmp/s17-before.dump",PG.getDatabaseName());

        try (var locked=PG.createConnection(""); var lock=locked.createStatement()) {
            locked.setAutoCommit(false);
            lock.execute("lock modeling_model_implementation in share row exclusive mode");
            assertThatThrownBy(() -> migrate(S17,false,true)).hasStackTraceContaining("lock timeout");
            locked.rollback();
        }
        assertThat(hasCutover(jdbc)).isFalse();
        var spring = new liquibase.integration.spring.SpringLiquibase();
        spring.setDataSource(jdbc.getDataSource());
        spring.setChangeLog("classpath:" + S17);
        spring.setContexts("prod");
        spring.setChangeLogParameters(java.util.Map.of("s17-dbt-config-path", workspace.resolve("dbt.json").toString()));
        spring.afterPropertiesSet();
        migrate(S17,false,true);
        assertThat(jdbc.queryForObject("select count(*) from modeling_writer_inventory where kind='DRAFT'",Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
            select count(*) from modeling_model_implementation
             where writer_source=? and writer_database='warehouse' and writer_schema='warehouse_reporting'
            """,Integer.class,source)).isEqualTo(2);
        assertThat(jdbc.queryForMap("""
            select p.target, w.identifier, p.writer_source, p.writer_database, p.writer_schema
              from modeling_pipeline_run p join modeling_writer_inventory w on w.kind='RUN' and w.owner_id=p.id
             where p.id=? and p.status='QUEUED'
            """, queuedRun)).containsExactlyInAnyOrderEntriesOf(java.util.Map.of(
                "target", "dev", "identifier", "old_output", "writer_source", source,
                "writer_database", "warehouse", "writer_schema", "warehouse_reporting"));
        jdbc.update("update modeling_pipeline_run set status='SUCCEEDED' where id=?", queuedRun);
        // A database upgraded with the released SQL must validate without executing the cutover again.
        for (String checksum : java.util.List.of("9:c535906498a498c7e59ba4add90d8d0e", "9:cb7fda6a70581244c93d365e91e85c21")) {
            jdbc.update("update databasechangelog set md5sum=? where id='20261202-s17-03-cutover'", checksum);
            migrate(S17,false,false);
        }
        // Before any identity is reused the old function, pipeline FK and old write path can be restored.
        migrate(S17,true,false);
        assertThat(hasCutover(jdbc)).isFalse();
        java.nio.file.Files.writeString(workspace.resolve("dbt.json"),
            "{\"targetDataSourceId\":\"" + source + "\",\"database\":\"alternate_db\"}");
        migrate(S17,false,true);
        assertThat(jdbc.queryForObject("""
            select count(*) from modeling_model_implementation where writer_database='alternate_db' and writer_schema='public'
            """,Integer.class)).isEqualTo(2);

        assertThat(hasCutover(jdbc)).isTrue();
        UUID binding = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_plan_execution_binding(id,tenant_id,plan_id,environment,execution_target_key,
                desired_scope_checksum,desired_deployment_checksum,dag_id,created_by,created_date,last_modified_by,last_modified_date)
            values(?,'s17',?,'dev','warehouse-alias',repeat('a',64),repeat('a',64),'s17_dag','tester',now(),'tester',now())
            """,binding,plan);
        jdbc.update("""
            insert into modeling_plan_execution_binding_view
              (tenant_id,binding_id,model_spec_id,name,target_identifier,model_revision,model_checksum,implementation_revision,implementation_checksum,artifact_checksum)
            values('s17',?,?,'alpha','old_output',1,repeat('a',64),1,repeat('a',64),repeat('a',64))
            """,binding,a);
        rename(jdbc,a,"new_output");
        jdbc.update("update modeling_plan_execution_binding_view set target_identifier=target_identifier where binding_id=?",binding);
        assertThatThrownBy(() -> rename(jdbc,b,"old_output")).hasStackTraceContaining("MODEL_PHYSICAL_TARGET_CONFLICT");
        assertThat(jdbc.queryForObject("select writer_source from modeling_plan_execution_binding_view where binding_id=?", UUID.class,binding)).isEqualTo(source);
        jdbc.update("delete from modeling_plan_execution_binding_view where binding_id=?",binding);
        rename(jdbc,b,"old_output");
        jdbc.queryForObject("select modeling_delete_models('s17',array[?]::uuid[],true)::text",String.class,a);
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_implementation_revision where implementation_id=(select id from modeling_model_implementation where model_spec_id=?)",Integer.class,a)).isOne();
        UUID replacement=model(jdbc,"alpha");
        assertThat(replacement).isNotEqualTo(a);
        assertThatThrownBy(() -> migrate(S17,true,false)).hasStackTraceContaining("MODEL_FORWARD_RECOVERY_REQUIRED");
        assertThat(hasCutover(jdbc)).isTrue();

        pg("createdb","-U",PG.getUsername(),"s17_restored");
        pg("pg_restore","-U",PG.getUsername(),"--exit-on-error","-d","s17_restored","/tmp/s17-before.dump");
        assertThat(pg("psql","-U",PG.getUsername(),"-d","s17_restored","-Atc",
            "select count(*) from modeling_model_spec where import_reset_id is null")).isEqualTo("2");
    }

    @Test
    void backfillsOnlyUniquelyCorrelatedLeasesAndRejectsCrossBatchAttachments() throws Exception {
        var ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        new JdbcTemplate(ds).execute("create schema lease_history");
        ds.setSchema("lease_history");
        var jdbc = new JdbcTemplate(ds);
        var tx = new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
        jdbc.execute("""
            create table modeling_model_release_candidate(id uuid primary key, tenant_id text, environment text);
            create table modeling_plan_execution_binding(id uuid primary key, tenant_id text, environment text);
            create table modeling_pipeline_run(id uuid primary key, tenant_id text, pipeline_run_group_id uuid, run_purpose text);
            create table modeling_dbt_runtime_profile_lease(id uuid primary key, tenant_id text, pipeline_run_id uuid not null,
                status text, execution_target_key text, dag_run_id text, environment text,
                constraint fk_dbt_profile_lease_pipeline_run foreign key(pipeline_run_id) references modeling_pipeline_run(id));
            create table modeling_materialization_dispatch(id uuid primary key,tenant_id text,candidate_id uuid,execution_target_key text,
                airflow_run_id text,profile_lease_id uuid);
            create table modeling_operational_run_dispatch(id uuid primary key,tenant_id text,binding_id uuid,execution_target_key text,
                airflow_run_id text,profile_lease_id uuid);
            """);
        UUID material=UUID.randomUUID(), ops=UUID.randomUUID(), orphan=UUID.randomUUID(), ambiguous=UUID.randomUUID();
        for (UUID id : java.util.List.of(material,ops,orphan,ambiguous)) {
            jdbc.update("insert into modeling_pipeline_run values(?,'t',?,?)",id,id,ops.equals(id)?"OPERATIONAL_RUN":"RELEASE_BUILD");
            jdbc.update("insert into modeling_dbt_runtime_profile_lease values(?,'t',?,?,'pg','dag','dev')",
                id,id,id.equals(orphan)?"EXPIRED":"ISSUED");
            jdbc.update("insert into modeling_model_release_candidate values(?,'t','dev')",id);
            jdbc.update("insert into modeling_plan_execution_binding values(?,'t','dev')",id);
        }
        for (UUID id : java.util.List.of(material,ambiguous)) {
            jdbc.update("insert into modeling_materialization_dispatch values(?,'t',?,'pg','dag',?)",id,id,id);
        }
        for (UUID id : java.util.List.of(ops,ambiguous)) {
            jdbc.update("insert into modeling_operational_run_dispatch values(?,'t',?,'pg','dag',?)",id,id,id);
        }
        jdbc.execute("create view modeling_legacy_lease_owner_check as "+resource("20261202_legacy_lease_inventory.sql"));
        String migrate = resource("20261202_lease_dispatch_owner.sql");
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> jdbc.execute(migrate)))
            .hasStackTraceContaining("MODEL_ACTIVE_LEASE_OWNER_UNRESOLVED");
        // Closing the ambiguous lease preserves both original pointers for investigation.
        jdbc.update("update modeling_dbt_runtime_profile_lease set status='EXPIRED' where id=?",ambiguous);
        tx.executeWithoutResult(status -> jdbc.execute(migrate));
        assertThat(jdbc.queryForObject("select materialization_dispatch_id from modeling_dbt_runtime_profile_lease where id=?",UUID.class,material)).isEqualTo(material);
        assertThat(jdbc.queryForObject("select operational_dispatch_id from modeling_dbt_runtime_profile_lease where id=?",UUID.class,ops)).isEqualTo(ops);
        assertThat(jdbc.queryForObject("select count(*) from modeling_dbt_runtime_profile_lease where pipeline_run_id is not null and materialization_dispatch_id is null and operational_dispatch_id is null",Integer.class)).isEqualTo(2);
        assertThatThrownBy(() -> jdbc.update("update modeling_operational_run_dispatch set profile_lease_id=? where id=?",material,ops))
            .hasStackTraceContaining("fk_s17_operational_lease");
    }

    private UUID queueRunFromArchivedScope(JdbcTemplate jdbc, UUID model) {
        UUID binding = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_plan_execution_binding(id,tenant_id,plan_id,environment,execution_target_key,
                desired_scope_checksum,desired_deployment_checksum,dag_id,created_by,created_date,last_modified_by,last_modified_date)
            values(?,'s17',?,'dev','pg-archive',repeat('b',64),repeat('b',64),'archived_dag','tester',now(),'tester',now())
            """, binding, plan);
        jdbc.update("""
            insert into modeling_execution_binding_entry_archive(id,tenant_id,binding_id,scope_checksum,plan_id,environment,
                execution_target_key,model_spec_id,model_revision,model_checksum,implementation_id,implementation_revision,
                implementation_checksum,ownership,materialization,input_mode,inputs_json,field_mappings_json,settings_json,
                project_key,dbt_unique_id,target_identifier,artifact_checksum,dependency_snapshot_checksum,publication_id,publication_kind)
            select gen_random_uuid(),tenant_id,?,repeat('a',64),plan_id,'dev','pg-archive',model_spec_id,model_revision,
                model_checksum,id,implementation_revision,current_implementation_checksum,ownership,materialization,input_mode,
                inputs_json,field_mappings_json,settings_json,project_key,dbt_unique_id,settings_json->>'targetPhysicalName',
                repeat('a',64),repeat('a',64),gen_random_uuid(),'STRUCTURE_BUILD'
              from modeling_model_implementation where model_spec_id=?
            """, binding, model);
        UUID run = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_pipeline_run(id,tenant_id,model_spec_id,idempotency_key,status,airflow_dag_id,airflow_run_id,
                dbt_selector,target,plan_id,model_revision,model_checksum,pipeline_run_group_id,implementation_revision,
                implementation_checksum,environment,run_purpose,attempt,artifact_bundle_checksum,dbt_invocation_id,
                execution_binding_id,binding_version,trigger_type,scope_checksum,repair_path)
            select ?,tenant_id,model_spec_id,'archive-run','QUEUED','archived_dag','run-1',dbt_unique_id,'dev',plan_id,
                model_revision,model_checksum,gen_random_uuid(),implementation_revision,implementation_checksum,environment,
                'OPERATIONAL_RUN',1,artifact_checksum,gen_random_uuid(),binding_id,1,'MANUAL',scope_checksum,
                '/modeling/plans/'||plan_id||'/delivery?bindingId='||binding_id
              from modeling_execution_binding_entry_archive where binding_id=?
            """, run, binding);
        return run;
    }

    private String preflight() throws Exception {
        var sql = workspace.resolve("preflight.sql");
        var script = java.nio.file.Path.of("../../bin/dts-modeling-preflight").toAbsolutePath();
        var process = new ProcessBuilder(script.toString()).redirectOutput(sql.toFile()).start();
        assertThat(process.waitFor()).isZero();
        PG.copyFileToContainer(org.testcontainers.utility.MountableFile.forHostPath(sql), "/tmp/s17-preflight.sql");
        return pg("env", "PGOPTIONS=-c dts.writer_source=" + source
                + " -c dts.writer_database=warehouse -c dts.writer_schema=warehouse_reporting",
            "psql", "-XqAt", "-U", PG.getUsername(), "-d", PG.getDatabaseName(), "-f", "/tmp/s17-preflight.sql");
    }

    private static String resource(String name) throws Exception {
        return new org.springframework.core.io.ClassPathResource("config/liquibase/sql/"+name)
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private boolean hasCutover(JdbcTemplate jdbc) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select to_regprocedure('modeling_check_writer(uuid,text,uuid,text,text)') is not null",Boolean.class));
    }

    private void migrate(String changelog, boolean rollback, boolean configured) throws Exception {
        // Each invocation represents a fresh upgrade process, including one after a rehearsed rollback.
        liquibase.Scope.getCurrentScope().getSingleton(liquibase.changelog.FastCheckService.class).clearCache();
        try (Connection connection=PG.createConnection(""); var resources=new ClassLoaderResourceAccessor()) {
            var database=DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase=new Liquibase(changelog,resources,database)) {
                liquibase.setChangeLogParameter("s17-dbt-config-path", workspace.resolve(configured ? "dbt.json" : "missing.json").toString());
                if (rollback) liquibase.rollback(3,new Contexts("prod"),new LabelExpression());
                else liquibase.update(new Contexts("prod"),new LabelExpression());
            }
        }
    }

    private static String pg(String... args) throws Exception {
        var result=PG.execInContainer(args);
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout().trim();
    }

    private UUID model(JdbcTemplate jdbc, String name) {
        UUID id=UUID.randomUUID();
        jdbc.update("""
            insert into modeling_model_spec(id,tenant_id,plan_id,layer,warehouse_layer_code,model_type,implementation_mode,
                name,status,current_checksum,idempotency_key,idempotency_request_hash,idempotency_response_snapshot)
            values(?,'s17',?,'DWD','DWD','FACT','DESIGNER_GENERATED',?,'DRAFT',repeat('a',64),?,repeat('a',64),'{}')
            """,id,plan,name,id.toString());
        return id;
    }

    private void writer(JdbcTemplate jdbc,UUID id,String name) {
        jdbc.update("""
            with head as (insert into modeling_model_implementation(id,tenant_id,model_spec_id,plan_id,model_revision,model_checksum,
                ownership,project_key,dbt_unique_id,status,idempotency_key,created_date,last_modified_date,implementation_revision,
                current_implementation_checksum,input_mode,inputs_json,field_mappings_json,settings_json,materialization)
              values(gen_random_uuid(),'s17',?,?,1,repeat('a',64),'DESIGNER_GENERATED','project',?,'ACTIVE',?,now(),now(),1,
                repeat('a',64),'GENERATED','[{"generatorType":"RELEASE_IT","config":{}}]','[]',jsonb_build_object('targetPhysicalName',?::text),'table')
              returning *)
            insert into modeling_model_implementation_revision(id,tenant_id,implementation_id,revision,content_checksum,input_mode,
                inputs_json,field_mappings_json,settings_json,ownership,materialization,created_by,created_date)
            select gen_random_uuid(),tenant_id,id,implementation_revision,current_implementation_checksum,input_mode,inputs_json,
                field_mappings_json,settings_json,ownership,materialization,'tester',now() from head
            """,id,plan,"model.project."+id,id.toString(),name);
    }

    private static void rename(JdbcTemplate jdbc,UUID model,String name) {
        jdbc.update("update modeling_model_implementation set settings_json=jsonb_build_object('targetPhysicalName',?::text) where model_spec_id=?",name,model);
    }
}
