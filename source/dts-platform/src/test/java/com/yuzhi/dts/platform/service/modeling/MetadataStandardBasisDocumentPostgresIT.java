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

        UUID targetId = UUID.randomUUID();
        UUID docStdId = UUID.randomUUID();
        UUID attId = UUID.randomUUID();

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
        );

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
