package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelSpecImportStagedPackageRepository.StagedPackage;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** S106 F4-T01: staged packages are actor-scoped, expire, and are trimmed per actor. */
@Testcontainers
class ModelSpecImportStagedPackageRepositoryIT {

    private static final String CHANGELOG = "config/liquibase/changelog/20261018_01_model_import_staged_package.xml";
    private static final Instant NOW = Instant.parse("2026-10-18T08:00:00Z");
    private static final String CHECKSUM = "a".repeat(64);

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.4")
        .withDatabaseName("model_import_staging_it")
        .withUsername("model_import_staging_test")
        .withPassword("model_import_staging_test");

    private JdbcTemplate jdbc;
    private ModelSpecImportStagedPackageRepository repository;

    @BeforeAll
    static void migrate() throws Exception {
        try (ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor(); Connection connection = POSTGRES.createConnection("")) {
            connection.setAutoCommit(true);
            Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (Liquibase liquibase = new Liquibase(CHANGELOG, resources, database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.update("delete from modeling_model_spec_import_staged_package");
        repository = new ModelSpecImportStagedPackageRepository(jdbc);
    }

    @Test
    void onlyTheInspectingActorOfTheTenantReadsAnUnexpiredPackage() {
        StagedPackage staged = staged("tenant-a", "alice", NOW, NOW.plus(Duration.ofMinutes(30)));
        repository.save(staged);

        assertThat(repository.findActive(staged.id(), "tenant-a", "alice", NOW.plusSeconds(60)))
            .get()
            .satisfies(found -> {
                assertThat(found.packageJson()).contains("\"packageId\"");
                assertThat(found.packageChecksum()).isEqualTo(CHECKSUM);
            });
        assertThat(repository.findActive(staged.id(), "tenant-a", "bob", NOW)).isEmpty();
        assertThat(repository.findActive(staged.id(), "tenant-b", "alice", NOW)).isEmpty();
        assertThat(repository.findActive(staged.id(), "tenant-a", "alice", NOW.plus(Duration.ofMinutes(30)))).isEmpty();
    }

    @Test
    void trimsAnActorsOlderPackagesWithoutTouchingOtherActors() {
        StagedPackage oldest = staged("tenant-a", "alice", NOW, NOW.plus(Duration.ofHours(1)));
        StagedPackage middle = staged("tenant-a", "alice", NOW.plusSeconds(1), NOW.plus(Duration.ofHours(1)));
        StagedPackage newest = staged("tenant-a", "alice", NOW.plusSeconds(2), NOW.plus(Duration.ofHours(1)));
        StagedPackage other = staged("tenant-a", "bob", NOW, NOW.plus(Duration.ofHours(1)));
        repository.save(oldest);
        repository.save(middle);
        repository.save(newest);
        repository.save(other);

        assertThat(repository.trimActorPackages("tenant-a", "alice", 2)).isEqualTo(1);

        assertThat(repository.findActive(oldest.id(), "tenant-a", "alice", NOW)).isEmpty();
        assertThat(repository.findActive(middle.id(), "tenant-a", "alice", NOW)).isPresent();
        assertThat(repository.findActive(newest.id(), "tenant-a", "alice", NOW)).isPresent();
        assertThat(repository.findActive(other.id(), "tenant-a", "bob", NOW)).isPresent();
    }

    @Test
    void deletesExpiredPackagesAndRejectsMalformedRows() {
        StagedPackage expired = staged("tenant-a", "alice", NOW, NOW.plusSeconds(10));
        StagedPackage live = staged("tenant-a", "alice", NOW, NOW.plus(Duration.ofHours(1)));
        repository.save(expired);
        repository.save(live);

        assertThat(repository.deleteExpired(NOW.plusSeconds(10))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec_import_staged_package", Integer.class)).isEqualTo(1);

        assertThatThrownBy(() ->
            repository.save(
                new StagedPackage(UUID.randomUUID(), "tenant-a", "alice", "not-a-checksum", "{}", 2, NOW, NOW.plusSeconds(60))
            )
        )
            .hasRootCauseInstanceOf(SQLException.class);
        assertThatThrownBy(() ->
            repository.save(new StagedPackage(UUID.randomUUID(), "tenant-a", "alice", CHECKSUM, "[]", 2, NOW, NOW.plusSeconds(60)))
        )
            .hasRootCauseInstanceOf(SQLException.class);
    }

    private static StagedPackage staged(String tenantId, String actorId, Instant createdAt, Instant expiresAt) {
        String json = "{\"packageId\":\"pkg." + UUID.randomUUID() + "\"}";
        return new StagedPackage(UUID.randomUUID(), tenantId, actorId, CHECKSUM, json, json.length(), createdAt, expiresAt);
    }
}
