package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;

import java.sql.*;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ModelSpecUnboundDraftPostgresTest {
    private static final String CHANGELOG = "config/liquibase/changelog/20261016_01_model_spec_unbound_draft.xml";
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");
    private JdbcTemplate jdbc;
    private DriverManagerDataSource dataSource;

    @BeforeEach
    void baseline() {
        dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("drop table if exists databasechangeloglock, databasechangelog, modeling_model_spec cascade");
        jdbc.execute("""
            create table modeling_model_spec (
                id uuid primary key, contract_version int not null, plan_id uuid not null, domain_id uuid,
                model_type text not null, implementation_mode text not null, status text not null,
                current_checksum text, idempotency_key text, idempotency_request_hash text,
                idempotency_response_snapshot jsonb, dimension_definition_id uuid, dimension_definition_revision int
            );
            alter table modeling_model_spec add constraint ck_model_spec_v2_identity check (
                contract_version = 2 and plan_id is not null and domain_id is not null
                and status in ('DRAFT','DESIGNING','VALIDATING','READY_TO_PUBLISH','PUBLISHED','ARCHIVED')
                and current_checksum ~ '^[0-9a-f]{64}$' and idempotency_key is not null and btrim(idempotency_key) <> ''
                and idempotency_request_hash ~ '^[0-9a-f]{64}$' and idempotency_response_snapshot is not null
                and jsonb_typeof(idempotency_response_snapshot) = 'object'
            );
            alter table modeling_model_spec add constraint ck_model_spec_dimension_definition_ref check (
                contract_version = 2 and (
                    (model_type = 'DIMENSION' and dimension_definition_id is not null and dimension_definition_revision is not null)
                    or (model_type <> 'DIMENSION' and dimension_definition_id is null and dimension_definition_revision is null)
                )
            );
            """);
        insert("FACT", "DRAFT", UUID.randomUUID(), null, null);
    }

    @Test
    void persistsAllUnboundDbtDraftTypesWithoutRewritingExistingModels() throws Exception {
        applyIfPresent();
        for (String type : new String[]{"SOURCE", "DIMENSION", "FACT", "SUMMARY", "APPLICATION"}) {
            assertThatCode(() -> insert(type, "DRAFT", null, null, null))
                .as("A %s draft must persist without domain mapping", type).doesNotThrowAnyException();
        }
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec where domain_id is null", Integer.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec where domain_id is not null and current_checksum = repeat('a',64)", Integer.class)).isEqualTo(1);
        try (var stream = getClass().getClassLoader().getResourceAsStream("config/liquibase/master.xml")) {
            assertThat(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                .contains("20261016_01_model_spec_unbound_draft.xml");
        }
    }

    @Test
    void incompletePublishedModelsAndPartiallyPinnedDefinitionsRemainInvalid() throws Exception {
        applyIfPresent();
        assertThatThrownBy(() -> insert("FACT", "PUBLISHED", null, null, null)).hasMessageContaining("ck_model_spec_v2_identity");
        assertThatThrownBy(() -> insert("DIMENSION", "DRAFT", null, UUID.randomUUID(), null))
            .hasMessageContaining("ck_model_spec_dimension_definition_ref");
        assertThatThrownBy(() -> insert("DIMENSION", "DRAFT", UUID.randomUUID(), null, null))
            .hasMessageContaining("ck_model_spec_dimension_definition_ref");
        assertThatThrownBy(() -> insert("FACT", "DRAFT", null, UUID.randomUUID(), 2))
            .hasMessageContaining("ck_model_spec_dimension_definition_ref");
    }

    @Test
    void rollbackPreservesUnboundRowsAndRestoresTheOriginalConstraintsOnlyWhenCompatible() throws Exception {
        applyIfPresent();
        UUID id = insert("DIMENSION", "DRAFT", null, null, null);
        assertThatThrownBy(() -> migrate(true)).hasStackTraceContaining("ROLLBACK_BLOCKED_UNBOUND_MODEL_DRAFTS");
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec where id = ?", Integer.class, id)).isEqualTo(1);
        jdbc.update("delete from modeling_model_spec where id = ?", id);
        migrate(true);
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_spec", Integer.class)).isEqualTo(1);
        assertThatThrownBy(() -> insert("SOURCE", "DRAFT", null, null, null)).hasMessageContaining("ck_model_spec_v2_identity");
    }

    private void applyIfPresent() throws Exception {
        // Before the fix, execute against the actual old CHECK rules so RED is a persistence failure.
        if (getClass().getClassLoader().getResource(CHANGELOG) != null) migrate(false);
    }

    private void migrate(boolean rollback) throws Exception {
        try (var connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase(CHANGELOG, new ClassLoaderResourceAccessor(), database)) {
                if (rollback) liquibase.rollback(2, "");
                else liquibase.update(new Contexts());
            }
        }
    }

    private UUID insert(String type, String status, UUID domain, UUID definition, Integer definitionRevision) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            insert into modeling_model_spec(id,contract_version,plan_id,domain_id,model_type,implementation_mode,status,
                current_checksum,idempotency_key,idempotency_request_hash,idempotency_response_snapshot,
                dimension_definition_id,dimension_definition_revision)
            values (?,2,?,?,?,?,?,repeat('a',64),?,repeat('b',64),'{}'::jsonb,?,?)
            """, id, UUID.randomUUID(), domain, type, "DBT_MANAGED", status, id.toString(), definition, definitionRevision);
        return id;
    }
}
