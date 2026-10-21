package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.AdminInboundServiceAuthProperties;
import com.yuzhi.dts.admin.config.AuditIngestProperties;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.audit.AuditEntryRepository;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import com.yuzhi.dts.admin.service.audit.AuditActionCatalogService;
import com.yuzhi.dts.admin.service.audit.AuditButtonRegistry;
import com.yuzhi.dts.admin.service.audit.AuditIngestFingerprint;
import com.yuzhi.dts.admin.service.audit.AuditIngestIdempotencyService;
import com.yuzhi.dts.admin.service.audit.AuditIngestPersistenceService;
import com.yuzhi.dts.admin.service.audit.AuditOperationKind;
import com.yuzhi.dts.admin.service.audit.AuditRecorder;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.audit.ChangeSnapshotFormatter;
import jakarta.persistence.EntityManagerFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** S10DC-144: real HTTP normalization, recorder, transactions, JPA and PostgreSQL persistence. */
@Testcontainers
class SemanticPublishAuditPostgresTest {

    private static final String TOKEN = "test-only-analytics-pairwise-token-144";
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withCreateContainerCmdModifier(command -> command.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined")));

    @Test
    void recordsOneSystemPublishAndRejectsAnAnonymousRetryWithoutAddingRows() throws Exception {
        try (var context = new AnnotationConfigApplicationContext(PersistenceConfig.class)) {
            var properties = new AdminInboundServiceAuthProperties();
            properties.setTrustedServices(Map.of("dts-analytics", TOKEN));
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new AuditIngestResource(
                context.getBean(AuditIngestIdempotencyService.class),
                new AdminInboundServiceAuthenticator(properties),
                mock(AdminKeycloakUserRepository.class),
                new AuditIngestProperties()
            )).build();
            String fixture = Files.readString(Path.of(
                "../dts-analytics/src/test/resources/contracts/admin-audit-ingest/system/semantic-publish.json"
            ));
            for (int expected : new int[] {201, 200}) {
                mvc.perform(post("/api/audit-events")
                    .header("X-DTS-Service", "dts-analytics").header("X-DTS-Service-Token", TOKEN)
                    .contentType(MediaType.APPLICATION_JSON).content(fixture))
                    .andExpect(status().is(expected));
            }
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            assertThat(jdbc.queryForMap(
                "select actor_id, actor_name, source_system, operation_code, ingest_producer from audit_entry"
            )).containsAllEntriesOf(Map.of(
                "actor_id", "_system:semantic-publish", "actor_name", "平台语义同步任务",
                "source_system", "analytics", "operation_code", "SEMANTIC_CONTRACT_PUBLISH",
                "ingest_producer", "dts-analytics"
            ));
            mvc.perform(post("/api/audit-events")
                .header("X-DTS-Service", "dts-analytics").header("X-DTS-Service-Token", TOKEN)
                .contentType(MediaType.APPLICATION_JSON)
                .content(fixture.replace("_system:semantic-publish", "anonymous")))
                .andExpect(status().isUnprocessableEntity());
            assertThat(jdbc.queryForObject("select count(*) from audit_entry", Integer.class)).isEqualTo(1);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = AuditEntryRepository.class)
    @Import({AuditRecorder.class, AuditV2Service.class, AuditIngestPersistenceService.class, AuditIngestIdempotencyService.class,
        AuditIngestFingerprint.class})
    static class PersistenceConfig {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        }

        @Bean
        ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan("com.yuzhi.dts.admin.domain.audit");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop", "hibernate.jdbc.time_zone", "UTC"));
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory factory) { return new JpaTransactionManager(factory); }

        @Bean
        AuditButtonRegistry buttonRegistry() { return mock(AuditButtonRegistry.class); }

        @Bean
        ChangeSnapshotFormatter formatter() { return mock(ChangeSnapshotFormatter.class); }

        @Bean
        AuditActionCatalogService catalog() {
            var catalog = mock(AuditActionCatalogService.class);
            when(catalog.resolve("analytics", "SEMANTIC_CONTRACT_PUBLISH"))
                .thenReturn(Optional.of(new AuditActionCatalogService.ResolvedAction(
                    "analytics", "semantic", "自助BI与语义层", "SEMANTIC_CONTRACT_PUBLISH", "同步语义模型",
                    AuditOperationKind.UPDATE, "SEMANTIC", false
                )));
            return catalog;
        }
    }
}
