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
        assertThatThrownBy(() -> jdbc.update("update modeling_pipeline_run set scope_checksum=repeat('f',64) where id=?", queuedRun))
            .hasStackTraceContaining("MODEL_PHYSICAL_TARGET_UNRESOLVED");
        jdbc.update("update modeling_pipeline_run set status='SUCCEEDED' where id=?", queuedRun);
        // A database upgraded with the released SQL must validate without executing the cutover again.
        for (String checksum : java.util.List.of(
            "9:c535906498a498c7e59ba4add90d8d0e",
            "9:cb7fda6a70581244c93d365e91e85c21",
            "9:44d81622e3f0ee17d48a6c948a4bd438",
            "9:776c6145e4a8438492a6bcb6a1f34df6")) {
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
    @org.junit.jupiter.api.Timeout(180)
    void backfillsLegacyReleaseBindingFromVerifiedWarehouseEvidenceWithoutAnActiveDraft() throws Exception {
        pg("createdb", "-U", PG.getUsername(), "s17_legacy_release");
        String url = PG.getJdbcUrl().replace("/" + PG.getDatabaseName(), "/s17_legacy_release");
        var ds = new DriverManagerDataSource(url, PG.getUsername(), PG.getPassword());
        var jdbc = new JdbcTemplate(ds);
        migrate(ds, MASTER, false, false);
        migrate(ds, S17, true, false);
        jdbc.update("""
            insert into modeling_warehouse_plan(id,tenant_id,code,name,onboarding_mode,lifecycle_status,status)
            values(?,'s17','legacy-plan','Legacy plan','BUSINESS_FIRST','DRAFT','DRAFT')
            """, plan);
        UUID model = model(jdbc, "legacy_model");
        writer(jdbc, model, "legacy_output");
        // The published implementation revision is still a table; the current head no longer writes it.
        jdbc.update("""
            update modeling_model_implementation set materialization='ephemeral',dbt_unique_id='model.project.legacy_model'
             where model_spec_id=?
            """, model);
        jdbc.update("""
            insert into modeling_model_spec_revision(id,tenant_id,model_spec_id,revision,snapshot_json,status,
                content_checksum,contract_version,created_by,created_date,last_modified_date)
            values(gen_random_uuid(),'s17',?,1,'{"fields":[]}'::jsonb,'DRAFT',repeat('a',64),2,'tester',now(),now())
            """, model);
        jdbc.update("""
            insert into modeling_dbt_artifact(id,plan_id,model_spec_id,project_key,dbt_unique_id,artifact_type,path,
                content_checksum,content,status,revision,model_checksum,implementation_revision,ownership,node_kind,
                materialization,artifact_key,idempotency_key,created_date,last_modified_date)
            select gen_random_uuid(),plan_id,model_spec_id,project_key,dbt_unique_id,'SQL','models/legacy.sql',
                repeat('a',64),'select 1','COMPILED',1,model_checksum,1,ownership,'MODEL',
                'table','SQL:models/legacy.sql','legacy-artifact',now(),now()
              from modeling_model_implementation where model_spec_id=?
            """, model);
        UUID release = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_model_lifecycle_event(id,tenant_id,model_spec_id,plan_id,model_revision,
                model_checksum,event_type,status,idempotency_key,details_json,created_date)
            select ?,tenant_id,model_spec_id,plan_id,1,model_checksum,'RELEASE','PUBLISHED','legacy-release',
                jsonb_build_object('executionTargetKey','postgres-primary','environment','dev','dbtUniqueId',dbt_unique_id,
                    'targetIdentifier','legacy_output','artifactChecksum',repeat('a',64),'dependencySnapshotChecksum',repeat('a',64),
                    'implementationRevision',1,'implementationChecksum',current_implementation_checksum),now()
              from modeling_model_implementation where model_spec_id=?
            """, release, model);
        UUID binding = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_plan_execution_binding(id,tenant_id,plan_id,environment,execution_target_key,
                desired_scope_checksum,desired_deployment_checksum,dag_id,created_by,created_date,last_modified_by,last_modified_date)
            values(?,'s17',?,'dev','postgres-primary',repeat('a',64),repeat('a',64),'legacy_dag','tester',now(),'tester',now())
            """, binding, plan);
        UUID entry = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_plan_execution_binding_entry(id,tenant_id,binding_id,model_spec_id,published_release_id,
                model_revision,dbt_unique_id,target_identifier,artifact_checksum,dependency_snapshot_checksum,created_date)
            select ?,tenant_id,?,model_spec_id,?,1,dbt_unique_id,'legacy_output',repeat('a',64),repeat('a',64),now()
              from modeling_model_implementation where model_spec_id=?
            """, entry, binding, release, model);
        jdbc.update("""
            insert into infra_data_source(id,name,type,status,jdbc_url,props)
            values(?,'S17-test-warehouse','POSTGRESQL','ACTIVE','jdbc:postgresql://warehouse.local/warehouse',
                '{"source":"admin-default-data-lake","defaultLake":true,"adminDataLakeId":"test"}')
            """, source);
        java.nio.file.Files.writeString(workspace.resolve("dbt.json"), """
            {"targetDataSourceId":"%s","schema":"warehouse_reporting"}
            """.formatted(source));

        assertThat(jdbc.queryForObject("""
            select num_nulls(implementation_id,implementation_revision,implementation_checksum,model_checksum)
              from modeling_plan_execution_binding_entry where id=?
            """, Integer.class, entry)).isEqualTo(4);
        assertThat(jdbc.queryForObject("""
            select publication_kind from modeling_execution_binding_dispatch_entry_snapshot
             where entry_id=? and scope_checksum=repeat('a',64) and implementation_revision=1
            """, String.class, entry)).isEqualTo("LEGACY_RELEASE");
        assertThat(preflight("s17_legacy_release")).contains("PHYSICAL_TARGET_UNRESOLVED", binding.toString());
        assertThatThrownBy(() -> migrate(ds, S17, false, true)).hasStackTraceContaining("MODEL_PHYSICAL_TARGET_UNRESOLVED");
        assertThat(hasCutover(jdbc)).isFalse();

        UUID run = UUID.randomUUID();
        UUID group = UUID.randomUUID();
        UUID invocation = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_pipeline_run(id,tenant_id,model_spec_id,idempotency_key,status,airflow_dag_id,airflow_run_id,
                dbt_selector,target,plan_id,model_revision,model_checksum,pipeline_run_group_id,implementation_revision,
                implementation_checksum,environment,run_purpose,attempt,artifact_bundle_checksum,scoped_bundle_checksum,
                dbt_invocation_id,execution_binding_id,binding_version,trigger_type,scope_checksum,repair_path)
            select ?,tenant_id,model_spec_id,'legacy-run','SUCCEEDED','legacy_dag','legacy-run','legacy_model','dev',plan_id,
                model_revision,model_checksum,?,implementation_revision,implementation_checksum,environment,
                'OPERATIONAL_RUN',1,artifact_checksum,repeat('a',64),?,binding_id,1,'MANUAL',scope_checksum,'/repair'
              from modeling_execution_binding_dispatch_entry_snapshot where entry_id=?
            """, run, group, invocation, entry);
        observeLegacyRelease(jdbc, entry, run, group, invocation, 1, "other_schema");
        assertThatThrownBy(() -> migrate(ds, S17, false, true)).hasStackTraceContaining("MODEL_PHYSICAL_TARGET_UNRESOLVED");
        assertThat(hasCutover(jdbc)).isFalse();
        jdbc.update("delete from modeling_physical_relation_observation where pipeline_run_id=?", run);
        observeLegacyRelease(jdbc, entry, run, group, invocation, 1, "warehouse_reporting");
        observeLegacyRelease(jdbc, entry, run, group, invocation, 2, "warehouse_reporting");

        assertThat(preflight("s17_legacy_release")).isEmpty();
        assertThat(hasCutover(jdbc)).isFalse();
        migrate(ds, S17, false, true);
        assertThat(jdbc.queryForMap("""
            select writer_source,writer_database,writer_schema from modeling_plan_execution_binding_entry where id=?
            """, entry)).containsExactlyInAnyOrderEntriesOf(java.util.Map.of(
                "writer_source", source, "writer_database", "warehouse", "writer_schema", "warehouse_reporting"));
        assertThat(jdbc.queryForObject("select count(*) from modeling_writer_inventory where kind='DRAFT'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
            select count(*) from modeling_physical_relation_observation where pipeline_run_id=? and data_source_id is null
            """, Integer.class, run)).isEqualTo(2);
    }

    private void observeLegacyRelease(JdbcTemplate jdbc, UUID entry, UUID run, UUID group, UUID invocation, int attempt, String schema) {
        jdbc.update("""
            insert into modeling_physical_relation_observation(id,tenant_id,release_candidate_id,release_candidate_version,
                run_purpose,execution_binding_id,binding_version,pipeline_run_group_id,pipeline_run_id,model_spec_id,
                model_revision,model_checksum,implementation_revision,implementation_checksum,dbt_invocation_id,
                scoped_bundle_checksum,observation_attempt,adapter,credential_version_ref,database_name,schema_name,
                identifier,expected_type,actual_type,relation_exists,verified,column_count,expected_columns_checksum,
                columns_checksum,actual_columns,metadata_checksum,error_code,observed_at,created_date)
            select gen_random_uuid(),tenant_id,null,null,'OPERATIONAL_RUN',binding_id,1,?,?,model_spec_id,
                model_revision,model_checksum,implementation_revision,implementation_checksum,?,repeat('a',64),?,
                'postgres','sha256:'||repeat('0',64),'warehouse',?,target_identifier,'TABLE','TABLE',true,true,1,
                repeat('a',64),repeat('a',64),'[{"name":"id"}]'::jsonb,repeat('a',64),null,now(),now()
              from modeling_execution_binding_dispatch_entry_snapshot where entry_id=?
            """, group, run, invocation, attempt, schema, entry);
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

    @Test
    @org.junit.jupiter.api.Timeout(180)
    void syncPlanningScopeKeepsInFlightOperationalRunVisibleToWriterGate() throws Exception {
        pg("createdb", "-U", PG.getUsername(), "s17_autofollow");
        String url = PG.getJdbcUrl().replace("/" + PG.getDatabaseName(), "/s17_autofollow");
        var ds = new DriverManagerDataSource(url, PG.getUsername(), PG.getPassword());
        var jdbc = new JdbcTemplate(ds);
        var tx = new org.springframework.transaction.support.TransactionTemplate(
            new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
        liquibase.Scope.getCurrentScope().getSingleton(liquibase.changelog.FastCheckService.class).clearCache();
        try (Connection connection = ds.getConnection(); var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase(MASTER, resources, database)) {
                liquibase.update(new Contexts("prod"), new LabelExpression());
            }
        }
        UUID flowPlan = UUID.randomUUID();
        UUID warehouseSource = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_warehouse_plan(id,tenant_id,code,name,onboarding_mode,lifecycle_status,status)
            values(?,'s17','flow-plan','flow-plan','BUSINESS_FIRST','DRAFT','DRAFT')
            """, flowPlan);
        UUID alpha = UUID.randomUUID(), bravo = UUID.randomUUID();
        UUID alphaImpl = UUID.randomUUID(), bravoImpl = UUID.randomUUID();
        UUID alphaCandidate = UUID.randomUUID(), bravoCandidate = UUID.randomUUID();
        UUID bravoCandidateEntry = UUID.randomUUID();
        for (var spec : java.util.List.of(
            new Object[] {alpha, alphaImpl, "alpha", "shared_output", "1"},
            new Object[] {bravo, bravoImpl, "bravo", "bravo_output", "2"})) {
            UUID modelId = (UUID) spec[0];
            UUID implId = (UUID) spec[1];
            String name = (String) spec[2];
            String output = (String) spec[3];
            String hex = (String) spec[4];
            String checksum = hex.repeat(64);
            jdbc.update("""
                insert into modeling_model_spec(id,tenant_id,plan_id,layer,warehouse_layer_code,model_type,implementation_mode,
                    name,status,current_checksum,idempotency_key,idempotency_request_hash,idempotency_response_snapshot)
                values(?,'s17',?,'DWD','DWD','FACT','DESIGNER_GENERATED',?,'DRAFT',?,?,?, '{}')
                """, modelId, flowPlan, name, checksum, modelId.toString(), checksum);
            jdbc.update("""
                insert into modeling_model_spec_revision(id,tenant_id,model_spec_id,revision,snapshot_json,
                    status,content_checksum,contract_version,created_by,created_date,last_modified_date)
                values(gen_random_uuid(),'s17',?,1,'{"fields":[]}'::jsonb,'DRAFT',?,2,'tester',now(),now())
                """, modelId, checksum);
            jdbc.update("""
                with head as (insert into modeling_model_implementation(id,tenant_id,model_spec_id,plan_id,model_revision,model_checksum,
                    ownership,project_key,dbt_unique_id,status,idempotency_key,created_date,last_modified_date,implementation_revision,
                    current_implementation_checksum,input_mode,inputs_json,field_mappings_json,settings_json,materialization,
                    writer_source,writer_database,writer_schema)
                  values(?,'s17',?,?,1,?,'DESIGNER_GENERATED','project',?,'ACTIVE',?,now(),now(),1,?,
                    'GENERATED','[{"generatorType":"RELEASE_IT","config":{}}]','[]',jsonb_build_object('targetPhysicalName',?::text),
                    'table',?,'warehouse','public')
                  returning *)
                insert into modeling_model_implementation_revision(id,tenant_id,implementation_id,revision,content_checksum,
                    input_mode,inputs_json,field_mappings_json,settings_json,ownership,materialization,created_by,created_date)
                select gen_random_uuid(),tenant_id,id,implementation_revision,current_implementation_checksum,input_mode,inputs_json,
                    field_mappings_json,settings_json,ownership,materialization,'tester',now()
                  from head
                """, implId, modelId, flowPlan, checksum, "model.project." + name, modelId.toString(), checksum, output, warehouseSource);
            jdbc.update("""
                insert into modeling_dbt_artifact(id,plan_id,model_spec_id,project_key,dbt_unique_id,artifact_type,path,
                    content_checksum,content,status,revision,model_checksum,implementation_revision,ownership,node_kind,
                    materialization,artifact_key,idempotency_key,created_date,last_modified_date)
                values(gen_random_uuid(),?,?,'project',?,'SQL',?,?, 'select 1','COMPILED',1,?,1,'DESIGNER_GENERATED',
                    'MODEL','table',?,?,now(),now())
                """, flowPlan, modelId, "model.project." + name, "models/" + name + ".sql", checksum, checksum,
                "SQL:models/" + name + ".sql", "artifact-" + modelId);
        }
        jdbc.update("""
            insert into modeling_model_release_candidate(id,tenant_id,plan_id,environment,execution_target_key,status,version,
                origin,adapter,created_by,created_date,last_modified_by,last_modified_date)
            values(?,'s17',?,'dev','pg-flow','STRUCTURE_READY',1,'STRUCTURE_BUILD','postgres','tester',now(),'tester',now()),
                  (?,'s17',?,'dev','pg-flow','STRUCTURE_READY',1,'STRUCTURE_BUILD','postgres','tester',now(),'tester',now())
            """, alphaCandidate, flowPlan, bravoCandidate, flowPlan);
        jdbc.update("""
            insert into modeling_model_release_candidate_entry(id,tenant_id,candidate_id,plan_id,model_spec_id,revision,checksum,
                implementation_id,implementation_mode,status,sort_order,selected_reason,implementation_revision,implementation_checksum,
                dbt_unique_id,target_identifier,artifact_bundle_checksum,dependency_snapshot_checksum)
            values(gen_random_uuid(),'s17',?,?,?,1,repeat('1',64),?,'DESIGNER_GENERATED','STRUCTURE_READY',1,'USER_SELECTED',
                   1,repeat('1',64),'model.project.alpha','shared_output',repeat('1',64),repeat('1',64)),
                  (?,'s17',?,?,?,1,repeat('2',64),?,'DESIGNER_GENERATED','STRUCTURE_READY',1,'USER_SELECTED',
                   1,repeat('2',64),'model.project.bravo','shared_output',repeat('2',64),repeat('2',64))
            """, alphaCandidate, flowPlan, alpha, alphaImpl, bravoCandidateEntry, bravoCandidate, flowPlan, bravo, bravoImpl);
        // Record a verified RELEASE_BUILD observation for bravo -> shared_output on the same warehouse coordinates.
        UUID bravoBuildRun = UUID.randomUUID();
        UUID bravoBuildGroup = UUID.randomUUID();
        UUID bravoInvocation = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_pipeline_run(id,tenant_id,model_spec_id,idempotency_key,status,airflow_dag_id,airflow_run_id,
                dbt_selector,target,plan_id,model_revision,model_checksum,release_candidate_id,release_candidate_entry_id,
                release_candidate_version,pipeline_run_group_id,implementation_revision,implementation_checksum,environment,
                run_purpose,attempt,artifact_bundle_checksum,scoped_bundle_checksum,dbt_invocation_id,repair_path)
            values(?,'s17',?,'bravo-build','SUCCEEDED','build_dag','build-1','bravo','shared_output',?,1,repeat('2',64),
                   ?,?,1,?,1,repeat('2',64),'dev','RELEASE_BUILD',1,repeat('2',64),repeat('2',64),?,'/repair')
            """, bravoBuildRun, bravo, flowPlan, bravoCandidate, bravoCandidateEntry, bravoBuildGroup, bravoInvocation);
        jdbc.update("""
            insert into modeling_physical_relation_observation(id,tenant_id,release_candidate_id,release_candidate_version,
                run_purpose,execution_binding_id,binding_version,pipeline_run_group_id,pipeline_run_id,model_spec_id,
                model_revision,model_checksum,implementation_revision,implementation_checksum,dbt_invocation_id,
                scoped_bundle_checksum,observation_attempt,adapter,credential_version_ref,database_name,schema_name,
                identifier,expected_type,actual_type,relation_exists,verified,column_count,expected_columns_checksum,
                columns_checksum,actual_columns,metadata_checksum,error_code,observed_at,created_date,data_source_id)
            values(gen_random_uuid(),'s17',?,1,'RELEASE_BUILD',null,null,?,?,?,1,repeat('2',64),1,repeat('2',64),?,
                   repeat('2',64),1,'postgres','sha256:'||repeat('0',64),'warehouse','public','shared_output','TABLE','TABLE',
                   true,true,1,repeat('2',64),repeat('2',64),'[{"name":"id"}]'::jsonb,repeat('2',64),null,now(),now(),?)
            """, bravoCandidate, bravoBuildGroup, bravoBuildRun, bravo, bravoInvocation, warehouseSource);

        var deployments = new PlanExecutionDeploymentRepository(jdbc);
        var autoFollow = new com.yuzhi.dts.platform.service.modeling.ModelScheduleAutoFollowService(
            jdbc, null, deployments, null, null);
        var target = new PlanExecutionDeploymentRepository.DeploymentTarget("s17", flowPlan, "dev", "pg-flow");
        var alphaEntry = new PlanExecutionDeploymentRepository.DeploymentEntry(
            alpha, 1, "model.project.alpha", "shared_output", "1".repeat(64), "1".repeat(64),
            new PlanExecutionDeploymentRepository.StructureBuildPublication(
                alphaCandidate, "1".repeat(64), alphaImpl, 1, "1".repeat(64)));
        UUID bindingId = UUID.randomUUID();
        var deployed = tx.execute(s -> deployments.createSnapshot(
            target, java.util.List.of(alphaEntry), bindingId, "tester", java.time.Instant.now(), "1".repeat(64), null));
        jdbc.update("""
            update modeling_plan_execution_binding
               set deployment_status='ACTIVE', deployed_checksum=desired_deployment_checksum, planning_default=true
             where id=?
            """, bindingId);

        // Fresh post-cutover operational run submission (target='dev', writer_source=NULL) succeeds and pins writer_* via trigger.
        UUID runGroup = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_pipeline_run(id,tenant_id,model_spec_id,idempotency_key,status,airflow_dag_id,airflow_run_id,
                dbt_selector,target,plan_id,model_revision,model_checksum,pipeline_run_group_id,implementation_revision,
                implementation_checksum,environment,run_purpose,attempt,artifact_bundle_checksum,dbt_invocation_id,
                execution_binding_id,binding_version,trigger_type,scope_checksum,operational_active_claim_key,repair_path)
            values(?,'s17',?,'r1-flow','RUNNING','dts_plan_flow','run-r1','alpha','dev',?,1,repeat('1',64),?,1,
                   repeat('1',64),'dev','OPERATIONAL_RUN',1,?,gen_random_uuid(),?,1,'MANUAL',?,repeat('1',64),'/repair')
            """, runId, alpha, flowPlan, runGroup, deployed.scopeChecksum(), bindingId, deployed.scopeChecksum());
        assertThat(jdbc.queryForMap(
            "select writer_source, writer_database, writer_schema from modeling_pipeline_run where id=?", runId))
            .containsExactlyInAnyOrderEntriesOf(java.util.Map.of(
                "writer_source", warehouseSource, "writer_database", "warehouse", "writer_schema", "public"));
        // Consumed run plan allows syncPlanningScope to proceed while the operational run is in flight.
        jdbc.update("""
            insert into modeling_run_plan(id,tenant_id,plan_id,binding_id,binding_version,checksum,document,
                created_by,created_at,expires_at,consumed_run_group_id)
            values(gen_random_uuid(),'s17',?,?,1,repeat('3',64),'{}'::jsonb,'tester',now(),now() + interval '5 minutes',?)
            """, flowPlan, bindingId, runGroup);
        // Move alpha's draft away from shared_output so ONLY the deployment entry and the in-flight operational run hold shared_output.
        rename(jdbc, alpha, "alpha_v2");

        var expectedBinding = deployments.planningBindings(target).getFirst();
        var bravoEntry = new PlanExecutionDeploymentRepository.DeploymentEntry(
            bravo, 1, "model.project.bravo", "shared_output", "2".repeat(64), "2".repeat(64),
            new PlanExecutionDeploymentRepository.StructureBuildPublication(
                bravoCandidate, "2".repeat(64), bravoImpl, 1, "2".repeat(64)));
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> autoFollow.syncPlanningScope(
            target, expectedBinding, java.util.List.of(bravoEntry), "2".repeat(64), "tester", java.time.Instant.now())))
            .hasStackTraceContaining("MODEL_PHYSICAL_TARGET_CONFLICT");
        assertThat(jdbc.queryForObject("select desired_scope_checksum from modeling_plan_execution_binding where id=?",
            String.class, bindingId)).isEqualTo(deployed.scopeChecksum());
    }

    private UUID queueRunFromArchivedScope(JdbcTemplate jdbc, UUID model) {
        UUID binding = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_plan_execution_binding(id,tenant_id,plan_id,environment,execution_target_key,
                desired_scope_checksum,desired_deployment_checksum,dag_id,created_by,created_date,last_modified_by,last_modified_date)
            values(?,'s17',?,'dev','pg-archive',repeat('b',64),repeat('b',64),'archived_dag','tester',now(),'tester',now())
            """, binding, plan);
        // Use a superseded implementation_checksum so the archived run cannot match modeling_model_implementation (heads)
        // and must resolve warehouse coordinates from its verified OPERATIONAL_RUN observation.
        jdbc.update("""
            insert into modeling_execution_binding_entry_archive(id,tenant_id,binding_id,scope_checksum,plan_id,environment,
                execution_target_key,model_spec_id,model_revision,model_checksum,implementation_id,implementation_revision,
                implementation_checksum,ownership,materialization,input_mode,inputs_json,field_mappings_json,settings_json,
                project_key,dbt_unique_id,target_identifier,artifact_checksum,dependency_snapshot_checksum,publication_id,publication_kind)
            select gen_random_uuid(),tenant_id,?,repeat('a',64),plan_id,'dev','pg-archive',model_spec_id,model_revision,
                model_checksum,id,implementation_revision,repeat('9',64),ownership,materialization,input_mode,
                inputs_json,field_mappings_json,settings_json,project_key,dbt_unique_id,settings_json->>'targetPhysicalName',
                repeat('a',64),repeat('a',64),gen_random_uuid(),'STRUCTURE_BUILD'
              from modeling_model_implementation where model_spec_id=?
            """, binding, model);
        UUID priorRun = UUID.randomUUID();
        UUID priorGroup = UUID.randomUUID();
        UUID priorInvocation = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_pipeline_run(id,tenant_id,model_spec_id,idempotency_key,status,airflow_dag_id,airflow_run_id,
                dbt_selector,target,plan_id,model_revision,model_checksum,pipeline_run_group_id,implementation_revision,
                implementation_checksum,environment,run_purpose,attempt,artifact_bundle_checksum,scoped_bundle_checksum,
                dbt_invocation_id,execution_binding_id,binding_version,trigger_type,scope_checksum,repair_path)
            select ?,tenant_id,model_spec_id,'archive-prior','SUCCEEDED','archived_dag','run-0',dbt_unique_id,'dev',plan_id,
                model_revision,model_checksum,?,implementation_revision,implementation_checksum,environment,
                'OPERATIONAL_RUN',1,artifact_checksum,repeat('a',64),?,binding_id,1,'MANUAL',scope_checksum,
                '/modeling/plans/'||plan_id||'/delivery?bindingId='||binding_id
              from modeling_execution_binding_entry_archive where binding_id=?
            """, priorRun, priorGroup, priorInvocation, binding);
        jdbc.update("""
            insert into modeling_physical_relation_observation(id,tenant_id,release_candidate_id,release_candidate_version,
                run_purpose,execution_binding_id,binding_version,pipeline_run_group_id,pipeline_run_id,model_spec_id,
                model_revision,model_checksum,implementation_revision,implementation_checksum,dbt_invocation_id,
                scoped_bundle_checksum,observation_attempt,adapter,credential_version_ref,database_name,schema_name,
                identifier,expected_type,actual_type,relation_exists,verified,column_count,expected_columns_checksum,
                columns_checksum,actual_columns,metadata_checksum,error_code,observed_at,created_date,data_source_id)
            select gen_random_uuid(),tenant_id,null,null,'OPERATIONAL_RUN',binding_id,1,?,?,model_spec_id,model_revision,
                model_checksum,implementation_revision,implementation_checksum,?,repeat('a',64),1,'postgres',
                'sha256:'||repeat('0',64),'warehouse','warehouse_reporting',target_identifier,'TABLE','TABLE',true,true,1,
                repeat('a',64),repeat('a',64),'[{"name":"id"}]'::jsonb,repeat('a',64),null,now(),now(),?
              from modeling_execution_binding_entry_archive where binding_id=?
            """, priorGroup, priorRun, priorInvocation, source, binding);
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
        return preflight(PG.getDatabaseName());
    }

    private String preflight(String database) throws Exception {
        var sql = workspace.resolve("preflight.sql");
        var script = java.nio.file.Path.of("../../bin/dts-modeling-preflight").toAbsolutePath();
        var process = new ProcessBuilder(script.toString()).redirectOutput(sql.toFile()).start();
        assertThat(process.waitFor()).isZero();
        PG.copyFileToContainer(org.testcontainers.utility.MountableFile.forHostPath(sql), "/tmp/s17-preflight.sql");
        return pg("env", "PGOPTIONS=-c dts.writer_source=" + source
                + " -c dts.writer_database=warehouse -c dts.writer_schema=warehouse_reporting -c dts.s17_legacy_target_key=postgres-primary",
            "psql", "-XqAt", "-U", PG.getUsername(), "-d", database, "-f", "/tmp/s17-preflight.sql");
    }

    private static String resource(String name) throws Exception {
        return new org.springframework.core.io.ClassPathResource("config/liquibase/sql/"+name)
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private boolean hasCutover(JdbcTemplate jdbc) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select to_regprocedure('modeling_check_writer(uuid,text,uuid,text,text)') is not null",Boolean.class));
    }

    private void migrate(String changelog, boolean rollback, boolean configured) throws Exception {
        migrate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()), changelog, rollback, configured);
    }

    private void migrate(DriverManagerDataSource dataSource, String changelog, boolean rollback, boolean configured) throws Exception {
        // Each invocation represents a fresh upgrade process, including one after a rehearsed rollback.
        liquibase.Scope.getCurrentScope().getSingleton(liquibase.changelog.FastCheckService.class).clearCache();
        try (Connection connection=dataSource.getConnection(); var resources=new ClassLoaderResourceAccessor()) {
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
