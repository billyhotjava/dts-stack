package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.Workflow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.catalog.CatalogMetadataStaging;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(properties = {
    "spring.liquibase.enabled=true",
    "spring.liquibase.change-log=classpath:config/liquibase/master.xml",
    "logging.file.name=/tmp/dts-platform-metadata-approval-postgres-it.log"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({MetadataStagingApprovalService.class, MetadataStagingApprovalPostgresIT.Fixture.class})
class MetadataStagingApprovalPostgresIT {

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private AdminWorkflowConfigClient workflows;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.yuzhi.dts.platform.service.security.AccessChecker accessChecker;

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("metadata_approval_it")
        .withUsername("metadata_test")
        .withPassword("metadata_test");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired
    private MetadataStagingApprovalService approvals;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void identicalCaptureReusesPendingBatchAndFailedPublicationRollsBack() {
        jdbc.execute("create table publication_probe (name text not null)");
        Map<String, String> snapshot = Map.of("name", "will_roll_back");
        var first = approvals.stageSnapshot("TEST_SNAPSHOT", "fixture-source", "fixture", Map.of(), snapshot, "collector");
        var repeat = approvals.stageSnapshot("TEST_SNAPSHOT", "fixture-source", "fixture", Map.of(), snapshot, "collector");

        assertThat(repeat.getId()).isEqualTo(first.getId());
        assertThatThrownBy(() -> approvals.approve(first.getId(), null, "reviewer"))
            .hasMessageContaining("publication fault");
        assertThat(approvals.get(first.getId()).getStatus()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("select count(*) from publication_probe", Integer.class)).isZero();

        var valid = approvals.stageSnapshot(
            "TEST_SNAPSHOT", "fixture-source", "fixture", Map.of(), Map.of("name", "published"), "collector"
        );
        assertThat(approvals.approve(valid.getId(), null, "reviewer").getStatus()).isEqualTo("APPROVED");
        assertThat(jdbc.queryForList("select name from publication_probe", String.class)).containsExactly("published");

        org.mockito.Mockito.when(workflows.automatic(Workflow.METADATA_CHANGE)).thenReturn(true);
        var automatic = approvals.stageSnapshot("TEST_SNAPSHOT", "auto-source", "fixture", Map.of(), Map.of("name", "auto"), "collector");
        assertThat(automatic.getStatus()).isEqualTo("APPROVED");
        assertThat(automatic.getApprovedBy()).isEqualTo("system");
        assertThatThrownBy(() -> approvals.stageSnapshot("TEST_SNAPSHOT", "failed-auto", "fixture", Map.of(), snapshot, "collector"))
            .hasMessageContaining("publication fault");
        assertThat(jdbc.queryForList("select name from publication_probe", String.class)).containsExactlyInAnyOrder("published", "auto");
        assertThat(jdbc.queryForObject("select count(*) from catalog_metadata_staging", Integer.class)).isEqualTo(3);
    }

    @TestConfiguration
    static class Fixture {

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        AuditService auditService() {
            return mock(AuditService.class);
        }

        @Bean
        CatalogMetadataSnapshotPublisher snapshotPublisher(JdbcTemplate jdbc) {
            return new CatalogMetadataSnapshotPublisher() {
                @Override
                public String snapshotSourceType() {
                    return "TEST_SNAPSHOT";
                }

                @Override
                public void publishMetadataSnapshot(CatalogMetadataStaging batch, Object snapshot) {
                    Object name = ((Map<?, ?>) snapshot).get("name");
                    jdbc.update("insert into publication_probe (name) values (?)", name);
                    if ("will_roll_back".equals(name)) {
                        throw new IllegalStateException("publication fault");
                    }
                }
            };
        }
    }
}
