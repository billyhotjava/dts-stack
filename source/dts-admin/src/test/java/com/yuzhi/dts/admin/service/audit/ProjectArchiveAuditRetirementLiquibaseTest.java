package com.yuzhi.dts.admin.service.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.List;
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
class ProjectArchiveAuditRetirementLiquibaseTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    private static final String CHANGELOG = "config/liquibase/changelog/";
    private static final String RETIREMENT = CHANGELOG + "20261207_02_retire_project_archive_audit.xml";

    @Test
    void obsoleteActionsAndDictionaryAreDisabledWithTheirHistoryIntact() throws Exception {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        for (String file : List.of(
            "20251021-01_audit_resource_dictionary.xml",
            "20260319-01_audit_entry_schema.xml",
            "20260523-01_audit_action_catalog.xml",
            "20261206_02_project_archive_object_audit.xml",
            "20261207_01_mdm_business_audit.xml"
        )) {
            update(dataSource, CHANGELOG + file);
        }
        String actions = """
            SELECT id, action_code, operation_name, resource_type FROM audit_action_catalog
            WHERE source_system = 'platform'
              AND (resource_type = 'mdm.project-archive-definition' OR action_code = 'PLATFORM_MDM_TEMPLATES')
            ORDER BY id
            """;
        var savedActions = jdbc.queryForList(actions);
        assertThat(savedActions).hasSize(9);
        Long resourceId = jdbc.queryForObject("SELECT id FROM audit_resource_dictionary WHERE resource_key = 'mdm.project-archive-definition'", Long.class);
        Long historyId = jdbc.queryForObject("""
            INSERT INTO audit_entry (occurred_at, source_system, module_key, operation_code, operation_kind, result, actor_id)
            VALUES (CURRENT_TIMESTAMP, 'platform', 'governance.master-data', 'PLATFORM_MDM_PROJECT_PUBLISH', 'PUBLISH', 'SUCCESS', 'reviewer')
            RETURNING id
            """, Long.class);

        assertThat(new ClassPathResource("config/liquibase/master.xml").getContentAsString(StandardCharsets.UTF_8)).contains(RETIREMENT);
        update(dataSource, RETIREMENT);
        update(dataSource, RETIREMENT);

        assertThat(jdbc.queryForList(actions)).isEqualTo(savedActions);
        assertThat(jdbc.queryForObject("""
            SELECT count(*) FROM audit_action_catalog
            WHERE source_system = 'platform' AND enabled
              AND (resource_type = 'mdm.project-archive-definition' OR action_code = 'PLATFORM_MDM_TEMPLATES')
            """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT enabled FROM audit_resource_dictionary WHERE id = ?", Boolean.class, resourceId)).isFalse();
        assertThat(jdbc.queryForObject("SELECT operation_code FROM audit_entry WHERE id = ?", String.class, historyId))
            .isEqualTo("PLATFORM_MDM_PROJECT_PUBLISH");
        assertThat(jdbc.queryForObject("""
            SELECT enabled FROM audit_action_catalog WHERE source_system = 'platform' AND action_code = 'PLATFORM_MDM_DEFINITION_VIEW'
            """, Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT enabled FROM audit_resource_dictionary WHERE resource_key = 'mdm.business-definition'", Boolean.class)).isTrue();
    }

    private static void update(DriverManagerDataSource dataSource, String changelog) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try (var liquibase = new Liquibase(changelog, new ClassLoaderResourceAccessor(), database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
    }
}
