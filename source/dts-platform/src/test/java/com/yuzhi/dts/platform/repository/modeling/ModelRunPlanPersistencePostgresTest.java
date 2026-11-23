package com.yuzhi.dts.platform.repository.modeling;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Budget;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Mode;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Request;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.Target;
import com.yuzhi.dts.platform.service.modeling.ModelRunPlanContract.View;
import com.zaxxer.hikari.HikariDataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class ModelRunPlanPersistencePostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @Test
    void commitsThePlanWithAutoCommitDisabledAndPreservesItOnRetry() {
        var independentJdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        independentJdbc.execute("""
            create table modeling_run_plan (
                id uuid primary key, tenant_id varchar(100) not null, plan_id uuid not null,
                binding_id uuid not null, binding_version integer not null, checksum varchar(64) not null,
                document jsonb not null, created_by varchar(255) not null, created_at timestamptz not null,
                expires_at timestamptz not null, consumed_run_group_id uuid
            )
            """);

        var mapper = new ObjectMapper().findAndRegisterModules();
        var independentPlans = new ModelRunPlanRepository(independentJdbc, mapper);
        UUID id = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID bindingId = UUID.randomUUID();
        View original = plan(id, planId, bindingId, "a".repeat(64));

        try (var pool = new HikariDataSource()) {
            pool.setJdbcUrl(POSTGRES.getJdbcUrl());
            pool.setUsername(POSTGRES.getUsername());
            pool.setPassword(POSTGRES.getPassword());
            pool.setAutoCommit(false);
            var transactionAdvice = new TransactionInterceptor();
            transactionAdvice.setTransactionManager(new DataSourceTransactionManager(pool));
            transactionAdvice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
            var factory = new ProxyFactory(new ModelRunPlanRepository(new JdbcTemplate(pool), mapper));
            factory.addAdvice(transactionAdvice);
            var repository = (ModelRunPlanRepository) factory.getProxy();

            repository.save("tenant", "operator", original);

            assertThat(repository.find("tenant", planId, id)).contains(original);
            assertThat(independentPlans.find("tenant", planId, id)).contains(original);

            repository.save("tenant", "operator", plan(id, planId, bindingId, "b".repeat(64)));

            assertThat(independentPlans.find("tenant", planId, id)).contains(original);
        }
    }

    private static View plan(UUID id, UUID planId, UUID bindingId, String checksum) {
        Instant now = Instant.parse("2026-11-23T00:00:00Z");
        return new View(
            id, planId, bindingId, 1, "dev", "warehouse", new Target(UUID.randomUUID(), "warehouse", "public", "credential"),
            "c".repeat(64), "d".repeat(64), "e".repeat(64), checksum,
            new Request(1, Mode.INITIALIZE, List.of(), null, new Budget(100, 100, BigDecimal.TEN, 60, 1)),
            List.of(), List.of(), List.of(), now, now.plusSeconds(300), null
        );
    }
}
