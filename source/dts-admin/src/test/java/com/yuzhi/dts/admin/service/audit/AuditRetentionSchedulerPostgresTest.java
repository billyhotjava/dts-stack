package com.yuzhi.dts.admin.service.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.admin.config.AuditRetentionProperties;
import com.yuzhi.dts.admin.repository.audit.AuditEntryRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class AuditRetentionSchedulerPostgresTest {

    private static final Instant CUTOFF = Instant.parse("2026-01-01T00:00:00Z");
    @Container
    static final PostgreSQLContainer<?> POSTGRES = postgres();
    private static AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;
    private AuditEntryRepository repository;

    private static PostgreSQLContainer<?> postgres() {
        var container = new PostgreSQLContainer<>(System.getProperty("dts.test.postgres.image", "postgres:17.6"));
        if (Boolean.getBoolean("dts.test.postgres.unrestricted")) {
            container.withCreateContainerCmdModifier(command ->
                command.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined"))
            );
        }
        return container;
    }

    @BeforeAll
    static void openRepositoryContext() {
        context = new AnnotationConfigApplicationContext(RepositoryConfig.class);
    }

    @AfterAll
    static void closeRepositoryContext() {
        if (context != null) context.close();
    }

    @BeforeEach
    void prepareAuditRows() {
        jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        repository = context.getBean(AuditEntryRepository.class);
        jdbc.execute("""
            drop table if exists audit_entry_target, audit_entry_detail, audit_entry cascade;
            create table audit_entry (id bigint primary key, occurred_at timestamptz not null);
            create table audit_entry_target (id bigint primary key, entry_id bigint not null references audit_entry(id));
            create table audit_entry_detail (id bigint primary key, entry_id bigint not null references audit_entry(id));
            """);
    }

    @Test
    void anUnproxiedSchedulerStillDeletesExpiredRowsThroughRepositoryTransactions() {
        entry(1, "2020-01-01T00:00:00Z", 1);
        entry(2, "2099-01-01T00:00:00Z", 1);

        scheduler(2).purgeExpiredEntries();

        assertThat(jdbc.queryForList("select id from audit_entry order by id", Long.class)).containsExactly(2L);
        assertThat(jdbc.queryForList("select entry_id from audit_entry_target", Long.class)).containsExactly(2L);
        assertThat(jdbc.queryForList("select entry_id from audit_entry_detail", Long.class)).containsExactly(2L);
    }

    @Test
    void everyRepositoryBatchWorksWithoutAnOuterTransaction() {
        entry(1, "2020-01-01T00:00:00Z", 1);

        assertThat(repository.deleteTargetsByCutoff(CUTOFF, 2)).isEqualTo(1);
        assertThat(repository.deleteDetailsByCutoff(CUTOFF, 2)).isEqualTo(1);
        assertThat(repository.deleteEntriesByCutoff(CUTOFF, 2)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from audit_entry", Integer.class)).isZero();
    }

    @Test
    void moreThanOneParentBatchIsPurgedWithoutLeavingForeignKeyChildren() {
        for (int i = 1; i <= 5; i++) entry(i, "2020-01-01T00:00:00Z", 2);
        entry(6, "2099-01-01T00:00:00Z", 1);

        scheduler(2).purgeExpiredEntries();

        assertThat(jdbc.queryForList("select id from audit_entry", Long.class)).containsExactly(6L);
        assertThat(jdbc.queryForList("select entry_id from audit_entry_target", Long.class)).containsExactly(6L);
        assertThat(jdbc.queryForList("select entry_id from audit_entry_detail", Long.class)).containsExactly(6L);
    }

    @Test
    void childBatchLimitsApplyToDeletedRowsEvenWhenOneEntryHasManyChildren() {
        entry(1, "2020-01-01T00:00:00Z", 5);

        assertThat(repository.deleteTargetsByCutoff(CUTOFF, 2)).isEqualTo(2);
        assertThat(repository.deleteDetailsByCutoff(CUTOFF, 2)).isEqualTo(2);
        assertThat(jdbc.queryForObject("select count(*) from audit_entry_target", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("select count(*) from audit_entry_detail", Integer.class)).isEqualTo(3);
    }

    @Test
    void disabledRetentionLeavesAuditRowsUntouched() {
        entry(1, "2020-01-01T00:00:00Z", 1);
        var properties = new AuditRetentionProperties();
        properties.setEnabled(false);

        new AuditRetentionScheduler(properties, repository).purgeExpiredEntries();

        assertThat(jdbc.queryForObject("select count(*) from audit_entry", Integer.class)).isEqualTo(1);
    }

    @Test
    void rowsAtTheCutoffAreRetained() {
        entry(1, "2026-01-01T00:00:00Z", 1);

        assertThat(repository.deleteTargetsByCutoff(CUTOFF, 2)).isZero();
        assertThat(repository.deleteDetailsByCutoff(CUTOFF, 2)).isZero();
        assertThat(repository.deleteEntriesByCutoff(CUTOFF, 2)).isZero();
    }


    @Test
    void registeredScheduledEntryPurgesMultipleBatchesThroughRealSpringProxies() {
        for (int i = 1; i <= 5; i++) entry(i, "2020-01-01T00:00:00Z", 2);
        entry(6, "2099-01-01T00:00:00Z", 1);
        assertThat(org.springframework.aop.support.AopUtils.isAopProxy(repository)).isTrue();
        assertThat(org.springframework.aop.support.AopUtils.isAopProxy(
            context.getBean(AuditRetentionScheduler.class))).isTrue();

        runRegisteredScheduledEntry();

        assertThat(jdbc.queryForList("select id from audit_entry", Long.class)).containsExactly(6L);
        assertThat(jdbc.queryForList("select entry_id from audit_entry_target", Long.class)).containsExactly(6L);
        assertThat(jdbc.queryForList("select entry_id from audit_entry_detail", Long.class)).containsExactly(6L);
    }

    @Test
    void failedScheduledBatchRollsBackAndTheNextRunCompletesWithoutOrphans() {
        entry(1, "2020-01-01T00:00:00Z", 5);
        entry(2, "2099-01-01T00:00:00Z", 1);
        jdbc.execute("""
            create or replace function reject_retention_test_delete() returns trigger language plpgsql as $$
            begin
                if old.id = 103 then raise exception 'intentional retention test failure'; end if;
                return old;
            end $$;
            create trigger fail_retention_batch before delete on audit_entry_target
                for each row execute function reject_retention_test_delete();
            """);

        runRegisteredScheduledEntry();

        // The first batch committed; every row of the failed second batch remains.
        assertThat(jdbc.queryForList("select id from audit_entry_target order by id", Long.class))
            .containsExactly(102L, 103L, 104L, 200L);
        assertThat(jdbc.queryForObject("select count(*) from audit_entry_detail", Integer.class)).isEqualTo(6);
        assertThat(jdbc.queryForList("select id from audit_entry order by id", Long.class)).containsExactly(1L, 2L);

        jdbc.execute("drop trigger fail_retention_batch on audit_entry_target");
        runRegisteredScheduledEntry();

        assertThat(jdbc.queryForList("select id from audit_entry", Long.class)).containsExactly(2L);
        assertThat(jdbc.queryForList("select entry_id from audit_entry_target", Long.class)).containsExactly(2L);
        assertThat(jdbc.queryForList("select entry_id from audit_entry_detail", Long.class)).containsExactly(2L);
    }

    private void runRegisteredScheduledEntry() {
        var processor = context.getBean(
            org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor.class);
        assertThat(processor.getScheduledTasks()).hasSize(1);
        processor.getScheduledTasks().iterator().next().getTask().getRunnable().run();
    }

    private AuditRetentionScheduler scheduler(int batchSize) {
        var properties = new AuditRetentionProperties();
        properties.setBatchSize(batchSize);
        return new AuditRetentionScheduler(properties, repository);
    }

    private void entry(long id, String occurredAt, int children) {
        jdbc.update("insert into audit_entry values (?, ?)", id, java.sql.Timestamp.from(Instant.parse(occurredAt)));
        for (int i = 0; i < children; i++) {
            long childId = id * 100 + i;
            jdbc.update("insert into audit_entry_target values (?, ?)", childId, id);
            jdbc.update("insert into audit_entry_detail values (?, ?)", childId, id);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @org.springframework.scheduling.annotation.EnableScheduling
    @org.springframework.context.annotation.Import(AuditRetentionScheduler.class)
    @EnableJpaRepositories(basePackageClasses = AuditEntryRepository.class)
    static class RepositoryConfig {
        @Bean
        AuditRetentionProperties retentionProperties() {
            var properties = new AuditRetentionProperties();
            properties.setBatchSize(2);
            return properties;
        }

        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan("com.yuzhi.dts.admin.domain.audit");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none", "hibernate.jdbc.time_zone", "UTC"));
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
        }
    }
}
