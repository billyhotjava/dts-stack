package com.yuzhi.dts.platform.repository.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.domain.security.SecurityBackupPlan;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(
    properties = {
        "spring.liquibase.enabled=true",
        "spring.liquibase.change-log=classpath:config/liquibase/master.xml",
        "spring.jpa.properties.hibernate.jdbc.time_zone=UTC",
        "logging.file.name=/tmp/dts-platform-security-backup-plan-claim-it.log",
    }
)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class SecurityBackupPlanClaimPostgresIT {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6")
        .withDatabaseName("security_backup_plan_claim_it")
        .withUsername("backup_claim_test")
        .withPassword("backup_claim_test");

    @DynamicPropertySource
    static void dataSourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired
    private SecurityBackupPlanRepository planRepository;

    @Test
    void onlyOnePollerHoldingTheSameSnapshotCanClaimADuePlan() {
        SecurityBackupPlan plan = new SecurityBackupPlan();
        plan.setTargetKey("claim-it");
        plan.setTitle("claim it");
        plan.setCronExpression("0 2 * * *");
        plan.setCreatedBy("test");
        plan = planRepository.saveAndFlush(plan);

        Instant first = Instant.now().truncatedTo(ChronoUnit.MICROS);
        assertThat(planRepository.claimFirstScheduledRun(plan.getId(), first)).isEqualTo(1);
        assertThat(planRepository.claimFirstScheduledRun(plan.getId(), first.plusSeconds(1))).isZero();

        Instant persisted = planRepository.findById(plan.getId()).orElseThrow().getLastTriggeredAt();
        assertThat(persisted).isEqualTo(first);

        Instant second = first.plusSeconds(60);
        assertThat(planRepository.claimScheduledRun(plan.getId(), persisted, second)).isEqualTo(1);
        // A second poller that read the same snapshot loses the race.
        assertThat(planRepository.claimScheduledRun(plan.getId(), persisted, second.plusSeconds(1))).isZero();
        assertThat(planRepository.findById(plan.getId()).orElseThrow().getLastTriggeredAt()).isEqualTo(second);
    }
}
