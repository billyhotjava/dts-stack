package com.yuzhi.dts.admin.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.admin.domain.AbstractAuditingEntity;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.domain.PersonImportBatch;
import com.yuzhi.dts.admin.domain.PersonImportRecord;
import com.yuzhi.dts.admin.domain.enumeration.PersonImportStatus;
import com.yuzhi.dts.admin.domain.enumeration.PersonRecordStatus;
import com.yuzhi.dts.admin.domain.enumeration.PersonSourceType;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Sprint-110 F1/T02: the open-MDM user export reads these queries; run them on PostgreSQL with the real changelog. */
@DataJpaTest(properties = {
    "spring.jpa.hibernate.ddl-auto=none",
    "spring.liquibase.change-log=classpath:config/liquibase/master.xml"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class OpenMdmExportSourcePostgresIT {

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
    private PersonImportRecordRepository records;

    @Autowired
    private AdminKeycloakUserRepository accounts;

    @Autowired
    private OrganizationRepository organizations;

    @Autowired
    private EntityManager entityManager;

    @Test
    void latestAppliedMdmRecordPerAccountIgnoresFailedDryRunAndOtherSources() {
        PersonImportBatch mdm1 = batch(PersonSourceType.MDM);
        PersonImportBatch mdm2 = batch(PersonSourceType.MDM);
        PersonImportBatch excel = batch(PersonSourceType.EXCEL);
        record(mdm1, "kc-a", "old", PersonRecordStatus.SUCCESS, Map.of("securityLevel", "1"));
        record(mdm2, "kc-a", "new", PersonRecordStatus.SUCCESS, Map.of("securityLevel", "3", "partnerCodes", List.of("a_jz")));
        record(mdm2, "kc-b", "b-ok", PersonRecordStatus.SUCCESS, Map.of());
        PersonImportBatch mdm3 = batch(PersonSourceType.MDM);
        record(mdm3, "kc-b", "b-failed", PersonRecordStatus.FAILED, Map.of());
        record(excel, "kc-b", "b-excel", PersonRecordStatus.SUCCESS, Map.of());
        record(excel, "kc-c", "c-excel", PersonRecordStatus.SUCCESS, Map.of());
        record(mdm3, null, "not-provisioned", PersonRecordStatus.SKIPPED, Map.of());
        entityManager.flush();
        entityManager.clear();

        List<PersonImportRecord> latest = records.findLatestAppliedMdmRecords();

        assertThat(latest).extracting(PersonImportRecord::getKeycloakUserId).containsExactlyInAnyOrder("kc-a", "kc-b");
        PersonImportRecord a = latest.stream().filter(r -> "kc-a".equals(r.getKeycloakUserId())).findFirst().orElseThrow();
        assertThat(a.getExternalId()).isEqualTo("new");
        assertThat(a.getAttributes()).containsEntry("securityLevel", "3").containsEntry("partnerCodes", List.of("a_jz"));
        assertThat(latest).filteredOn(r -> "kc-b".equals(r.getKeycloakUserId())).extracting(PersonImportRecord::getExternalId).containsExactly("b-ok");
    }

    @Test
    void allAccountsExceptProtectedOnesAreReadInOneUnpagedQuery() {
        accounts.saveAndFlush(account("kc-x1", "sysadmin"));
        accounts.saveAndFlush(account("kc-x2", "zhangsan"));
        accounts.saveAndFlush(account("kc-x3", "xiezm"));

        List<AdminKeycloakUser> found = accounts
            .findAllExcludingUsernames(Set.of("sysadmin", "authadmin", "auditadmin", "opadmin"), Pageable.unpaged(Sort.by("id")))
            .getContent();

        assertThat(found).extracting(AdminKeycloakUser::getUsername).containsExactly("zhangsan", "xiezm");
    }

    @Test
    void mdmParentCodeColumnRoundTrips() {
        OrganizationNode node = new OrganizationNode();
        node.setName("孤立部门");
        node.setDeptCode("T02-ORPHAN");
        node.setDataLevel("DATA_INTERNAL");
        node.setMdmParentCode("9013");
        stamp(node);
        Long id = organizations.saveAndFlush(node).getId();
        entityManager.clear();
        assertThat(organizations.findById(id)).get().extracting(OrganizationNode::getMdmParentCode).isEqualTo("9013");
    }

    private PersonImportBatch batch(PersonSourceType type) {
        PersonImportBatch batch = new PersonImportBatch();
        batch.setSourceType(type);
        batch.setStatus(PersonImportStatus.COMPLETED);
        batch.setDryRun(false);
        batch.setStartedAt(Instant.parse("2026-11-17T00:00:00Z"));
        stamp(batch);
        entityManager.persist(batch);
        return batch;
    }

    private void record(PersonImportBatch batch, String keycloakId, String externalId, PersonRecordStatus status, Map<String, Object> attributes) {
        PersonImportRecord record = new PersonImportRecord();
        record.setBatch(batch);
        record.setKeycloakUserId(keycloakId);
        record.setPersonCode(externalId);
        record.setExternalId(externalId);
        record.setStatus(status);
        record.setAttributes(new java.util.LinkedHashMap<>(attributes));
        stamp(record);
        entityManager.persist(record);
    }

    private static AdminKeycloakUser account(String keycloakId, String username) {
        AdminKeycloakUser user = new AdminKeycloakUser();
        user.setKeycloakId(keycloakId);
        user.setUsername(username);
        user.setPersonSecurityLevel("GENERAL");
        stamp(user);
        return user;
    }

    /** @DataJpaTest has no auditing listener configured; created_by is NOT NULL. */
    private static <T extends AbstractAuditingEntity<?>> T stamp(T entity) {
        entity.setCreatedBy("t02-test");
        entity.setLastModifiedBy("t02-test");
        return entity;
    }
}
