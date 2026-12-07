package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.util.UUID;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Verifies {@code 20261208_01_metadata_standard_basis_document.xml} Liquibase migration,
 * idempotency, unique constraints, and {@code basis_documents_json} column on real PostgreSQL 17.6.
 */
@Testcontainers
class MetadataStandardBasisDocumentPostgresIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @Test
    void migratesBasisDocumentTableAndVersionSnapshotColumnIdempotentlyOnPostgres17() throws Exception {
        String schema = "ms_basis_doc_" + UUID.randomUUID().toString().replace("-", "");
        try (var conn = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            conn.createStatement().execute("create schema " + schema);
        }

        DriverManagerDataSource ds = new DriverManagerDataSource(
            POSTGRES.getJdbcUrl() + "&currentSchema=" + schema,
            POSTGRES.getUsername(),
            POSTGRES.getPassword()
        );
        JdbcTemplate jdbc = new JdbcTemplate(ds);

        // Minimal prerequisite table for 20261205_02_metadata_standard_lifecycle.xml
        jdbc.execute(
            """
            create table metadata_standard (
                id uuid primary key,
                field_name_cn varchar(128) not null,
                field_name_en varchar(128) not null,
                data_type varchar(64) not null,
                data_length int,
                data_precision int,
                data_scale int,
                nullable boolean not null default true,
                domain varchar(64) not null,
                description varchar(2048) not null,
                source_system varchar(64),
                code_set varchar(128),
                default_value varchar(256),
                is_pk boolean,
                security_level varchar(32) not null default 'INTERNAL',
                version int not null default 1,
                created_by varchar(64),
                created_date timestamp,
                last_modified_by varchar(64),
                last_modified_date timestamp
            )
            """
        );

        runChangelog(ds, schema, "classpath:config/liquibase/changelog/20261205_02_metadata_standard_lifecycle.xml");
        runChangelog(ds, schema, "classpath:config/liquibase/changelog/20261208_01_metadata_standard_basis_document.xml");
        // Re-running must be idempotent via preConditions
        runChangelog(ds, schema, "classpath:config/liquibase/changelog/20261208_01_metadata_standard_basis_document.xml");
        runChangelog(ds, schema, "classpath:config/liquibase/changelog/20261208_02_basis_document_target_key.xml");
        runChangelog(ds, schema, "classpath:config/liquibase/changelog/20261208_02_basis_document_target_key.xml");

        UUID targetId = UUID.randomUUID();
        UUID docStdId = UUID.randomUUID();
        UUID attId = UUID.randomUUID();

        jdbc.update(
            """
            insert into metadata_standard_basis_document
                (id, standard_type, target_standard_id, target_standard_key, document_standard_id, basis_attachment_id, basis_version, created_by)
            values (?, 'ELEMENT', ?, ?, ?, ?, 'v1', 'tester')
            """,
            UUID.randomUUID(),
            targetId,
            targetId.toString(),
            docStdId,
            attId
        );

        // Verify CODE_SET rows persist target_standard_key alongside deterministic UUID
        UUID codeSetUuid = com.yuzhi.dts.platform.domain.modeling.MetadataStandardBasisDocument.deterministicCodeSetId("GB_GENDER");
        jdbc.update(
            """
            insert into metadata_standard_basis_document
                (id, standard_type, target_standard_id, target_standard_key, document_standard_id, basis_attachment_id, basis_version, created_by)
            values (?, 'CODE_SET', ?, 'GB_GENDER', ?, ?, 'v1', 'tester')
            """,
            UUID.randomUUID(),
            codeSetUuid,
            docStdId,
            attId
        );
        String persistedKey = jdbc.queryForObject(
            "select target_standard_key from metadata_standard_basis_document where standard_type = 'CODE_SET' and target_standard_id = ?",
            String.class,
            codeSetUuid
        );
        assertThat(persistedKey).isEqualTo("GB_GENDER");

        // Verify ModelSpecRepository JSONB standard_bindings queries against real PostgreSQL 17.6
        jdbc.execute(
            """
            create table modeling_model_spec (
                id uuid primary key,
                tenant_id varchar(64),
                plan_id uuid,
                name varchar(255),
                layer varchar(32),
                model_type varchar(32),
                status varchar(32),
                contract_version int not null default 2,
                import_reset_id uuid,
                standard_bindings jsonb
            )
            """
        );
        UUID modelId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        jdbc.update(
            """
            insert into modeling_model_spec
                (id, tenant_id, plan_id, name, layer, model_type, status, contract_version, standard_bindings)
            values (?, 'default', ?, 'dwd_person', 'DWD', 'FACT', 'PUBLISHED', 2, cast(? as jsonb))
            """,
            modelId,
            planId,
            "[{\"fieldName\":\"gender_code\",\"standardElementId\":\"" + targetId + "\",\"referenceCode\":\"GB_GENDER\"}]"
        );
        com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository specRepo =
            new com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository(jdbc, new com.fasterxml.jackson.databind.ObjectMapper());
        var elemMatches = specRepo.findActiveModelsBindingStandardElement(targetId);
        assertThat(elemMatches).hasSize(1);
        assertThat(elemMatches.get(0).modelSpecId()).isEqualTo(modelId);
        assertThat(elemMatches.get(0).fieldNames()).isEqualTo("gender_code");

        var codeMatches = specRepo.findActiveModelsBindingReferenceCode(java.util.List.of("gb_gender"));
        assertThat(codeMatches).hasSize(1);
        assertThat(codeMatches.get(0).name()).isEqualTo("dwd_person");

        assertThatThrownBy(() ->
                jdbc.update(
                    """
                    insert into metadata_standard_basis_document
                        (id, standard_type, target_standard_id, document_standard_id, basis_attachment_id, basis_version, created_by)
                    values (?, 'ELEMENT', ?, ?, ?, 'v1', 'tester')
                    """,
                    UUID.randomUUID(),
                    targetId,
                    docStdId,
                    attId
                )
            )
            .isInstanceOf(DuplicateKeyException.class);

        Integer colCount = jdbc.queryForObject(
            """
            select count(*)
              from information_schema.columns
             where table_schema = ?
               and table_name = 'metadata_standard_version'
               and column_name = 'basis_documents_json'
            """,
            Integer.class,
            schema
        );
        assertThat(colCount).isEqualTo(1);
    }

    private static void runChangelog(DriverManagerDataSource ds, String schema, String changelogPath) throws Exception {
        SpringLiquibase liquibase = new SpringLiquibase();
        liquibase.setDataSource(ds);
        liquibase.setDefaultSchema(schema);
        liquibase.setLiquibaseSchema(schema);
        liquibase.setChangeLog(changelogPath);
        liquibase.setResourceLoader(new DefaultResourceLoader());
        liquibase.afterPropertiesSet();
    }
}
