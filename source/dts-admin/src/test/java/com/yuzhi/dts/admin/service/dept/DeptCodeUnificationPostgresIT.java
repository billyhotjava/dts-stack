package com.yuzhi.dts.admin.service.dept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminDeptMigrationRowLog;
import com.yuzhi.dts.admin.domain.AdminDeptUnificationState;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminDeptMigrationRowLogRepository;
import com.yuzhi.dts.admin.repository.AdminDeptUnificationStateRepository;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Real PostgreSQL 17.6 Testcontainers IT for S3 department code unification:
 * Liquibase schema, read-only conflict report, REAL Spring transactional proxy dryRun
 * (committed transaction with zero dirty-checking writes and zero manual EntityManager clears),
 * idempotent migrate, row-level atomic rollback preserving post-migration business edits,
 * and conflict-gated complete.
 */
@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=none",
    "spring.liquibase.change-log=classpath:config/liquibase/master.xml"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({ DeptCodeUnificationService.class, DeptCodeUnificationPostgresIT.TestConfig.class })
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class DeptCodeUnificationPostgresIT {

    @TestConfiguration
    static class TestConfig {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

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
    private OrganizationRepository organizationRepository;

    @Autowired
    private AdminKeycloakUserRepository userRepository;

    @Autowired
    private AdminDeptUnificationStateRepository stateRepository;

    @Autowired
    private AdminDeptMigrationRowLogRepository rowLogRepository;

    @Autowired
    private DeptCodeUnificationService service;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetState() {
        rowLogRepository.deleteAll();
        userRepository.deleteAll();
        jdbcTemplate.execute("UPDATE organization_node SET parent_id = NULL");
        organizationRepository.deleteAll();
        AdminDeptUnificationState state = stateRepository.findById(AdminDeptUnificationState.SINGLETON_ID).orElseThrow();
        state.setUnificationMode(DepartmentCodePolicy.MODE_COMPAT);
        state.setLastBatchId(null);
        state.setNotes(null);
        stateRepository.saveAndFlush(state);
    }

    @Test
    void endToEndReportMigrateAtomicRollbackAndCompleteOnRealPostgres() {
        // 0. Verify we are exercising the REAL Spring transactional AOP proxy
        assertThat(AopUtils.isAopProxy(service)).isTrue();

        // 1. Verify Liquibase seeded COMPAT state
        AdminDeptUnificationState initialState = stateRepository.findById(AdminDeptUnificationState.SINGLETON_ID).orElseThrow();
        assertThat(initialState.getUnificationMode()).isEqualTo(DepartmentCodePolicy.MODE_COMPAT);

        // 2. Seed mixed realistic organizations & users (committed to PostgreSQL)
        OrganizationNode root = saveOrg("总院", "ROOT00", null, true, "1");
        OrganizationNode finance = saveOrg("财务部", "D02", root, false, "1");
        OrganizationNode localMissing = saveOrg("本地测试部", null, root, false, "1");
        // Colliding org whose deptCode equals finance's numeric ID!
        OrganizationNode colliding = saveOrg("重号部", String.valueOf(finance.getId()), root, false, "1");
        OrganizationNode planning = saveOrg("规划部", "D04", root, false, "1");

        AdminKeycloakUser u1 = saveUser("alice", String.valueOf(planning.getId()), "旧规划名", true, 1);
        AdminKeycloakUser u2 = saveUser("bob", String.valueOf(planning.getId()), "旧规划名2", true, 1);
        AdminKeycloakUser uCollide = saveUser("charlie", String.valueOf(finance.getId()), "财务部", true, 1);
        AdminKeycloakUser uRehire = saveUser("dave", "D04", "规划部", true, 0);

        // 3. Read-only conflict report
        var report = service.report();
        assertThat(report.summary().missingOrgDeptCodes()).isEqualTo(1);
        assertThat(report.summary().numericIdCollisions()).isEqualTo(2); // colliding org + uCollide
        assertThat(report.summary().convertibleLegacyUserDepts()).isEqualTo(2); // alice + bob
        assertThat(report.summary().mdmDisabledDtsEnabledUsers()).isEqualTo(1); // dave
        assertThat(report.summary().blockingConflicts()).isGreaterThanOrEqualTo(3);

        // 4. Dry-run through REAL Spring transactional proxy commits with ZERO DB writes (no EntityManager.clear!)
        var dryRun = service.migrate(new DeptCodeUnificationService.MigrateRequest(true, true, "pg-dry"), "sysadmin");
        assertThat(dryRun.dryRun()).isTrue();
        assertThat(dryRun.orgsMigrated()).isEqualTo(1);
        assertThat(dryRun.usersMigrated()).isEqualTo(2);
        assertThat(dryRun.conflictsSkipped()).isEqualTo(1);

        // Re-query PostgreSQL directly after dryRun transaction completed: ZERO mutations anywhere!
        assertThat(jdbcTemplate.queryForObject(
            "SELECT dept_code FROM organization_node WHERE id = ?", String.class, localMissing.getId()
        )).isNull();
        assertThat(organizationRepository.findById(localMissing.getId()).orElseThrow().getDeptCode()).isNull();
        assertThat(jdbcTemplate.queryForObject(
            "SELECT dept_code FROM admin_keycloak_user WHERE id = ?", String.class, u1.getId()
        )).isEqualTo(String.valueOf(planning.getId()));
        assertThat(jdbcTemplate.queryForObject(
            "SELECT dept_name FROM admin_keycloak_user WHERE id = ?", String.class, u1.getId()
        )).isEqualTo("旧规划名");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT dept_code FROM admin_keycloak_user WHERE id = ?", String.class, u2.getId()
        )).isEqualTo(String.valueOf(planning.getId()));
        assertThat(jdbcTemplate.queryForObject(
            "SELECT dept_name FROM admin_keycloak_user WHERE id = ?", String.class, u2.getId()
        )).isEqualTo("旧规划名2");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM admin_dept_migration_row_log", Long.class
        )).isZero();
        assertThat(stateRepository.findById(AdminDeptUnificationState.SINGLETON_ID).orElseThrow().getUnificationMode())
            .isEqualTo(DepartmentCodePolicy.MODE_COMPAT);

        // 5. Real migration + idempotent re-run
        var migrated = service.migrate(new DeptCodeUnificationService.MigrateRequest(false, true, "pg-batch-1"), "sysadmin");
        assertThat(migrated.orgsMigrated()).isEqualTo(1);
        assertThat(migrated.usersMigrated()).isEqualTo(2);
        assertThat(migrated.conflictsSkipped()).isEqualTo(1);
        assertThat(migrated.unificationMode()).isEqualTo(DepartmentCodePolicy.MODE_MIGRATING);

        String generatedLocalCode = organizationRepository.findById(localMissing.getId()).orElseThrow().getDeptCode();
        assertThat(generatedLocalCode).startsWith("DTS-");
        assertThat(userRepository.findById(u1.getId()).orElseThrow().getDeptCode()).isEqualTo("D04");
        assertThat(userRepository.findById(u2.getId()).orElseThrow().getDeptCode()).isEqualTo("D04");
        // Colliding user was NOT mutated
        assertThat(userRepository.findById(uCollide.getId()).orElseThrow().getDeptCode()).isEqualTo(String.valueOf(finance.getId()));

        List<AdminDeptMigrationRowLog> batchLogs = rowLogRepository.findByBatchIdOrderByIdAsc("pg-batch-1");
        assertThat(batchLogs).hasSize(4); // 1 org + 2 users migrated + 1 user conflict

        // Re-run is idempotent (0 new mutations)
        var rerun = service.migrate(new DeptCodeUnificationService.MigrateRequest(false, true, "pg-batch-2"), "sysadmin");
        assertThat(rerun.orgsMigrated()).isZero();
        assertThat(rerun.usersMigrated()).isZero();

        // 6. Simulate post-migration business edit on bob (only dept_name changed), then rollback pg-batch-1
        AdminKeycloakUser bobLive = userRepository.findById(u2.getId()).orElseThrow();
        bobLive.setDeptName("业务手工修改后的名称");
        userRepository.saveAndFlush(bobLive);

        var rollback = service.rollback("pg-batch-1", "sysadmin");

        assertThat(rollback.rolledBackCount()).isEqualTo(2); // localMissing org + alice user
        assertThat(rollback.skippedModifiedCount()).isEqualTo(1); // bob user skipped atomically
        assertThat(rollback.unificationMode()).isEqualTo(DepartmentCodePolicy.MODE_COMPAT);

        // Verify alice & localMissing rolled back cleanly
        assertThat(userRepository.findById(u1.getId()).orElseThrow().getDeptCode()).isEqualTo(String.valueOf(planning.getId()));
        assertThat(userRepository.findById(u1.getId()).orElseThrow().getDeptName()).isEqualTo("旧规划名");
        assertThat(organizationRepository.findById(localMissing.getId()).orElseThrow().getDeptCode()).isNull();

        // Verify bob's ENTIRE row was preserved untouched (neither dept_code nor dept_name reverted!)
        AdminKeycloakUser bobAfterRollback = userRepository.findById(u2.getId()).orElseThrow();
        assertThat(bobAfterRollback.getDeptCode()).isEqualTo("D04");
        assertThat(bobAfterRollback.getDeptName()).isEqualTo("业务手工修改后的名称");

        // 7. Complete MUST fail with 409 while conflicts remain
        assertThatThrownBy(() -> service.complete("sysadmin"))
            .isInstanceOf(DepartmentCodeException.class)
            .satisfies(ex -> assertThat(((DepartmentCodeException) ex).getHttpStatus()).isEqualTo(HttpStatus.CONFLICT));

        // 8. Resolve colliding org & user, re-run migrate, then complete succeeds!
        OrganizationNode collidingFix = organizationRepository.findById(colliding.getId()).orElseThrow();
        collidingFix.setDeptCode("D30");
        organizationRepository.saveAndFlush(collidingFix);
        AdminKeycloakUser charlieFix = userRepository.findById(uCollide.getId()).orElseThrow();
        charlieFix.setDeptCode("D02");
        userRepository.saveAndFlush(charlieFix);

        service.migrate(new DeptCodeUnificationService.MigrateRequest(false, true, "pg-batch-final"), "sysadmin");
        var completed = service.complete("sysadmin");

        assertThat(completed.unificationMode()).isEqualTo(DepartmentCodePolicy.MODE_COMPLETE);
        assertThat(completed.remainingConflicts()).isZero();
        assertThat(stateRepository.findById(AdminDeptUnificationState.SINGLETON_ID).orElseThrow().getUnificationMode())
            .isEqualTo(DepartmentCodePolicy.MODE_COMPLETE);
    }

    private OrganizationNode saveOrg(String name, String deptCode, OrganizationNode parent, boolean root, String status) {
        OrganizationNode node = new OrganizationNode();
        node.setName(name);
        node.setDeptCode(deptCode);
        node.setParent(parent);
        node.setRoot(root);
        node.setStatus(status);
        node.setDataLevel("DATA_INTERNAL");
        node.setCreatedBy("test");
        node.setLastModifiedBy("test");
        node.setCreatedDate(Instant.now());
        node.setLastModifiedDate(Instant.now());
        return organizationRepository.saveAndFlush(node);
    }

    private AdminKeycloakUser saveUser(String username, String deptCode, String deptName, boolean enabled, int mdmEnabled) {
        AdminKeycloakUser u = new AdminKeycloakUser();
        u.setKeycloakId(UUID.randomUUID().toString());
        u.setUsername(username);
        u.setFullName(username);
        u.setDeptCode(deptCode);
        u.setDeptName(deptName);
        u.setPersonSecurityLevel("GENERAL");
        u.setEnabled(enabled);
        u.setMdmEnabled(mdmEnabled);
        u.setAccessState("ACTIVE");
        u.setSyncState("SYNCED");
        u.setCreatedBy("test");
        u.setLastModifiedBy("test");
        u.setCreatedDate(Instant.now());
        u.setLastModifiedDate(Instant.now());
        return userRepository.saveAndFlush(u);
    }
}
