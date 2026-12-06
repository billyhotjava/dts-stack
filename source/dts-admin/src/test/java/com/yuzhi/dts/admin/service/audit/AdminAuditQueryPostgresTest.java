package com.yuzhi.dts.admin.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.yuzhi.dts.admin.domain.audit.AuditEntry;
import com.yuzhi.dts.admin.repository.audit.*;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class AdminAuditQueryPostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = postgres();
    private static AnnotationConfigApplicationContext context;
    private AuditEntryRepository entries;
    private AuditEntryQueryService query;

    private static PostgreSQLContainer<?> postgres() {
        var pg = new PostgreSQLContainer<>(System.getProperty("dts.test.postgres.image", "postgres:17.6"));
        if (Boolean.getBoolean("dts.test.postgres.unrestricted")) {
            pg.withCreateContainerCmdModifier(command -> command.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined")));
        }
        return pg;
    }

    @BeforeAll static void open() { context = new AnnotationConfigApplicationContext(Config.class); }
    @AfterAll static void close() { if (context != null) context.close(); }
    @BeforeEach void seed() {
        entries = context.getBean(AuditEntryRepository.class);
        query = context.getBean(AuditEntryQueryService.class);
        entries.deleteAll();
        entry("_system:scheduler");
        entry("user_100%\\account");
        entry("userA100Baccount");
    }

    @Test
    void literalUnderscorePercentAndBackslashMatchTheirOwnAccounts() {
        assertThat(search("_system:scheduler", null, Set.of(), Set.of())).containsExactly("_system:scheduler");
        assertThat(search("user_100%\\account", null, Set.of(), Set.of())).containsExactly("user_100%\\account");
        assertThat(search("scheduler", null, Set.of(), Set.of())).containsExactly("_system:scheduler");
    }

    @Test
    void actorTypeFiltersKeepTheTriadVisibilityRestrictions() {
        assertThat(search(null, "SYSTEM", Set.of(), Set.of())).containsExactly("_system:scheduler");
        assertThat(search(null, "HUMAN", Set.of(), Set.of())).containsExactlyInAnyOrder("user_100%\\account", "userA100Baccount");
        assertThat(search(null, "SYSTEM", Set.of("userA100Baccount"), Set.of())).isEmpty();
        assertThat(search(null, "SYSTEM", Set.of(), Set.of("_system:scheduler"))).isEmpty();
    }

    @Test
    void forwardCatalogMigrationIsIdempotentAndPreservesExistingClassification() throws Exception {
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(context.getBean(DataSource.class));
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS admin_audit_test_module_key ON audit_module_catalog(source_system, module_key)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS audit_resource_dictionary(resource_key varchar(128) PRIMARY KEY, display_name varchar(128), category varchar(64), enabled boolean, order_value integer, updated_at timestamptz)");
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS admin_audit_test_action_key ON audit_action_catalog(source_system, action_code)");
        jdbc.update("INSERT INTO audit_action_catalog(source_system,action_code,module_key,module_name,operation_code,operation_name,operation_kind,allow_empty_targets,enabled,version,updated_at) VALUES ('admin','ADMIN_ROLE_LIST','existing.roles','角色管理','ROLE_LIST','查看角色','QUERY',true,true,'existing',CURRENT_TIMESTAMP)");
        for (String changelog : List.of("20261101-01_admin_audit_coverage.xml", "20261101-02_admin_audit_resource_dictionary.xml")) {
            var input = getClass().getClassLoader().getResourceAsStream("config/liquibase/changelog/" + changelog);
            assertThat(input).isNotNull();
            String xml;
            try (input) { xml = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8); }
            String sql = xml.substring(xml.indexOf("<![CDATA[") + 9, xml.indexOf("]]>"));
            jdbc.execute(sql);
            jdbc.execute(sql);
        }
        assertThat(jdbc.queryForObject("SELECT display_name FROM audit_resource_dictionary WHERE resource_key='jdbc_driver'", String.class))
            .isEqualTo("数据湖驱动目录");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_action_catalog WHERE action_code='ADMIN_AUDIT_LOG_VIEW'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT module_key FROM audit_action_catalog WHERE action_code='ADMIN_ROLE_LIST'", String.class)).isEqualTo("existing.roles");
        assertThat(jdbc.queryForObject("SELECT operation_kind FROM audit_action_catalog WHERE action_code='ADMIN_MODEL_GOVERNANCE_POLICY_VIEW'", String.class)).isEqualTo("QUERY");
    }

    @Test
    void platformPolicyActionsResolveFromTheRealCatalogWithoutBecomingUnclassified() throws Exception {
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(context.getBean(DataSource.class));
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS admin_audit_test_module_key ON audit_module_catalog(source_system, module_key)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS audit_resource_dictionary(resource_key varchar(128) PRIMARY KEY, display_name varchar(128), category varchar(64), enabled boolean, order_value integer, updated_at timestamptz)");
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS admin_audit_test_action_key ON audit_action_catalog(source_system, action_code)");
        var input = getClass().getClassLoader().getResourceAsStream("config/liquibase/changelog/20261102-01_model_governance_policy_audit_catalog.xml");
        assertThat(input).isNotNull();
        String xml;
        try (input) { xml = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8); }
        String sql = xml.substring(xml.indexOf("<![CDATA[") + 9, xml.indexOf("]]>"));
        jdbc.execute(sql);
        jdbc.execute(sql);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_action_catalog WHERE source_system='platform' AND action_code LIKE 'MODELING_GOVERNANCE_POLICY_%'", Integer.class)).isEqualTo(3);
        var misses = mock(AuditClassificationMissRepository.class);
        var catalog = new AuditActionCatalogService(context.getBean(AuditActionCatalogRepository.class), misses);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var audit = new AuditV2Service(new AuditRecorder(entries, null, mapper), mock(AuditButtonRegistry.class),
            mock(ChangeSnapshotFormatter.class), mapper, catalog);
        for (String action : List.of("VIEW", "IMPACT", "UPDATE")) {
            String code = "MODELING_GOVERNANCE_POLICY_" + action;
            String title = switch (action) {
                case "UPDATE" -> "修改模型发布治理策略";
                case "IMPACT" -> "查看治理策略切换影响";
                default -> "查看模型发布治理策略";
            };
            for (AuditResultStatus result : AuditResultStatus.values()) {
                var saved = audit.record(AuditActionRequest.builder("sysadmin", code).sourceSystem("platform")
                    .summary(title).result(result).target("model_governance_policy", "PLATFORM_DEFAULT", "全平台默认治理策略")
                    .request("/api/internal/modeling/governance-policy" + ("IMPACT".equals(action) ? "/impact" : ""), "UPDATE".equals(action) ? "PUT" : "GET")
                    .build());
                assertThat(saved).isNotNull();
                assertThat(saved.getModuleKey()).isEqualTo("platform.modeling");
                assertThat(saved.getModuleName()).isEqualTo("模型管理");
                assertThat(saved.getOperationName()).isEqualTo(title);
                assertThat(saved.getOperationKind()).isEqualTo("UPDATE".equals(action) ? "UPDATE" : "QUERY");
                assertThat(saved.getResult()).isEqualTo(result.code());
                assertThat(saved.getMetadata()).doesNotContainKey("classificationReason");
            }
        }
        org.mockito.Mockito.verifyNoInteractions(misses);
        jdbc.update("UPDATE audit_action_catalog SET module_name='现场自定义模型分类' WHERE source_system='platform' AND action_code='MODELING_GOVERNANCE_POLICY_VIEW'");
        jdbc.execute(sql);
        assertThat(catalog.resolve("platform", "MODELING_GOVERNANCE_POLICY_VIEW").orElseThrow().moduleName()).isEqualTo("现场自定义模型分类");
    }

    @Test
    void governancePolicyUpdateAllowsEmptyTargetsAfterAdditiveMigration() throws Exception {
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(context.getBean(DataSource.class));
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS admin_audit_test_module_key ON audit_module_catalog(source_system, module_key)");
        jdbc.execute("CREATE TABLE IF NOT EXISTS audit_resource_dictionary(resource_key varchar(128) PRIMARY KEY, display_name varchar(128), category varchar(64), enabled boolean, order_value integer, updated_at timestamptz)");
        jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS admin_audit_test_action_key ON audit_action_catalog(source_system, action_code)");

        for (String changelog : List.of(
            "config/liquibase/changelog/20261102-01_model_governance_policy_audit_catalog.xml",
            "config/liquibase/changelog/20261206_02_model_governance_policy_allow_empty_targets.xml"
        )) {
            var input = getClass().getClassLoader().getResourceAsStream(changelog);
            assertThat(input).as(changelog).isNotNull();
            String xml;
            try (input) { xml = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8); }
            int start = xml.indexOf("<![CDATA[") + 9;
            int end = xml.indexOf("]]>", start);
            String sql = xml.substring(start, end);
            jdbc.execute(sql);
            jdbc.execute(sql);
        }

        assertThat(
            jdbc.queryForObject(
                "SELECT allow_empty_targets FROM audit_action_catalog WHERE source_system='platform' AND action_code='MODELING_GOVERNANCE_POLICY_UPDATE'",
                Boolean.class
            )
        ).isTrue();
        assertThat(
            jdbc.queryForObject(
                "SELECT allow_empty_targets FROM audit_action_catalog WHERE source_system='platform' AND action_code='MODELING_GOVERNANCE_POLICY_VIEW'",
                Boolean.class
            )
        ).isFalse();

        var misses = mock(AuditClassificationMissRepository.class);
        var catalog = new AuditActionCatalogService(context.getBean(AuditActionCatalogRepository.class), misses);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var audit = new AuditV2Service(
            new AuditRecorder(entries, null, mapper),
            mock(AuditButtonRegistry.class),
            mock(ChangeSnapshotFormatter.class),
            mapper,
            catalog
        );

        for (AuditResultStatus result : List.of(AuditResultStatus.SUCCESS, AuditResultStatus.FAILED)) {
            var saved = audit.record(
                AuditActionRequest
                    .builder("alice", "MODELING_GOVERNANCE_POLICY_UPDATE")
                    .sourceSystem("platform")
                    .summary("修改模型发布治理策略")
                    .result(result)
                    .request("/api/internal/modeling/governance-policy", "PUT")
                    .httpStatus(result == AuditResultStatus.SUCCESS ? 200 : 403)
                    .build()
            );
            assertThat(saved).isNotNull();
            assertThat(saved.getModuleKey()).isEqualTo("platform.modeling");
            assertThat(saved.getOperationCode()).isEqualTo("MODELING_GOVERNANCE_POLICY_UPDATE");
            assertThat(saved.getResult()).isEqualTo(result.code());
            assertThat(saved.getMetadata()).doesNotContainKey("classificationReason");
        }
        org.mockito.Mockito.verifyNoInteractions(misses);
    }

    @Test
    void onlyFailuresMatchesFailedResultOrHttpStatus400Plus() {
        var success200 = new AuditEntry();
        success200.setOccurredAt(Instant.now());
        success200.setSourceSystem("platform");
        success200.setModuleKey("catalog");
        success200.setOperationKind("QUERY");
        success200.setResult("SUCCESS");
        success200.setHttpStatus(200);
        success200.setActorId("userA100Baccount");
        entries.save(success200);

        var failedResult = new AuditEntry();
        failedResult.setOccurredAt(Instant.now());
        failedResult.setSourceSystem("platform");
        failedResult.setModuleKey("catalog");
        failedResult.setOperationKind("QUERY");
        failedResult.setResult("FAILED");
        failedResult.setHttpStatus(200);
        failedResult.setActorId("unauthenticated");
        entries.save(failedResult);

        var status500 = new AuditEntry();
        status500.setOccurredAt(Instant.now());
        status500.setSourceSystem("ingestion");
        status500.setModuleKey("ingestion.tasks");
        status500.setOperationKind("EXECUTE");
        status500.setResult("UNKNOWN");
        status500.setHttpStatus(500);
        status500.setActorId("opadmin");
        entries.save(status500);

        var criteria = new AuditSearchCriteria(
            null, null, null, null, null, null, null, null, null, null, null,
            null, null, Set.of(), Set.of(), false, null, null, null, null, null, true
        );
        List<String> actors = query.search(criteria, PageRequest.of(0, 20)).getContent().stream().map(AuditEntryView::actorId).toList();
        assertThat(actors).containsExactlyInAnyOrder("unauthenticated", "opadmin");
    }

    private List<String> search(String actor, String type, Set<String> allowed, Set<String> excluded) {
        var criteria = new AuditSearchCriteria(actor, null, null, null, null, null, null, null, null, null, null,
            null, null, allowed, excluded, false, null, null, type);
        return query.search(criteria, PageRequest.of(0, 20)).getContent().stream().map(AuditEntryView::actorId).toList();
    }

    private void entry(String actor) {
        var entry = new AuditEntry();
        entry.setOccurredAt(Instant.now()); entry.setSourceSystem("admin"); entry.setModuleKey("system-admin");
        entry.setOperationKind("QUERY"); entry.setResult("SUCCESS"); entry.setActorId(actor); entry.setActorName(actor);
        entries.save(entry);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = AuditEntryRepository.class)
    static class Config {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        }
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource ds) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(ds); factory.setPackagesToScan("com.yuzhi.dts.admin.domain.audit");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop", "hibernate.jdbc.time_zone", "UTC"));
            return factory;
        }
        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory emf) { return new JpaTransactionManager(emf); }
        @Bean AuditEntryQueryService query(AuditEntryRepository repository) {
            return new AuditEntryQueryService(repository, mock(AuditResourceDictionaryService.class),
                mock(AuditModuleCatalogRepository.class), mock(AuditActionCatalogRepository.class));
        }
    }
}
