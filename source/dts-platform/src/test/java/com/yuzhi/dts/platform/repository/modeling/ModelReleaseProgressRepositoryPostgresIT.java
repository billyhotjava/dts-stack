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
        jdbc.execute("create table modeling_model_release_candidate(tenant_id text,id uuid,plan_id uuid,environment text,origin text,status text,last_modified_date timestamptz)");
        jdbc.execute("create table modeling_model_release_candidate_entry(tenant_id text,candidate_id uuid,plan_id uuid,model_spec_id uuid,revision integer,checksum text)");
        jdbc.update("insert into modeling_model_spec values (?,?,?,?,?)", TENANT, model, plan, 2, CURRENT_CHECKSUM);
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
            .containsEntry(model, new ModelReleaseProgressRepository.StructureBuild(candidate, status));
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
            .containsEntry(model, new ModelReleaseProgressRepository.StructureBuild(current, "STRUCTURE_READY"));
    }

    private UUID addBuild(String status, int revision, String checksum, int second) {
        UUID candidate = UUID.randomUUID();
        jdbc.update("insert into modeling_model_release_candidate values (?,?,?,?,?,?,now()+(? * interval '1 second'))",
            TENANT, candidate, plan, "dev", "STRUCTURE_BUILD", status, second);
        jdbc.update("insert into modeling_model_release_candidate_entry values (?,?,?,?,?,?)",
            TENANT, candidate, plan, model, revision, checksum);
        return candidate;
    }
}
