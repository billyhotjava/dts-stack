package com.yuzhi.dts.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import liquibase.Contexts;
import liquibase.LabelExpression;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ScreenMenuLabelLiquibaseTest {
    private static final String CHANGELOG = "config/liquibase/changelog/20261026_01_screen_menu_label.xml";
    private static final String ACTOR = "20261026-screen-menu-label";
    private final ObjectMapper mapper = new ObjectMapper();

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.4")
        .withDatabaseName("screenMenuLabelTest").withUsername("menu_test").withPassword("menu_test");

    private String schema;

    @BeforeEach
    void setUp() throws Exception {
        schema = "screen_menu_label_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection c = openConnection(); Statement s = c.createStatement()) {
            s.execute("create schema " + schema);
        }
        execute("""
            create table portal_menu (
                id bigint primary key, name varchar(255), path text, parent_id bigint,
                metadata text, classification varchar(50), deleted boolean not null default false,
                last_modified_by varchar(100), last_modified_date timestamp
            );
            create table portal_menu_visibility (id bigint primary key, menu_id bigint references portal_menu(id));
            insert into portal_menu (id,name,path,metadata,classification,last_modified_by) values
                (5,'sys.nav.portal.biScreens','bi/screens',
                 '{"title":"大屏管理","titleKey":"sys.nav.portal.biScreens","icon":"solar:monitor-bold-duotone","externalLink":"/bi/screens","custom":"keep"}',
                 'SECRET','seed'),
                (6,'custom.screen','custom/screen','{"title":"大屏管理"}','INTERNAL','custom'),
                (7,'sys.nav.portal.biScreens','archived/screen','{"title":"大屏管理"}','SECRET','archived'),
                (8,'sys.nav.portal.biScreens','custom/builtin','{"title":"客户自定义标题"}','SECRET','custom');
            update portal_menu set deleted=true where id=7;
            insert into portal_menu_visibility values (1,5),(2,6),(3,8);
            """);
    }

    @AfterEach
    void tearDown() throws Exception {
        try (Connection c = openConnection(); Statement s = c.createStatement()) {
            if (schema != null) s.execute("drop schema " + schema + " cascade");
        }
    }

    @Test
    void updatesOnlyBuiltinLegacyTitleWithoutChangingIdentitySecurityOrBindings() throws Exception {
        runLiquibase(false);
        JsonNode meta = mapper.readTree(value("select metadata from portal_menu where id=5"));
        assertThat(meta.path("title").asText()).isEqualTo("数据大屏");
        assertThat(meta.path("custom").asText()).isEqualTo("keep");
        assertThat(meta.path("externalLink").asText()).isEqualTo("/bi/screens");
        assertThat(meta.path("icon").asText()).isEqualTo("solar:monitor-bold-duotone");
        assertThat(value("select path || '|' || classification from portal_menu where id=5")).isEqualTo("bi/screens|SECRET");
        assertThat(value("select last_modified_by from portal_menu where id=5")).isEqualTo(ACTOR);
        assertThat(value("select count(*) from portal_menu_visibility")).isEqualTo("3");
        assertThat(value("select metadata::jsonb->>'title' from portal_menu where id=6")).isEqualTo("大屏管理");
        assertThat(value("select last_modified_by from portal_menu where id=7")).isEqualTo("archived");
        assertThat(value("select metadata::jsonb->>'title' from portal_menu where id=8")).isEqualTo("客户自定义标题");
        runLiquibase(false);
        assertThat(value("select count(*) from databasechangelog")).isEqualTo("1");
    }

    @Test
    void rollbackRestoresOnlyThisMigrationLabel() throws Exception {
        runLiquibase(false);
        runLiquibase(true);
        assertThat(value("select metadata::jsonb->>'title' from portal_menu where id=5")).isEqualTo("大屏管理");
        assertThat(value("select metadata::jsonb->>'title' from portal_menu where id=8")).isEqualTo("客户自定义标题");
        assertThat(value("select count(*) from portal_menu_visibility")).isEqualTo("3");
    }

    @Test
    void alreadyCurrentMenuAndLaterCustomTitleArePreserved() throws Exception {
        execute("update portal_menu set metadata=jsonb_set(metadata::jsonb,'{title}','\"数据大屏\"')::text where id=5");
        runLiquibase(false);
        assertThat(value("select last_modified_by from portal_menu where id=5")).isEqualTo("seed");
        runLiquibase(true);
        assertThat(value("select metadata::jsonb->>'title' from portal_menu where id=5")).isEqualTo("数据大屏");
    }

    @Test
    void rollbackDoesNotOverwriteManualRenameAfterMigration() throws Exception {
        runLiquibase(false);
        execute("update portal_menu set metadata=jsonb_set(metadata::jsonb,'{title}','\"现场改名\"')::text where id=5");
        runLiquibase(true);
        assertThat(value("select metadata::jsonb->>'title' from portal_menu where id=5")).isEqualTo("现场改名");
    }

    @Test
    void seedRoleDefaultsLocalesAndMigrationUseTheSameLabel() throws Exception {
        try (var resources = new ClassLoaderResourceAccessor()) {
            JsonNode seed;
            try (var input = resources.get("config/data/portal-menu-seed.json").openInputStream()) {
                seed = mapper.readTree(input);
            }
            JsonNode screen = null;
            for (JsonNode node : seed.path("portalNavSections")) if ("screens".equals(node.path("key").asText())) screen = node;
            assertThat(screen).isNotNull();
            assertThat(screen.path("title").asText()).isEqualTo("数据大屏");
            assertThat(screen.path("externalLink").asText()).isEqualTo("/bi/screens");
            JsonNode roles;
            try (var input = resources.get("config/data/role-menu-defaults.json").openInputStream()) {
                roles = mapper.readTree(input);
            }
            for (JsonNode node : roles) if ("sys.nav.portal.biScreens".equals(node.path("code").asText())) {
                assertThat(node.path("title").asText()).isEqualTo("数据大屏");
                assertThat(node.path("requiredRoles").isEmpty()).isTrue();
            }
            JsonNode zh = mapper.readTree(Files.readString(Path.of("../dts-platform-webapp/src/locales/lang/zh_CN/sys.json")));
            assertThat(zh.findValue("biScreens").asText()).isEqualTo("数据大屏");
            JsonNode en = mapper.readTree(Files.readString(Path.of("../dts-platform-webapp/src/locales/lang/en_US/sys.json")));
            assertThat(en.findValue("biScreens").asText()).isEqualTo("Data screens");
            try (var input = resources.get("config/liquibase/master.xml").openInputStream()) {
                assertThat(new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8).split(CHANGELOG,-1)).hasSize(2);
            }
        }
    }

    private void runLiquibase(boolean rollback) throws Exception {
        try (Connection connection = connectionInSchema(); var resources = new ClassLoaderResourceAccessor()) {
            Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(connection));
            database.setDefaultSchemaName(schema);
            database.setLiquibaseSchemaName(schema);
            try (Liquibase liquibase = new Liquibase(CHANGELOG,resources,database)) {
                if (rollback) liquibase.rollback(1,new Contexts(),new LabelExpression());
                else liquibase.update(new Contexts(),new LabelExpression());
            }
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection c = connectionInSchema(); Statement s = c.createStatement()) { s.execute(sql); }
    }

    private String value(String sql) throws Exception {
        try (Connection c = connectionInSchema(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) {
            assertThat(r.next()).isTrue();
            return r.getString(1);
        }
    }

    private Connection connectionInSchema() throws Exception {
        Connection c = openConnection();
        try (Statement s = c.createStatement()) { s.execute("set search_path to " + schema); }
        return c;
    }

    private Connection openConnection() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword());
    }
}
