package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Real SQL checks for the read adapter, using an explicitly supplied disposable f3_ database. */
@EnabledIfEnvironmentVariable(named = "DTS_F3_PG_URL", matches = ".+")
class OperationalModelDependenciesPostgresIT {
    private final UUID group = UUID.randomUUID(), model = UUID.randomUUID();
    private JdbcTemplate jdbc;
    private String url, user, password, schema;
    private int sequence;

    @BeforeEach
    void setup() throws Exception {
        url = System.getenv("DTS_F3_PG_URL");
        user = System.getenv("DTS_F3_PG_USER");
        password = System.getenv("DTS_F3_PG_PASSWORD");
        schema = "qa_operational_dependency_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("select current_database()")) {
                result.next();
                assertThat(result.getString(1)).startsWith("f3_");
            }
            statement.execute("create schema " + schema);
        }
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password));
        jdbc.execute("""
            create table modeling_plan_execution_binding(id uuid,tenant_id text,environment text,
                execution_target_key text,desired_scope_checksum text);
            create table modeling_operational_run_dispatch(id uuid,tenant_id text,binding_id uuid,
                binding_version int,scope_checksum text,execution_target_key text,status text);
            create table modeling_model_spec_revision(tenant_id text,model_spec_id uuid,revision int,content_checksum text,contract_version int);
            create table modeling_model_implementation(id uuid,tenant_id text,model_spec_id uuid,model_revision int);
            create table modeling_model_implementation_revision(tenant_id text,implementation_id uuid,revision int,content_checksum text);
            create table modeling_model_release_candidate(id uuid,tenant_id text,environment text,execution_target_key text,origin text,status text);
            create table modeling_materialization_dispatch(id uuid,tenant_id text,candidate_id uuid,status text);
            create table modeling_model_release_candidate_entry(tenant_id text,candidate_id uuid,model_spec_id uuid,
                revision int,checksum text,implementation_revision int,implementation_checksum text,dbt_unique_id text);
            create table modeling_plan_execution_binding_entry(tenant_id text,binding_id uuid,model_spec_id uuid,
                model_revision int,model_checksum text,implementation_revision int,implementation_checksum text,dbt_unique_id text);
            create view modeling_execution_binding_entry_snapshot as select * from modeling_plan_execution_binding_entry;
            create table modeling_pipeline_run(id uuid,tenant_id text,pipeline_run_group_id uuid,run_purpose text,
                model_spec_id uuid,model_revision int,model_checksum text,implementation_revision int,
                implementation_checksum text,execution_binding_id uuid,binding_version int,status text);
            create table modeling_physical_relation_observation(id uuid,tenant_id text,pipeline_run_id uuid,
                pipeline_run_group_id uuid,release_candidate_id uuid,run_purpose text,model_spec_id uuid,
                model_revision int,model_checksum text,implementation_revision int,implementation_checksum text,
                verified boolean,relation_exists boolean,adapter text,database_name text,schema_name text,
                identifier text,observed_at timestamptz,created_date timestamptz,data_source_id uuid,object_id bigint,
                actual_type text);
            create table modeling_execution_binding_scope_archive(tenant_id text,binding_id uuid,scope_checksum text);
            create table modeling_ods_target(id uuid,tenant_id text,model_spec_id uuid,data_source_id uuid,
                execution_target_key text,database_name text,schema_name text,identifier text,object_id bigint,
                data_state text,confirmed_at timestamptz,physical_version uuid,schema_fingerprint text);
            create table modeling_ods_rebuild(target_id uuid,state text);
            create table modeling_ods_generation_fence(tenant_id text,model_spec_id uuid,
                execution_target_key text,suspended boolean,invalidated_before timestamptz);
            """);
        UUID binding = UUID.randomUUID(), implementation = UUID.randomUUID();
        jdbc.update("insert into modeling_plan_execution_binding values (?,'t','prod','postgres-primary','scope')", binding);
        jdbc.update("insert into modeling_operational_run_dispatch values (?,'t',?,1,'scope','postgres-primary','PENDING')", group, binding);
        jdbc.update("insert into modeling_model_spec_revision values ('t',?,2,?,2)", model, "a".repeat(64));
        // The editable head has advanced; it is not an execution-time version source.
        jdbc.update("insert into modeling_model_implementation values (?,'t',?,99)", implementation, model);
        jdbc.update("insert into modeling_model_implementation_revision values ('t',?,3,?)", implementation, "b".repeat(64));
    }

    @AfterEach
    void cleanup() throws Exception {
        if (jdbc == null) return;
        try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            statement.execute("drop schema " + schema + " cascade");
        }
    }

    @Test
    void qualityFailureAndAnAdvancedDraftDoNotInvalidateTheExactComputedResult() {
        receipt(false, "prod", "postgres-primary", 2, true, "BATCH_WORKBENCH");
        var observed = read();
        assertThat(observed).hasSize(1);
        assertThat(observed.getFirst().available()).isTrue();
        assertThat(observed.getFirst().pin().modelRevision()).isEqualTo(2);
        assertThat(observed.getFirst().pin().implementationRevision()).isEqualTo(3);
        assertThat(observed.getFirst().pin().dbtUniqueId()).isEqualTo("model.dts.parent");
    }

    @Test
    void completedOperationalJobsArePhysicalProducersWithoutADataPublication() {
        receipt(true, "prod", "postgres-primary", 2, true, null);
        assertThat(read()).singleElement().satisfies(row -> assertThat(row.available()).isTrue());
    }

    @Test
    void anotherEnvironmentOrExecutionTargetCannotProvideTheInput() {
        receipt(false, "test", "postgres-primary", 2, true, "BATCH_WORKBENCH");
        receipt(true, "prod", "another-target", 2, true, null);
        assertThat(read()).isEmpty();
    }

    @Test
    void aNewerDifferentRevisionIsReturnedRatherThanFallingBackToAnOldMatchingReceipt() {
        receipt(false, "prod", "postgres-primary", 2, true, "BATCH_WORKBENCH");
        receipt(false, "prod", "postgres-primary", 4, true, "BATCH_WORKBENCH");
        assertThat(read()).singleElement().satisfies(row -> {
            assertThat(row.pin().modelRevision()).isEqualTo(4);
            assertThat(row.available()).isFalse();
        });
    }

    @Test
    void aNewerStructureOnlyReceiptDoesNotReviveOldComputedData() {
        receipt(false, "prod", "postgres-primary", 2, true, "BATCH_WORKBENCH");
        receipt(false, "prod", "postgres-primary", 2, true, "STRUCTURE_BUILD");
        assertThat(read()).singleElement().satisfies(row -> assertThat(row.available()).isFalse());
    }

    @Test
    void aStructureBuiltViewIsReportedAsAView() {
        receipt(false, "prod", "postgres-primary", 2, true, "STRUCTURE_BUILD");
        jdbc.update("update modeling_physical_relation_observation set actual_type='VIEW'");
        assertThat(read()).singleElement().satisfies(row -> {
            assertThat(row.available()).isFalse();
            assertThat(row.actualType()).isEqualTo("VIEW");
        });
    }

    @Test
    void failedVerificationAndGenerationInvalidationRemainBlockingFacts() {
        receipt(false, "prod", "postgres-primary", 2, false, "BATCH_WORKBENCH");
        assertThat(read()).singleElement().satisfies(row -> assertThat(row.available()).isFalse());
        receipt(true, "prod", "postgres-primary", 2, true, null);
        assertThat(read()).singleElement().satisfies(row -> assertThat(row.available()).isTrue());
        jdbc.update("insert into modeling_ods_generation_fence values ('t',?,'postgres-primary',true,null)", model);
        assertThat(read()).singleElement().satisfies(row -> assertThat(row.available()).isFalse());
    }

    private List<com.yuzhi.dts.platform.service.modeling.OperationalModelDependencies.Relation> read() {
        return new ModelMaterializationSourceSnapshotRepository(jdbc).findOperationalDependencyRelations(group, List.of(model));
    }

    private void receipt(boolean operational, String environment, String target, int revision, boolean verified, String origin) {
        UUID producer = UUID.randomUUID(), candidate = UUID.randomUUID(), binding = UUID.randomUUID(), pipeline = UUID.randomUUID();
        String purpose = operational ? "OPERATIONAL_RUN" : "RELEASE_BUILD";
        if (operational) {
            jdbc.update("insert into modeling_plan_execution_binding values (?,'t',?,?,'producer')", binding, environment, target);
            jdbc.update("insert into modeling_operational_run_dispatch values (?,'t',?,7,'producer',?,'COMPLETED')", producer, binding, target);
            jdbc.update("insert into modeling_plan_execution_binding_entry values ('t',?,?,?, ?,3,?,'model.dts.parent')",
                binding, model, revision, "a".repeat(64), "b".repeat(64));
        } else {
            jdbc.update("insert into modeling_model_release_candidate values (?,'t',?,?,?,'QUALITY_FAILED')", candidate, environment, target, origin);
            jdbc.update("insert into modeling_materialization_dispatch values (?,'t',?,'COMPLETED')", producer, candidate);
            jdbc.update("insert into modeling_model_release_candidate_entry values ('t',?,?,?, ?,3,?,'model.dts.parent')",
                candidate, model, revision, "a".repeat(64), "b".repeat(64));
        }
        jdbc.update("insert into modeling_pipeline_run values (?,'t',?,?,?,?,?,3,?,?,7,?)",
            pipeline, producer, purpose, model, revision, "a".repeat(64), "b".repeat(64), operational ? binding : null,
            operational ? "SUCCEEDED" : "BUILT");
        Timestamp time = Timestamp.from(Instant.parse("2026-11-16T10:00:00Z").plusSeconds(sequence++));
        jdbc.update("insert into modeling_physical_relation_observation values (?,'t',?,?,?,?,?,?,?,3,?, ?,true,'postgres','warehouse','dwd','parent',?,?)",
            UUID.randomUUID(), pipeline, producer, operational ? null : candidate, purpose, model, revision,
            "a".repeat(64), "b".repeat(64), verified, time, time);
    }
}
