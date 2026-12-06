package com.yuzhi.dts.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.PortalMenu;
import com.yuzhi.dts.admin.domain.PortalMenuVisibility;
import com.yuzhi.dts.admin.repository.PortalMenuRepository;
import com.yuzhi.dts.admin.repository.PortalMenuVisibilityRepository;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.liquibase.LiquibaseAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.AuditorAware;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@DataJpaTest(
    properties = {
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.liquibase.change-log=classpath:config/liquibase/master.xml",
        "spring.jpa.properties.hibernate.default_schema=public",
        "spring.datasource.hikari.maximum-pool-size=4",
    }
)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(
    {
        DataSourceAutoConfiguration.class,
        HibernateJpaAutoConfiguration.class,
        LiquibaseAutoConfiguration.class,
        PortalMenuDataFillingUpgradePostgresIT.AuditingConfig.class,
    }
)
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Timeout(60)
class PortalMenuDataFillingUpgradePostgresIT {

    private static final String UPGRADE_03 = "config/liquibase/changelog/20261202_03_portal_menu_data_filling_upgrade.xml";
    private static final String COMPAT_04 = "config/liquibase/changelog/20261202_04_portal_menu_data_filling_compat.xml";
    private static final String CANONICAL_META =
        "{\"key\":\"dataFilling\",\"sectionKey\":\"resource\",\"entryKey\":\"dataFilling\"," +
        "\"titleKey\":\"sys.nav.portal.resourceDataFilling\",\"title\":\"数据填报\"," +
        "\"icon\":\"solar:clipboard-list-bold-duotone\",\"externalLink\":\"/foundation/data-sources/filling\"}";

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
        DockerImageName.parse(System.getProperty("dts.test.postgres-image", "postgres:17.6")).asCompatibleSubstituteFor("postgres")
    );

    @DynamicPropertySource
    static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    @EnableJpaAuditing(auditorAwareRef = "dataFillingUpgradeTestAuditor")
    static class AuditingConfig {

        @Bean
        AuditorAware<String> dataFillingUpgradeTestAuditor() {
            return () -> Optional.of("upgrade-test");
        }
    }

    @Autowired
    private PortalMenuRepository menuRepository;

    @Autowired
    private PortalMenuVisibilityRepository visibilityRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<String> createdSchemas = new ArrayList<>();

    @AfterEach
    void cleanupSchemas() throws Exception {
        for (String schema : createdSchemas) {
            try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
                statement.execute("drop schema if exists " + schema + " cascade");
            }
        }
        createdSchemas.clear();
    }

    @Test
    void upgradesHistorical03DatabaseReconcilesMenuShiftsSiblingsMirrorsVisibilityAndSyncsSequences() throws Exception {
        String schema = createIsolatedSchema(true, true);
        executeInSchema(
            schema,
            """
                insert into portal_menu (id, name, path, component, sort_order, metadata, parent_id, deleted, created_by, last_modified_by) values
                (10, 'sys.nav.portal.dataIntegration', 'resource', null, 2, '{"key":"resource","titleKey":"sys.nav.portal.dataIntegration"}', null, false, 'seed', 'seed'),
                (14, 'sys.nav.portal.resourceFileAccess', 'resource/file-access', '/pages/foundation/access/FileAccessPage', 4, '{"key":"fileAccess","sectionKey":"resource","entryKey":"fileAccess","titleKey":"sys.nav.portal.resourceFileAccess"}', 10, false, 'seed', 'seed'),
                (15, 'sys.nav.portal.resourceAccessDefaults', 'resource/access-defaults', '/pages/foundation/access/AccessDefaultsPage', 5, '{"key":"accessDefaults","sectionKey":"resource","entryKey":"accessDefaults","titleKey":"sys.nav.portal.resourceAccessDefaults"}', 10, false, 'seed', 'seed'),
                (16, 'sys.nav.portal.resourceRuntime', 'resource/runtime', '/pages/foundation/access/RuntimePage', 6, '{"key":"runtime","sectionKey":"resource","entryKey":"runtime","titleKey":"sys.nav.portal.resourceRuntime"}', 10, false, 'seed', 'seed'),
                (99, 'sys.nav.portal.resourceDataFilling', 'data-filling', null, 45, '{"key":"dataFilling","titleKey":"sys.nav.portal.resourceDataFilling"}', 10, false, 'system', 'system');
                insert into portal_menu_visibility (id, menu_id, role_code, permission_code, data_level, created_by, last_modified_by) values
                (1, 14, 'ROLE_DEPT_DATA_OWNER', null, 'INTERNAL', 'seed', 'seed'),
                (2, 14, 'ROLE_OP_ADMIN', 'file.read', 'CONFIDENTIAL', 'seed', 'seed'),
                (3, 99, 'ROLE_DEPT_DATA_OWNER', null, 'INTERNAL', 'system', 'system');
                select setval(pg_get_serial_sequence('portal_menu', 'id'), 1, true);
                select setval('portal_menu_seq', 1, true);
                select setval('portal_menu_visibility_seq', 1, true);
                """
        );

        // Pre-seed legacy databasechangelog entry for 20261202-03 with a historical checksum
        runLiquibase(schema, UPGRADE_03);
        executeInSchema(
            schema,
            "update databasechangelog set md5sum = '9:00000000000000000000000000000000' where id = '20261202-03-portal-menu-data-filling-upgrade'"
        );

        // Re-running 03 + running 04 must succeed cleanly despite historical 03 md5sum
        runLiquibase(schema, UPGRADE_03);
        runLiquibase(schema, COMPAT_04);

        // Verify reconciled dataFilling row kept id=99 and got canonical attributes
        String path = querySingleString(schema, "select path from portal_menu where id = 99");
        String component = querySingleString(schema, "select component from portal_menu where id = 99");
        int sortOrder = querySingleInt(schema, "select sort_order from portal_menu where id = 99");
        String metadata = querySingleString(schema, "select metadata from portal_menu where id = 99");
        assertThat(path).isEqualTo("resource/data-filling");
        assertThat(component).isEqualTo("/pages/foundation/access/DataFillingPage");
        assertThat(sortOrder).isEqualTo(5);
        JsonNode metaJson = objectMapper.readTree(metadata);
        assertThat(metaJson).isEqualTo(objectMapper.readTree(CANONICAL_META));

        // Verify sibling sort orders shifted to 6 and 7
        assertThat(querySingleInt(schema, "select sort_order from portal_menu where id = 15")).isEqualTo(6);
        assertThat(querySingleInt(schema, "select sort_order from portal_menu where id = 16")).isEqualTo(7);

        // Verify visibility deduplicated (no duplicate ROLE_DEPT_DATA_OWNER + null + INTERNAL) and missing tuple mirrored
        assertThat(querySingleInt(schema, "select count(*) from portal_menu_visibility where menu_id = 99")).isEqualTo(2);
        assertThat(
            querySingleInt(
                schema,
                "select count(*) from portal_menu_visibility where menu_id = 99 and role_code = 'ROLE_OP_ADMIN' and permission_code = 'file.read' and data_level = 'CONFIDENTIAL'"
            )
        ).isEqualTo(1);

        // Verify sequences synced -> omitted-id insert on portal_menu and nextval('portal_menu_visibility_seq') succeed
        executeInSchema(
            schema,
            """
                insert into portal_menu (name, path, sort_order, parent_id, deleted, security_level)
                values ('test.menu', 'resource/test-menu', 99, 10, false, 'GENERAL');
                insert into portal_menu_visibility (id, menu_id, role_code, data_level)
                values (nextval('portal_menu_visibility_seq'), 99, 'ROLE_TEST_AFTER_UPGRADE', 'INTERNAL');
                """
        );
        assertThat(querySingleInt(schema, "select count(*) from portal_menu where path = 'resource/test-menu'")).isEqualTo(1);
        assertThat(
            querySingleInt(schema, "select count(*) from portal_menu_visibility where role_code = 'ROLE_TEST_AFTER_UPGRADE'")
        ).isEqualTo(1);

        // Verify idempotent re-execution of 20261202_04 forward SQL causes zero duplicate rows or drift
        int menuCountBefore = querySingleInt(schema, "select count(*) from portal_menu");
        int visCountBefore = querySingleInt(schema, "select count(*) from portal_menu_visibility");
        executeForwardSqlDirectly(schema, COMPAT_04);
        assertThat(querySingleInt(schema, "select count(*) from portal_menu")).isEqualTo(menuCountBefore);
        assertThat(querySingleInt(schema, "select count(*) from portal_menu_visibility")).isEqualTo(visCountBefore);
        assertThat(querySingleInt(schema, "select sort_order from portal_menu where id = 15")).isEqualTo(6);
        assertThat(querySingleInt(schema, "select sort_order from portal_menu where id = 16")).isEqualTo(7);
    }

    @Test
    void compat04ElseBranchWithoutVisibilitySeqSyncsSerialSequenceAndAvoidsPkCollision() throws Exception {
        // Create schema WITHOUT portal_menu_visibility_seq, WITH portal_menu_visibility(id bigserial primary key)
        String schema = createIsolatedSchema(false, true);
        executeInSchema(
            schema,
            """
                insert into portal_menu (id, name, path, sort_order, metadata, parent_id, deleted, created_by, last_modified_by) values
                (10, 'sys.nav.portal.dataIntegration', 'resource', 2, '{"key":"resource","titleKey":"sys.nav.portal.dataIntegration"}', null, false, 'seed', 'seed'),
                (14, 'sys.nav.portal.resourceFileAccess', 'resource/file-access', 4, '{"key":"fileAccess","sectionKey":"resource","entryKey":"fileAccess","titleKey":"sys.nav.portal.resourceFileAccess"}', 10, false, 'seed', 'seed'),
                (99, 'sys.nav.portal.resourceDataFilling', 'resource/data-filling', 5, '{"key":"dataFilling","sectionKey":"resource","entryKey":"dataFilling","titleKey":"sys.nav.portal.resourceDataFilling"}', 10, false, 'system', 'system');
                insert into portal_menu_visibility (id, menu_id, role_code, permission_code, data_level, created_by, last_modified_by) values
                (1, 14, 'ROLE_DEPT_DATA_OWNER', null, 'INTERNAL', 'seed', 'seed'),
                (2, 14, 'ROLE_OP_ADMIN', 'file.read', 'CONFIDENTIAL', 'seed', 'seed');
                select setval(pg_get_serial_sequence('portal_menu_visibility', 'id'), 2, true);
                """
        );

        runLiquibase(schema, COMPAT_04);

        // ELSE branch wrote 2 rows with explicit id=3 and id=4
        int maxVisId = querySingleInt(schema, "select max(id) from portal_menu_visibility");
        assertThat(maxVisId).isEqualTo(4);

        // Verify nextval > MAX(id) AND omitted-id insert succeeds with zero PK collision
        long nextSeqVal = querySingleLong(
            schema,
            "select nextval(pg_get_serial_sequence('portal_menu_visibility', 'id'))"
        );
        assertThat(nextSeqVal).isGreaterThan(maxVisId);

        executeInSchema(
            schema,
            """
                insert into portal_menu_visibility (menu_id, role_code, permission_code, data_level)
                values (99, 'ROLE_OMITTED_ID_INSERT', null, 'INTERNAL')
                """
        );
        assertThat(
            querySingleInt(schema, "select count(*) from portal_menu_visibility where role_code = 'ROLE_OMITTED_ID_INSERT'")
        ).isEqualTo(1);
    }

    @Test
    void compat04ChecksumRemainsCompatibleWithAlreadyUpgradedDatabase() throws Exception {
        String schema = createIsolatedSchema(true, true);
        executeInSchema(
            schema,
            """
                insert into portal_menu (id, name, path, sort_order, metadata, parent_id, deleted, created_by, last_modified_by) values
                (10, 'sys.nav.portal.dataIntegration', 'resource', 2, '{"key":"resource","titleKey":"sys.nav.portal.dataIntegration"}', null, false, 'seed', 'seed'),
                (14, 'sys.nav.portal.resourceFileAccess', 'resource/file-access', 4, '{"key":"fileAccess","sectionKey":"resource","entryKey":"fileAccess","titleKey":"sys.nav.portal.resourceFileAccess"}', 10, false, 'seed', 'seed');
                """
        );

        runLiquibase(schema, COMPAT_04);
        executeInSchema(
            schema,
            "update databasechangelog set md5sum = '9:11111111111111111111111111111111' where id = '20261202-04-portal-menu-data-filling-compat'"
        );

        // Re-validating/updating Liquibase against historical MD5 must pass with <validCheckSum>ANY</validCheckSum>
        runLiquibase(schema, COMPAT_04);
        assertThat(
            querySingleInt(schema, "select count(*) from databasechangelog where id = '20261202-04-portal-menu-data-filling-compat'")
        ).isEqualTo(1);
    }

    @Test
    void jpaEntitySequenceAlignmentOnFullMasterXml() throws Exception {
        // 1. Confirm master.xml executed both 20261202-03 and 20261202-04
        Integer changelogCount = jdbcTemplate.queryForObject(
            "select count(*) from databasechangelog where id in ('20261202-03-portal-menu-data-filling-upgrade', '20261202-04-portal-menu-data-filling-compat')",
            Integer.class
        );
        assertThat(changelogCount).isEqualTo(2);

        // 2. Push portal_menu_visibility max ID past sequence_generator (default 1050) and re-run 20261202_04 forward SQL
        //    to verify sequence_generator advances past MAX(id) so JPA saveAndFlush never collides.
        Long targetHighId = 1200L;
        jdbcTemplate.execute(
            """
                insert into portal_menu_visibility (id, menu_id, role_code, permission_code, data_level, created_by, created_date, last_modified_by, last_modified_date)
                select 1200, id, 'ROLE_HIGH_WATERMARK_TEST', null, 'INTERNAL', 'test', now(), 'test', now()
                  from portal_menu
                 where deleted = false
                 order by id asc
                 limit 1
                """
        );
        jdbcTemplate.execute("select setval('sequence_generator', 1050, false)");
        executeForwardSqlDirectly("public", COMPAT_04);

        Long nextSeq = jdbcTemplate.queryForObject("select nextval('sequence_generator')", Long.class);
        assertThat(nextSeq).isGreaterThanOrEqualTo(targetHighId);

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(status -> {
            PortalMenu parent = menuRepository.findAll().stream().findFirst().orElseThrow();
            PortalMenu newMenu = new PortalMenu();
            newMenu.setName("sys.nav.portal.testJpaAlignment");
            newMenu.setPath("resource/test-jpa-alignment-" + UUID.randomUUID().toString().substring(0, 8));
            newMenu.setComponent("/pages/foundation/access/DataFillingPage");
            newMenu.setSortOrder(99);
            newMenu.setParent(parent);
            PortalMenu savedMenu = menuRepository.saveAndFlush(newMenu);
            assertThat(savedMenu.getId()).isNotNull();

            PortalMenuVisibility vis = new PortalMenuVisibility();
            vis.setMenu(savedMenu);
            vis.setRoleCode("ROLE_JPA_ALIGNMENT_TEST");
            vis.setDataLevel("INTERNAL");
            PortalMenuVisibility savedVis = visibilityRepository.saveAndFlush(vis);
            assertThat(savedVis.getId()).isNotNull();
            entityManager.flush();

            // Clean up synthetic test rows from shared public schema
            visibilityRepository.delete(savedVis);
            menuRepository.delete(savedMenu);
        });
        jdbcTemplate.execute("delete from portal_menu_visibility where role_code = 'ROLE_HIGH_WATERMARK_TEST'");
    }

    private String createIsolatedSchema(boolean withVisibilitySeq, boolean visibilitySerialId) throws Exception {
        String schema = "portal_menu_df_upgrade_" + UUID.randomUUID().toString().replace("-", "");
        createdSchemas.add(schema);
        String idCol = visibilitySerialId ? "id bigserial primary key," : "id bigint primary key,";
        try (Connection connection = openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("create schema " + schema);
            statement.execute(
                """
                    create table %s.portal_menu (
                        id bigserial primary key,
                        name varchar(255) not null,
                        path varchar(500),
                        component varchar(255),
                        sort_order integer,
                        metadata text,
                        parent_id bigint,
                        deleted boolean not null default false,
                        created_by varchar(100),
                        created_date timestamp,
                        last_modified_by varchar(100),
                        last_modified_date timestamp,
                        icon varchar(128),
                        security_level varchar(32) not null default 'GENERAL'
                    )
                    """.formatted(schema)
            );
            statement.execute(
                """
                    create table %s.portal_menu_visibility (
                        %s
                        menu_id bigint not null,
                        role_code varchar(100) not null,
                        permission_code varchar(100),
                        data_level varchar(32),
                        created_by varchar(100),
                        created_date timestamp,
                        last_modified_by varchar(100),
                        last_modified_date timestamp
                    )
                    """.formatted(schema, idCol)
            );
            statement.execute("create sequence %s.portal_menu_seq start with 1 increment by 1".formatted(schema));
            if (withVisibilitySeq) {
                statement.execute("create sequence %s.portal_menu_visibility_seq start with 1 increment by 1".formatted(schema));
            }
            statement.execute("create sequence %s.sequence_generator start with 1050 increment by 50".formatted(schema));
        }
        return schema;
    }

    private void runLiquibase(String schema, String changelog) throws Exception {
        try (
            Connection connection = connectionInSchema(schema);
            ClassLoaderResourceAccessor resources = new ClassLoaderResourceAccessor()
        ) {
            Database database = DatabaseFactory.getInstance()
                .findCorrectDatabaseImplementation(new JdbcConnection(connection));
            try {
                database.setDefaultSchemaName(schema);
                database.setLiquibaseSchemaName(schema);
                try (Liquibase liquibase = new Liquibase(changelog, resources, database)) {
                    liquibase.update(new Contexts(), new LabelExpression());
                }
            } finally {
                if (!database.getConnection().isClosed()) {
                    database.close();
                }
            }
        }
    }

    private void executeForwardSqlDirectly(String schema, String changelog) throws Exception {
        String xml = new ClassPathResource(changelog).getContentAsString(StandardCharsets.UTF_8);
        String cdataStart = "<sql splitStatements=\"false\"><![CDATA[";
        int start = xml.indexOf(cdataStart);
        int end = xml.indexOf("]]></sql>", start);
        assertThat(start).isGreaterThan(0);
        assertThat(end).isGreaterThan(start);
        String sql = xml.substring(start + cdataStart.length(), end);
        executeInSchema(schema, sql);
    }

    private void executeInSchema(String schema, String sql) throws Exception {
        try (Connection connection = connectionInSchema(schema); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private String querySingleString(String schema, String sql) throws Exception {
        try (
            Connection connection = connectionInSchema(schema);
            PreparedStatement ps = connection.prepareStatement(sql);
            ResultSet rs = ps.executeQuery()
        ) {
            assertThat(rs.next()).isTrue();
            return rs.getString(1);
        }
    }

    private int querySingleInt(String schema, String sql) throws Exception {
        try (
            Connection connection = connectionInSchema(schema);
            PreparedStatement ps = connection.prepareStatement(sql);
            ResultSet rs = ps.executeQuery()
        ) {
            assertThat(rs.next()).isTrue();
            return rs.getInt(1);
        }
    }

    private long querySingleLong(String schema, String sql) throws Exception {
        try (
            Connection connection = connectionInSchema(schema);
            PreparedStatement ps = connection.prepareStatement(sql);
            ResultSet rs = ps.executeQuery()
        ) {
            assertThat(rs.next()).isTrue();
            return rs.getLong(1);
        }
    }

    private Connection openConnection() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private Connection connectionInSchema(String schema) throws Exception {
        Connection connection = openConnection();
        try (Statement statement = connection.createStatement()) {
            statement.execute("set search_path to " + schema);
        }
        return connection;
    }
}
