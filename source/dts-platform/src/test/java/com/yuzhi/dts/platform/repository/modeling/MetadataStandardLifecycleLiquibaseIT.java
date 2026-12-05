package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class MetadataStandardLifecycleLiquibaseIT {

    private static final String BASE_CHANGELOG = "config/liquibase/changelog/20260201_01_metadata_standard.xml";
    private static final String VERSION_CHANGELOG =
        "config/liquibase/changelog/20260720_01_metadata_standard_owner_version.xml";
    private static final String SOURCE_SYSTEM_CHANGELOG =
        "config/liquibase/changelog/20260729_01_metadata_standard_source_system_nullable.xml";
    private static final String LIFECYCLE_CHANGELOG =
        "config/liquibase/changelog/20261205_02_metadata_standard_lifecycle.xml";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
        new PostgreSQLContainer<>("postgres:17.6")
            .withDatabaseName("metadata_standard_lifecycle_it")
            .withUsername("std_lifecycle_test")
            .withPassword("std_lifecycle_test");

    @Test
    void addsLifecycleColumnsVersionTableAndBackfillsBaselineSnapshots() throws Exception {
        try (ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor()) {
            for (String changelog : new String[] { BASE_CHANGELOG, VERSION_CHANGELOG, SOURCE_SYSTEM_CHANGELOG }) {
                try (Connection connection = POSTGRES.createConnection("")) {
                    connection.setAutoCommit(true);
                    Database database = DatabaseFactory.getInstance()
                        .findCorrectDatabaseImplementation(new JdbcConnection(connection));
                    try (Liquibase lb = new Liquibase(changelog, resources, database)) {
                        lb.update(new Contexts(), new LabelExpression());
                    }
                }
            }
            try (Connection connection = POSTGRES.createConnection(""); Statement st = connection.createStatement()) {
                connection.setAutoCommit(true);
                st.execute(
                    """
                    insert into metadata_standard (
                        id, field_name_cn, field_name_en, data_type, nullable,
                        domain, description, source_system, security_level, version,
                        created_by, created_date
                    ) values (
                        gen_random_uuid(), '手机号', 'mobile_no', 'VARCHAR', true,
                        '用户域', '11位手机号', 'CRM', 'INTERNAL', 2,
                        'admin', now()
                    )
                    """
                );
            }
            try (Connection connection = POSTGRES.createConnection("")) {
                connection.setAutoCommit(true);
                Database database = DatabaseFactory.getInstance()
                    .findCorrectDatabaseImplementation(new JdbcConnection(connection));
                try (Liquibase lifecycle = new Liquibase(LIFECYCLE_CHANGELOG, resources, database)) {
                    lifecycle.update(new Contexts(), new LabelExpression());
                }
            }
            try (
                Connection connection = POSTGRES.createConnection("");
                Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(
                    """
                    select s.status, v.version, v.action_type, v.field_name_en
                      from metadata_standard s
                      join metadata_standard_version v on v.standard_id = s.id
                     where s.field_name_en = 'mobile_no'
                    """
                )
            ) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("status")).isEqualTo("DRAFT");
                assertThat(rs.getInt("version")).isEqualTo(2);
                assertThat(rs.getString("action_type")).isEqualTo("BASELINE");
                assertThat(rs.getString("field_name_en")).isEqualTo("mobile_no");
            }
        }
    }
}
