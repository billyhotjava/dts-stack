package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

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
                import_reset_id uuid, status text, materialization text);
            create table modeling_plan_execution_binding_entry(id uuid, model_spec_id uuid, tenant_id text,
                implementation_revision int, implementation_checksum text, target_identifier text, binding_id uuid,
                writer_source uuid, writer_database text, writer_schema text);
            create table modeling_plan_execution_binding_view(like modeling_plan_execution_binding_entry);
            create table modeling_plan_execution_binding(id uuid, desired_scope_checksum text, environment text, execution_target_key text);
            create table modeling_model_release_candidate(id uuid, environment text, execution_target_key text);
            create table modeling_physical_relation_observation(model_spec_id uuid, implementation_revision int, implementation_checksum text,
                identifier text, data_source_id uuid, database_name text, schema_name text, release_candidate_id uuid, verified boolean, relation_exists boolean);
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
                select gen_random_uuid(),gen_random_uuid(),'tenant',1,'impl','flower_position',id,gen_random_uuid(),'warehouse','public'
                from modeling_plan_execution_binding;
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
        assertThat(jdbc.queryForObject(read, String.class)).isEqualTo("dev");
        try (var connection = PG.createConnection(""); var resources = new ClassLoaderResourceAccessor();
             var migration = new Liquibase("config/liquibase/changelog/20261203_02_operational_writer_target.xml", resources,
                 DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection)))) {
            migration.update(new Contexts(), new LabelExpression());
            assertThat(jdbc.queryForObject(read, String.class)).isEqualTo("flower_position");
            assertThat(jdbc.queryForObject("select database_name||'.'||schema_name from modeling_writer_inventory where kind='RUN'", String.class))
                .isEqualTo("warehouse.public");
            // A missing snapshot must remain visible to the writer gate as an unresolved target.
            jdbc.update("update modeling_pipeline_run set scope_checksum='other'");
            assertThat(jdbc.queryForObject(read, String.class)).isNull();
            migration.rollback(1, new Contexts(), new LabelExpression());
            assertThat(jdbc.queryForObject(read, String.class)).isEqualTo("dev");
        }
    }
}
