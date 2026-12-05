package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuzhi.dts.platform.domain.catalog.CatalogDomain;
import com.yuzhi.dts.platform.service.audit.AuditService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import liquibase.exception.LiquibaseException;
import liquibase.exception.UnexpectedLiquibaseException;
import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(properties = { "spring.liquibase.enabled=false", "spring.jpa.hibernate.ddl-auto=none" })
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(CatalogDomainCommandService.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class CatalogDomainCodePostgresTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private CatalogDomainCommandService service;

    @Autowired
    private JdbcTemplate jdbc;

    @MockBean
    private AuditService auditService;

    @MockBean
    private CatalogDomainVisibilityService visibilityService;

    @MockBean
    private ArchitectureDictionaryWriteGuard writeGuard;

    @BeforeEach
    void prepareDomains() {
        jdbc.execute("""
            create table if not exists catalog_domain (
                id uuid primary key, name varchar(128), code varchar(64), owner varchar(64), description varchar(512),
                created_by varchar(50), created_date timestamp, last_modified_by varchar(50), last_modified_date timestamp,
                parent_id uuid, lifecycle_status varchar(16) default 'ACTIVE', access_policy varchar(16) default 'PUBLIC'
            )
            """);
    }

    @Test
    void aHistoricalCodeWithWhitespaceConflictsEvenWhenArchived() {
        jdbc.update(
            "insert into catalog_domain (id, name, code, lifecycle_status) values (?, '旧域', ?, 'ARCHIVED')",
            UUID.randomUUID(),
            "\t  FiNaNcE  \n"
        );
        assertThatThrownBy(() -> service.create(patch(" finance ")))
            .isInstanceOfSatisfying(ErrorResponseException.class, error ->
                assertThat(error.getBody().getProperties()).containsEntry("code", "CATALOG_DOMAIN_CODE_CONFLICT")
            );
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void concurrentFillsCommitOnlyOneCode(boolean sameDomain) throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = sameDomain ? first : UUID.randomUUID();
        String code = "eqp_" + first.toString().substring(0, 8);
        insertUncoded(first);
        if (!sameDomain) insertUncoded(second);

        var ready = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> fillWhenReady(ready, first, code));
            String secondCode = sameDomain ? code + "_other" : " EQP_" + first.toString().substring(0, 8) + " ";
            var b = pool.submit(() -> fillWhenReady(ready, second, secondCode));
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("SAVED", sameDomain ? "CATALOG_DOMAIN_CODE_ALREADY_SET" : "CATALOG_DOMAIN_CODE_CONFLICT");
        }
        assertThat(jdbc.queryForObject("select count(*) from catalog_domain where id in (?, ?) and code is not null", Integer.class, first, second))
            .isEqualTo(1);
    }

    @Test
    void domainDeletionRequiresAllDatasetsToBeReassigned() throws LiquibaseException {
        jdbc.execute("create table catalog_dataset (id uuid primary key, domain_id uuid, enabled boolean)");
        UUID domainId = UUID.randomUUID();
        UUID assetId = UUID.randomUUID();
        jdbc.update("insert into catalog_dataset values (?, ?, false)", assetId, domainId);

        var migration = new SpringLiquibase();
        migration.setDataSource(jdbc.getDataSource());
        migration.setChangeLog("classpath:config/liquibase/changelog/20261203_01_catalog_dataset_domain_fk.xml");
        assertThatThrownBy(migration::afterPropertiesSet)
            .isInstanceOf(UnexpectedLiquibaseException.class)
            .hasMessageContaining("存在引用已删除数据域的数据集");

        insertUncoded(domainId);
        migration.afterPropertiesSet();
        assertThatThrownBy(() -> service.delete(domainId))
            .isInstanceOfSatisfying(ResponseStatusException.class, error -> {
                assertThat(error.getStatusCode().value()).isEqualTo(409);
                assertThat(error.getReason()).contains("1 个数据集");
            });
        assertThatThrownBy(() -> jdbc.update("delete from catalog_domain where id = ?", domainId))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasStackTraceContaining("fk_catalog_dataset_domain");

        jdbc.update("update catalog_dataset set domain_id = null where id = ?", assetId);
        service.delete(domainId);
        assertThat(jdbc.queryForObject("select count(*) from catalog_domain where id = ?", Integer.class, domainId)).isZero();
        assertThatThrownBy(() -> jdbc.update("update catalog_dataset set domain_id = ? where id = ?", domainId, assetId))
            .isInstanceOf(DataIntegrityViolationException.class)
            .hasStackTraceContaining("fk_catalog_dataset_domain");
    }

    private void insertUncoded(UUID id) {
        jdbc.update("insert into catalog_domain (id, name, created_by) values (?, '设备域', 'test')", id);
    }

    private String fillWhenReady(CyclicBarrier ready, UUID id, String code) throws Exception {
        ready.await(5, TimeUnit.SECONDS);
        try {
            service.update(id, patch(code), true);
            return "SAVED";
        } catch (ErrorResponseException conflict) {
            return (String) conflict.getBody().getProperties().get("code");
        }
    }

    private CatalogDomain patch(String code) {
        CatalogDomain patch = new CatalogDomain();
        patch.setName("设备域");
        patch.setCode(code);
        return patch;
    }
}
