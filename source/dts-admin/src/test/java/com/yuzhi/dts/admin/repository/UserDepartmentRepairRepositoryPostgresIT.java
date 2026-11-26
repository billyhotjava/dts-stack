package com.yuzhi.dts.admin.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=none",
    "spring.liquibase.change-log=classpath:config/liquibase/master.xml"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class UserDepartmentRepairRepositoryPostgresIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.liquibase.url", POSTGRES::getJdbcUrl);
        registry.add("spring.liquibase.user", POSTGRES::getUsername);
        registry.add("spring.liquibase.password", POSTGRES::getPassword);
    }

    @Autowired
    private AdminKeycloakUserRepository repository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void updatesOnlyDepartmentFieldsWhenNullableExpectedValuesAndStableIdMatch() {
        AdminKeycloakUser account = new AdminKeycloakUser();
        account.setUsername("repair-repository-test");
        account.setKeycloakId(UUID.randomUUID().toString());
        account.setPersonSecurityLevel("GENERAL");
        account.setDeptCode("42");
        account.setPhone("123456");
        account.setEmail("staff@example.test");
        account.setEnabled(false);
        account.setRealmRoles(List.of("ROLE_DEPT_DATA_OWNER"));
        account.setCreatedBy("repair-repository-test");
        account.setLastModifiedBy("repair-repository-test");
        account.setCreatedDate(Instant.parse("2026-11-26T00:00:00Z"));
        account.setLastModifiedDate(Instant.parse("2026-11-26T00:00:00Z"));
        Long id = repository.saveAndFlush(account).getId();
        jdbc.update("update admin_keycloak_user set group_paths = null where id = ?", id);

        String expectedGroups = "[]";
        String targetGroups = "[\"/院/综合部\"]";
        assertThat(repository.updateRepairedDepartment(
            id, "different-account", "42", null, expectedGroups, "D01", "综合部", targetGroups
        )).isZero();
        assertThat(repository.updateRepairedDepartment(
            id, account.getKeycloakId(), "D02", null, expectedGroups, "D01", "综合部", targetGroups
        )).isZero();
        assertThat(repository.updateRepairedDepartment(
            id, account.getKeycloakId(), "42", null, "[\"/不同部门\"]", "D01", "综合部", targetGroups
        )).isZero();
        assertThat(repository.updateRepairedDepartment(
            id, account.getKeycloakId(), "42", null, expectedGroups, "D01", "综合部", targetGroups
        )).isOne();
        assertThat(repository.updateRepairedDepartment(
            id, account.getKeycloakId(), "42", null, expectedGroups, "D01", "综合部", targetGroups
        )).isZero();

        entityManager.clear();
        AdminKeycloakUser repaired = repository.findById(id).orElseThrow();
        assertThat(repaired.getDeptCode()).isEqualTo("D01");
        assertThat(repaired.getDeptName()).isEqualTo("综合部");
        assertThat(repaired.getGroupPaths()).containsExactly("/院/综合部");
        assertThat(repaired.isEnabled()).isFalse();
        assertThat(repaired.getPhone()).isEqualTo("123456");
        assertThat(repaired.getEmail()).isEqualTo("staff@example.test");
        assertThat(repaired.getRealmRoles()).containsExactly("ROLE_DEPT_DATA_OWNER");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void competingRepairWaitsForTheDirectoryWriterTransactionToEnd() {
        TransactionTemplate writer = new TransactionTemplate(transactionManager);
        TransactionTemplate competitor = new TransactionTemplate(transactionManager);
        competitor.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        writer.executeWithoutResult(status -> {
            assertThat(repository.lockDirectoryWriter()).isOne();
            Integer writerBackend = jdbc.queryForObject("select pg_backend_pid()", Integer.class);

            Boolean gotLock = competitor.execute(other -> {
                assertThat(jdbc.queryForObject("select pg_backend_pid()", Integer.class)).isNotEqualTo(writerBackend);
                return repository.tryLockDirectoryRepair();
            });
            assertThat(gotLock).isFalse();
        });

        Boolean gotLockAfterCommit = competitor.execute(status -> repository.tryLockDirectoryRepair());
        assertThat(gotLockAfterCommit).isTrue();
    }
}
