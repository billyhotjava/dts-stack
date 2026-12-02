package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Real query coverage using the existing explicitly supplied disposable f2_ PostgreSQL database. */
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class ModelReleaseProgressRepositoryPostgresIT {

    private static final String TENANT = "review";
    private static final String CURRENT_CHECKSUM = "b".repeat(64);
    private static final String OLD_CHECKSUM = "a".repeat(64);
    private final UUID plan = UUID.randomUUID();
    private final UUID model = UUID.randomUUID();
    private String url, user, password, schema;
    private JdbcTemplate jdbc;
    private ModelReleaseProgressRepository repository;

    @BeforeEach
    void prepare() throws Exception {
        url = System.getenv("DTS_F2_PG_URL");
        user = System.getenv("DTS_F2_PG_USER");
        password = System.getenv("DTS_F2_PG_PASSWORD");
        try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("select current_database()")) {
                result.next();
                assertThat(result.getString(1)).startsWith("f2_");
            }
            schema = "qa_progress_" + UUID.randomUUID().toString().replace("-", "");
            statement.execute("create schema " + schema);
        }
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
            url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password));
        jdbc.execute("create table modeling_model_spec(tenant_id text,id uuid,plan_id uuid,revision integer,current_checksum text)");
        jdbc.execute("create table modeling_model_implementation(tenant_id text,model_spec_id uuid,model_revision integer,model_checksum text,implementation_revision integer,current_implementation_checksum text,status text,ownership text)");
        jdbc.execute("create table modeling_model_release_candidate(tenant_id text,id uuid,plan_id uuid,environment text,origin text,status text,last_modified_date timestamptz,adapter text,execution_target_key text default 'pg-main')");
        jdbc.execute("create table modeling_model_release_candidate_entry(tenant_id text,candidate_id uuid,plan_id uuid,model_spec_id uuid,revision integer,checksum text,implementation_revision integer,implementation_checksum text,implementation_mode text,reviewed_table jsonb,id uuid,status text,target_identifier text)");
        jdbc.execute("create table modeling_materialization_dispatch(id uuid, tenant_id text, candidate_id uuid, candidate_version int, scoped_bundle_checksum text, status text)");
        jdbc.execute("create table modeling_pipeline_run(id uuid,tenant_id text,release_candidate_id uuid,release_candidate_version integer,pipeline_run_group_id uuid,model_spec_id uuid,model_revision integer,model_checksum text,implementation_revision integer,implementation_checksum text,run_purpose text,status text,message text,dbt_invocation_id uuid,scoped_bundle_checksum text,target text,attempt integer,created_date timestamptz,release_candidate_entry_id uuid)");
        jdbc.execute("create table modeling_physical_relation_observation(id uuid,tenant_id text,pipeline_run_id uuid,release_candidate_id uuid,release_candidate_version integer,pipeline_run_group_id uuid,model_spec_id uuid,model_revision integer,model_checksum text,implementation_revision integer,implementation_checksum text,dbt_invocation_id uuid,scoped_bundle_checksum text,run_purpose text,identifier text,adapter text,verified boolean,relation_exists boolean,observation_attempt integer,created_date timestamptz,error_code text)");
        jdbc.execute("alter table modeling_physical_relation_observation add column metadata_checksum text default repeat('a',64)");
        jdbc.execute("create table modeling_ods_generation_fence(tenant_id text,model_spec_id uuid,execution_target_key text,suspended boolean,invalidated_before timestamptz)");
        jdbc.update("insert into modeling_model_spec values (?,?,?,?,?)", TENANT, model, plan, 2, CURRENT_CHECKSUM);
        jdbc.update("insert into modeling_model_implementation values (?,?,?,?,?,?,?,?)",
            TENANT, model, 2, CURRENT_CHECKSUM, 4, CURRENT_CHECKSUM, "ACTIVE", "DBT_MANAGED");
        repository = new ModelReleaseProgressRepository(jdbc);
    }

    @AfterEach
    void cleanup() throws Exception {
        if (schema != null) {
            try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
                statement.execute("drop schema " + schema + " cascade");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "STRUCTURE_FAILED", "STRUCTURE_READY", "BUILDING" })
    void anOldRevisionDoesNotBecomeTheCurrentModelsStructureState(String status) {
        addBuild(status, 1, OLD_CHECKSUM, 1);

        assertThat(repository.latestStructureBuilds(TENANT, plan, "dev", List.of(model))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "STRUCTURE_FAILED", "STRUCTURE_READY", "BUILDING" })
    void theCurrentRevisionKeepsItsStructureState(String status) {
        UUID candidate = addBuild(status, 2, CURRENT_CHECKSUM, 1);

        assertThat(repository.latestStructureBuilds(TENANT, plan, "dev", List.of(model)))
            .containsEntry(model, new ModelReleaseProgressRepository.StructureBuild(candidate, status, null, "STRUCTURE_FAILED".equals(status) ? "FAILED" : null));
    }

    @Test
    void aDifferentChecksumIsNotCurrentStructureEvidence() {
        addBuild("STRUCTURE_READY", 2, OLD_CHECKSUM, 1);

        assertThat(repository.latestStructureBuilds(TENANT, plan, "dev", List.of(model))).isEmpty();
    }

    @Test
    void aLaterUpdateToAnOldBuildDoesNotHideCurrentRevisionEvidence() {
        UUID current = addBuild("STRUCTURE_READY", 2, CURRENT_CHECKSUM, 1);
        addBuild("STRUCTURE_FAILED", 1, OLD_CHECKSUM, 2);

        assertThat(repository.latestStructureBuilds(TENANT, plan, "dev", List.of(model)))
            .containsEntry(model, new ModelReleaseProgressRepository.StructureBuild(current, "STRUCTURE_READY", null));
    }

    @Test
    void withoutAnEnvironmentTheLatestStructureBuildOfAnyEnvironmentCounts() {
        addBuild("STRUCTURE_FAILED", 2, CURRENT_CHECKSUM, 1);
        UUID test = addBuild("STRUCTURE_READY", 2, CURRENT_CHECKSUM, 2, "test");

        assertThat(repository.latestStructureBuilds(TENANT, plan, null, List.of(model)))
            .containsEntry(model, new ModelReleaseProgressRepository.StructureBuild(test, "STRUCTURE_READY", null));
        assertThat(repository.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).status())
            .isEqualTo("STRUCTURE_FAILED");
    }

    @Test
    void completedReviewedBuildShowsHowItHandledExistingData() {
        UUID build = addBuild("STRUCTURE_READY", 2, CURRENT_CHECKSUM, 2);
        jdbc.update("update modeling_model_release_candidate_entry set reviewed_table='{\"mode\":\"RECREATE\"}' where candidate_id=?", build);
        assertThat(repository.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).message())
            .contains("重建为空表");
        jdbc.update("update modeling_model_release_candidate_entry set reviewed_table='{}' where candidate_id=?", build);
        assertThat(repository.latestStructureBuilds(TENANT, plan, "dev", List.of(model)).get(model).message())
            .contains("原有数据已保留");
    }

    private UUID addBuild(String status, int revision, String checksum, int second) {
        return addBuild(status, revision, checksum, second, "dev");
    }

    private UUID addBuild(String status, int revision, String checksum, int second, String environment) {
        UUID candidate = UUID.randomUUID();
        jdbc.update("insert into modeling_model_release_candidate values (?,?,?,?,?,?,now()+(? * interval '1 second'),?)",
            TENANT, candidate, plan, environment, "STRUCTURE_BUILD", status, second, "postgres");
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,?,?,?,?,?,?,?,?,null,?,?,'target_table')",
            TENANT, candidate, plan, model, revision, checksum, 4, CURRENT_CHECKSUM, "DBT_MANAGED",candidate,status);
        UUID run = UUID.randomUUID();
        UUID group = UUID.randomUUID();
        UUID invocation = UUID.randomUUID();
        String dispatchStatus = "STRUCTURE_READY".equals(status) ? "COMPLETED" : "STRUCTURE_FAILED".equals(status) ? "FAILED" : "SUBMITTED";
        jdbc.update("insert into modeling_materialization_dispatch values (?,?,?,?,?,?)", group, TENANT, candidate, 2, CURRENT_CHECKSUM, dispatchStatus);
        String pipelineStatus = "STRUCTURE_READY".equals(status) ? "BUILT" : "STRUCTURE_FAILED".equals(status) ? "FAILED" : "SUBMITTED";
        jdbc.update("insert into modeling_pipeline_run values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,now(),?)",
            run, TENANT, candidate, 2, group, model, revision, checksum, 4, CURRENT_CHECKSUM,
            "RELEASE_BUILD", pipelineStatus, null, invocation, CURRENT_CHECKSUM, "target_table", 1,candidate);
        if ("STRUCTURE_READY".equals(status)) {
            jdbc.update("insert into modeling_physical_relation_observation values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,now(),?)",
                UUID.randomUUID(), TENANT, run, candidate, 2, group, model, revision, checksum, 4, CURRENT_CHECKSUM,
                invocation, CURRENT_CHECKSUM, "RELEASE_BUILD", "target_table", "postgres", true, true, 1, null);
        }
        return candidate;
    }
}
