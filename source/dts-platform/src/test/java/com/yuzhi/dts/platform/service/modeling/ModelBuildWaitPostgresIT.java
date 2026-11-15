package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.NewWait;
import java.sql.DriverManager;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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

/** Exercises legacy-wait retirement only in an explicitly supplied disposable f3_ database. */
@EnabledIfEnvironmentVariable(named = "DTS_F3_PG_URL", matches = ".+")
class ModelBuildWaitPostgresIT {
    private static final String TENANT = "review";
    private final UUID plan = UUID.randomUUID();
    private String url, user, password, schema;
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private ModelBuildWaitRepository waits;

    @BeforeEach
    void prepare() throws Exception {
        url = System.getenv("DTS_F3_PG_URL");
        user = System.getenv("DTS_F3_PG_USER");
        password = System.getenv("DTS_F3_PG_PASSWORD");
        schema = "qa_wait_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("select current_database()")) {
                result.next();
                assertThat(result.getString(1)).startsWith("f3_");
            }
            statement.execute("create schema " + schema);
        }
        dataSource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(dataSource);
        try (var connection = dataSource.getConnection(); var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            database.setLiquibaseSchemaName(schema);
            try (var liquibase = new Liquibase("config/liquibase/changelog/20261102_05_model_build_wait.xml", resources, database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
        waits = new ModelBuildWaitRepository(jdbc);
    }

    @AfterEach
    void cleanup() throws Exception {
        if (dataSource != null) {
            try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
                statement.execute("drop schema " + schema + " cascade");
            }
        }
    }

    @Test
    void retiresOnlyWaitingRequestsAndPreservesStartedCancelledAndDroppedFacts() {
        UUID waiting = register(TENANT, "dev");
        UUID started = register(TENANT, "dev");
        UUID cancelled = register(TENANT, "dev");
        UUID dropped = register(TENANT, "dev");
        UUID candidate = UUID.randomUUID();
        jdbc.update("update modeling_build_wait set status='STARTED',candidate_id=? where model_spec_id=?", candidate, started);
        jdbc.update("update modeling_build_wait set status='CANCELLED',outcome_code='CANCELLED_BY_USER' where model_spec_id=?", cancelled);
        jdbc.update("update modeling_build_wait set status='DROPPED',outcome_code='EXISTING_FAILURE' where model_spec_id=?", dropped);

        assertThat(retire()).isEqualTo(1);
        assertThat(state(waiting)).isEqualTo("DROPPED");
        assertThat(code(waiting)).isEqualTo(ModelBuildWaitService.EXPLICIT_ACTION_CODE);
        assertThat(state(started)).isEqualTo("STARTED");
        assertThat(jdbc.queryForObject("select candidate_id from modeling_build_wait where model_spec_id=?", UUID.class, started)).isEqualTo(candidate);
        assertThat(code(cancelled)).isEqualTo("CANCELLED_BY_USER");
        assertThat(code(dropped)).isEqualTo("EXISTING_FAILURE");
        assertThat(retire()).isZero();
    }

    @Test
    void respectsTheBatchBoundAcrossTenantsAndEnvironments() {
        for (int i = 0; i < 105; i++) register(i % 2 == 0 ? TENANT : "other", i % 3 == 0 ? "prod" : "dev");
        assertThat(retire()).isEqualTo(100);
        assertThat(count("WAITING")).isEqualTo(5);
        assertThat(retire()).isEqualTo(5);
        assertThat(count("DROPPED")).isEqualTo(105);
    }

    @Test
    void skipsALockedPendingRequestAndRetiresItOnTheNextTick() throws Exception {
        UUID locked = register(TENANT, "dev");
        UUID free = register(TENANT, "dev");
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("select id from modeling_build_wait where model_spec_id=? for update")) {
                statement.setObject(1, locked);
                try (var result = statement.executeQuery()) { assertThat(result.next()).isTrue(); }
            }
            var executor = Executors.newSingleThreadExecutor();
            try {
                assertThat(executor.submit(this::retire).get(5, TimeUnit.SECONDS)).isEqualTo(1);
            } finally {
                executor.shutdownNow();
            }
            assertThat(state(free)).isEqualTo("DROPPED");
            assertThat(state(locked)).isEqualTo("WAITING");
            connection.rollback();
        }
        assertThat(retire()).isEqualTo(1);
    }

    @Test
    void aConcurrentCancellationRemainsCancelledAfterRetirement() throws Exception {
        UUID model = register(TENANT, "dev");
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("update modeling_build_wait set status='CANCELLED',outcome_code='CANCELLED_BY_USER' where model_spec_id=?")) {
                statement.setObject(1, model);
                assertThat(statement.executeUpdate()).isEqualTo(1);
            }
            assertThat(retire()).isZero();
            connection.commit();
        }
        assertThat(retire()).isZero();
        assertThat(state(model)).isEqualTo("CANCELLED");
        assertThat(code(model)).isEqualTo("CANCELLED_BY_USER");
    }

    private UUID register(String tenant, String environment) {
        UUID model = UUID.randomUUID();
        waits.register(tenant, plan, environment, "WITH_MISSING_UPSTREAMS", "maintainer", null, List.of(new NewWait(model, 1, 1)));
        return model;
    }

    private int retire() {
        return waits.retireAutomaticTrials(100, ModelBuildWaitService.EXPLICIT_ACTION_CODE, ModelBuildWaitService.EXPLICIT_ACTION_MESSAGE);
    }

    private String state(UUID model) {
        return jdbc.queryForObject("select status from modeling_build_wait where model_spec_id=?", String.class, model);
    }

    private String code(UUID model) {
        return jdbc.queryForObject("select outcome_code from modeling_build_wait where model_spec_id=?", String.class, model);
    }

    private int count(String status) {
        return jdbc.queryForObject("select count(*) from modeling_build_wait where status=?", Integer.class, status);
    }
}
