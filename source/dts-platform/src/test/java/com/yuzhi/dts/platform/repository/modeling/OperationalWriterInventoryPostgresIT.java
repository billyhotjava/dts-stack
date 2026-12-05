package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class OperationalWriterInventoryPostgresIT {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17.6");

    @Test
    void operationalRunKeepsItsDbtTargetAndClaimsTheTableInItsFrozenScope() throws Exception {
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
        jdbc.execute("""
            create table modeling_model_implementation(model_spec_id uuid, tenant_id text, implementation_revision int,
                current_implementation_checksum text, inputs_json jsonb, settings_json jsonb, dbt_unique_id text,
                import_reset_id uuid, status text, materialization text, writer_source uuid, writer_database text, writer_schema text);
            create table modeling_plan_execution_binding_entry(id uuid, model_spec_id uuid, tenant_id text,
                implementation_revision int, implementation_checksum text, target_identifier text, binding_id uuid,
                writer_source uuid, writer_database text, writer_schema text);
            create table modeling_plan_execution_binding_view(like modeling_plan_execution_binding_entry);
            create table modeling_plan_execution_binding(id uuid, desired_scope_checksum text, environment text, execution_target_key text);
            create table modeling_model_release_candidate(id uuid, environment text, execution_target_key text);
            create table modeling_physical_relation_observation(model_spec_id uuid, implementation_revision int, implementation_checksum text,
                identifier text, data_source_id uuid, database_name text, schema_name text, release_candidate_id uuid,
                execution_binding_id uuid, verified boolean, relation_exists boolean);
            create table modeling_ods_target(model_spec_id uuid,tenant_id text,id uuid,identifier text,data_source_id uuid,database_name text,schema_name text);
            create table modeling_pipeline_run(id uuid, tenant_id text, model_spec_id uuid, implementation_revision int,
                implementation_checksum text,target text, environment text, release_candidate_id uuid, execution_binding_id uuid,
                status text, operational_active_claim_key text, run_purpose text, scope_checksum text, model_revision int, model_checksum text,
                plan_id uuid, writer_source uuid, writer_database text, writer_schema text);
            create table modeling_execution_binding_dispatch_entry_snapshot(entry_id uuid,model_spec_id uuid,tenant_id text,
                binding_id uuid,plan_id uuid,scope_checksum text,target_identifier text,model_revision int,model_checksum text,
                implementation_revision int,implementation_checksum text,environment text,execution_target_key text);
            insert into modeling_plan_execution_binding values(gen_random_uuid(),'current','dev','pg');
            insert into modeling_plan_execution_binding_entry
                select gen_random_uuid(),gen_random_uuid(),'tenant',1,'impl',output,id,source,'warehouse','public'
                from modeling_plan_execution_binding cross join (values ('flower_position'),('flower_sales')) as outputs(output)
                cross join (select gen_random_uuid() as source) warehouse;
            insert into modeling_execution_binding_dispatch_entry_snapshot
                select id,model_spec_id,tenant_id,binding_id,gen_random_uuid(),'current',target_identifier,1,'model',1,'impl','dev','pg'
                from modeling_plan_execution_binding_entry;
            insert into modeling_pipeline_run(id,tenant_id,model_spec_id,plan_id,execution_binding_id,environment,run_purpose,
                scope_checksum,model_revision,model_checksum,implementation_revision,implementation_checksum,status,target)
                select gen_random_uuid(),tenant_id,model_spec_id,plan_id,binding_id,'dev','OPERATIONAL_RUN',scope_checksum,
                    1,'model',1,'impl','QUEUED','dev' from modeling_execution_binding_dispatch_entry_snapshot;
            """);
        var previous = new ClassPathResource("config/liquibase/sql/20261202_writer_inventory.sql").getContentAsString(StandardCharsets.UTF_8);
        jdbc.execute("create view modeling_writer_inventory as " + previous);
        String read = "select identifier from modeling_writer_inventory where kind='RUN'";
        String viewDefinition = "select pg_get_viewdef('modeling_writer_inventory'::regclass)";
        String legacyDefinition = jdbc.queryForObject(viewDefinition, String.class);
        assertThat(jdbc.queryForList(read, String.class)).containsExactly("dev", "dev");
        try (var connection = PG.createConnection(""); var resources = new ClassLoaderResourceAccessor();
             var migration = new Liquibase("config/liquibase/changelog/20261203_02_operational_writer_target.xml", resources,
                 DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
            migration.update(new Contexts(), new LabelExpression());
            assertThat(jdbc.queryForList(read, String.class)).containsExactlyInAnyOrder("flower_position", "flower_sales");
            assertThat(jdbc.queryForList("select database_name||'.'||schema_name from modeling_writer_inventory where kind='RUN'", String.class))
                .containsExactly("warehouse.public", "warehouse.public");
            var gate = new ClassPathResource("config/liquibase/sql/20261202_writer_gate.sql");
            jdbc.execute(gate.getContentAsString(StandardCharsets.UTF_8));

            assertThatThrownBy(() -> migration.rollback(1, new Contexts(), new LabelExpression()))
                .hasStackTraceContaining("MODEL_ACTIVE_OPERATIONAL_RUN_BLOCKS_ROLLBACK");
            jdbc.update("update modeling_pipeline_run set scope_checksum='other'");
            assertThat(jdbc.queryForList(read, String.class)).containsOnlyNulls();
            assertThatThrownBy(() -> migration.rollback(1, new Contexts(), new LabelExpression()))
                .hasStackTraceContaining("MODEL_ACTIVE_OPERATIONAL_RUN_BLOCKS_ROLLBACK");
            jdbc.update("update modeling_pipeline_run set scope_checksum='current'");
            assertThat(jdbc.update("update modeling_pipeline_run set status='RUNNING'")).isEqualTo(2);
            assertThat(jdbc.queryForList(read, String.class)).containsExactlyInAnyOrder("flower_position", "flower_sales");

            jdbc.update("update modeling_pipeline_run set status='SUCCEEDED', operational_active_claim_key=id::text");
            assertThatThrownBy(() -> migration.rollback(1, new Contexts(), new LabelExpression()))
                .hasStackTraceContaining("MODEL_ACTIVE_OPERATIONAL_RUN_BLOCKS_ROLLBACK");
            jdbc.update("update modeling_pipeline_run set operational_active_claim_key=null");
            // Another admission is still uncommitted when rollback inspects the inventory.
            try (var admission = PG.createConnection(""); var statement = admission.createStatement()) {
                admission.setAutoCommit(false);
                statement.executeUpdate("update modeling_pipeline_run set status='QUEUED'");
                assertThatThrownBy(() -> migration.rollback(1, new Contexts(), new LabelExpression()))
                    .hasStackTraceContaining("lock timeout");
                admission.rollback();
            }
            migration.rollback(1, new Contexts(), new LabelExpression());
            assertThat(jdbc.queryForObject(viewDefinition, String.class)).isEqualTo(legacyDefinition);
            assertThat(jdbc.queryForObject("select count(*) from databasechangelog", Integer.class)).isZero();
        }
    }

    @Test
    void operationalWriterGateGuardsRunKeysAndResolvesOperationalObservations() throws Exception {
        var ds = new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
        new JdbcTemplate(ds).execute("create schema ops_writer_gate");
        ds.setSchema("ops_writer_gate");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("""
            create table modeling_model_implementation(model_spec_id uuid, tenant_id text, implementation_revision int,
                current_implementation_checksum text, inputs_json jsonb, settings_json jsonb, dbt_unique_id text,
                import_reset_id uuid, status text, materialization text, writer_source uuid, writer_database text, writer_schema text);
            create table modeling_plan_execution_binding_entry(id uuid, model_spec_id uuid, tenant_id text,
                implementation_revision int, implementation_checksum text, target_identifier text, binding_id uuid,
                writer_source uuid, writer_database text, writer_schema text);
            create table modeling_plan_execution_binding_view(like modeling_plan_execution_binding_entry);
            create table modeling_plan_execution_binding(id uuid, desired_scope_checksum text, environment text, execution_target_key text);
            create table modeling_model_release_candidate(id uuid, environment text, execution_target_key text);
            create table modeling_physical_relation_observation(model_spec_id uuid, implementation_revision int, implementation_checksum text,
                identifier text, data_source_id uuid, database_name text, schema_name text, release_candidate_id uuid,
                execution_binding_id uuid, verified boolean, relation_exists boolean);
            create table modeling_ods_target(model_spec_id uuid,tenant_id text,id uuid,identifier text,data_source_id uuid,database_name text,schema_name text);
            create table modeling_pipeline_run(id uuid, tenant_id text, model_spec_id uuid, implementation_revision int,
                implementation_checksum text,target text, environment text, release_candidate_id uuid, execution_binding_id uuid,
                status text, operational_active_claim_key text, run_purpose text, scope_checksum text, model_revision int, model_checksum text,
                plan_id uuid, writer_source uuid, writer_database text, writer_schema text);
            create table modeling_execution_binding_dispatch_entry_snapshot(entry_id uuid,model_spec_id uuid,tenant_id text,
                binding_id uuid,plan_id uuid,scope_checksum text,target_identifier text,model_revision int,model_checksum text,
                implementation_revision int,implementation_checksum text,environment text,execution_target_key text);
            insert into modeling_plan_execution_binding values(gen_random_uuid(),'current','dev','pg');
            insert into modeling_plan_execution_binding_entry
                select gen_random_uuid(),gen_random_uuid(),'tenant',1,'impl',output,id,source,'warehouse','public'
                from modeling_plan_execution_binding cross join (values ('flower_position'),('flower_sales')) as outputs(output)
                cross join (select gen_random_uuid() as source) warehouse;
            insert into modeling_execution_binding_dispatch_entry_snapshot
                select id,model_spec_id,tenant_id,binding_id,gen_random_uuid(),'current',target_identifier,1,'model',1,'impl','dev','pg'
                from modeling_plan_execution_binding_entry;
            """);
        var v1 = new ClassPathResource("config/liquibase/sql/20261203_operational_writer_inventory.sql")
            .getContentAsString(StandardCharsets.UTF_8);
        jdbc.execute("create view modeling_writer_inventory as " + v1);
        jdbc.execute(new ClassPathResource("config/liquibase/sql/20261202_writer_gate.sql")
            .getContentAsString(StandardCharsets.UTF_8));
        String viewDefinition = "select pg_get_viewdef('modeling_writer_inventory'::regclass)";
        String v1Definition = jdbc.queryForObject(viewDefinition, String.class);

        try (var connection = ds.getConnection(); var resources = new ClassLoaderResourceAccessor();
             var migration = new Liquibase("config/liquibase/changelog/20261203_03_operational_writer_gate.xml", resources,
                 DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
            migration.update(new Contexts(), new LabelExpression());

            // Fresh post-cutover operational run submission (r1) resolves target_identifier and pins writer_* via AFTER INSERT trigger.
            int inserted = jdbc.update("""
                insert into modeling_pipeline_run(id,tenant_id,model_spec_id,plan_id,execution_binding_id,environment,run_purpose,
                    scope_checksum,model_revision,model_checksum,implementation_revision,implementation_checksum,status,target)
                select gen_random_uuid(),tenant_id,model_spec_id,plan_id,binding_id,'dev','OPERATIONAL_RUN',scope_checksum,
                    1,'model',1,'impl','QUEUED','dev' from modeling_execution_binding_dispatch_entry_snapshot
                """);
            assertThat(inserted).isEqualTo(2);
            assertThat(jdbc.queryForList("select identifier from modeling_writer_inventory where kind='RUN'", String.class))
                .containsExactlyInAnyOrder("flower_position", "flower_sales");
            assertThat(jdbc.queryForList(
                "select writer_database||'.'||writer_schema from modeling_pipeline_run where writer_source is not null", String.class))
                .containsExactly("warehouse.public", "warehouse.public");

            // Missing snapshot on INSERT or mutating scope_checksum on an active run must fail immediately in the writer trigger.
            assertThatThrownBy(() -> jdbc.update("""
                insert into modeling_pipeline_run(id,tenant_id,model_spec_id,plan_id,execution_binding_id,environment,run_purpose,
                    scope_checksum,model_revision,model_checksum,implementation_revision,implementation_checksum,status,target)
                select gen_random_uuid(),tenant_id,model_spec_id,plan_id,binding_id,'dev','OPERATIONAL_RUN','missing',
                    1,'model',1,'impl','QUEUED','dev' from modeling_execution_binding_dispatch_entry_snapshot limit 1
                """)).hasStackTraceContaining("MODEL_PHYSICAL_TARGET_UNRESOLVED");
            assertThatThrownBy(() -> jdbc.update("update modeling_pipeline_run set scope_checksum='other'"))
                .hasStackTraceContaining("MODEL_PHYSICAL_TARGET_UNRESOLVED");

            // Archived operational run with no matching binding_entry or draft head resolves coordinates from verified operational observations.
            var archivedModel = java.util.UUID.randomUUID();
            var opsSource = java.util.UUID.randomUUID();
            var bindingId = jdbc.queryForObject("select id from modeling_plan_execution_binding", java.util.UUID.class);
            var planId = java.util.UUID.randomUUID();
            jdbc.update("""
                insert into modeling_execution_binding_dispatch_entry_snapshot
                values(gen_random_uuid(),?,'tenant',?,?,'archived','archived_output',1,'model',1,'archived_impl','dev','pg')
                """, archivedModel, bindingId, planId);
            jdbc.update("""
                insert into modeling_physical_relation_observation(model_spec_id,implementation_revision,implementation_checksum,
                    identifier,data_source_id,database_name,schema_name,release_candidate_id,execution_binding_id,verified,relation_exists)
                values(?,1,'archived_impl','archived_output',?,'warehouse','ops_schema',null,?,true,true)
                """, archivedModel, opsSource, bindingId);
            var archivedRun = java.util.UUID.randomUUID();
            jdbc.update("""
                insert into modeling_pipeline_run(id,tenant_id,model_spec_id,plan_id,execution_binding_id,environment,run_purpose,
                    scope_checksum,model_revision,model_checksum,implementation_revision,implementation_checksum,status,target)
                values(?,'tenant',?,?,?,'dev','OPERATIONAL_RUN','archived',1,'model',1,'archived_impl','QUEUED','dev')
                """, archivedRun, archivedModel, planId, bindingId);
            assertThat(jdbc.queryForMap(
                "select writer_source, writer_database, writer_schema from modeling_pipeline_run where id=?", archivedRun))
                .containsExactlyInAnyOrderEntriesOf(java.util.Map.of(
                    "writer_source", opsSource, "writer_database", "warehouse", "writer_schema", "ops_schema"));

            try (var writer = ds.getConnection(); var statement = writer.createStatement()) {
                writer.setAutoCommit(false);
                statement.executeUpdate("update modeling_pipeline_run set status='RUNNING'");
                assertThatThrownBy(() -> migration.rollback(1, new Contexts(), new LabelExpression()))
                    .hasStackTraceContaining("lock timeout");
                writer.rollback();
            }
            migration.rollback(1, new Contexts(), new LabelExpression());
            assertThat(jdbc.queryForObject(viewDefinition, String.class)).isEqualTo(v1Definition);
            assertThat(jdbc.queryForObject("select count(*) from databasechangelog", Integer.class)).isZero();
        }
    }
}
