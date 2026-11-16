package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelLifecycleRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentity;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway.ModelingUser;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.ImplementationView;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.InputMode;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** S10DC-134: different models in one plan must compile without a plan-lock upgrade deadlock. */
@Testcontainers
class ModelLifecycleConcurrentCompilePostgresTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @ParameterizedTest
    @ValueSource(ints = {5, 10})
    void concurrentModelsInOnePlanAllCompile(int count) throws Exception {
        String schema = "compile_" + UUID.randomUUID().toString().replace("-", "");
        var admin = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        admin.execute("create schema " + schema);
        String url = POSTGRES.getJdbcUrl() + (POSTGRES.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=" + schema;
        var dataSource = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
            create table modeling_warehouse_plan (id uuid primary key, tenant_id text, lifecycle_status text, owner_department_id text);
            create table modeling_model_spec (id uuid primary key, tenant_id text, plan_id uuid, domain_id uuid,
                model_type text, status text, owner_id text, owner_display_name text);
            create table modeling_model_access (tenant_id text, model_spec_id uuid, revoked_at timestamptz,
                permission text, grantee_type text, grantee_id text);
            """);
        UUID plan = UUID.randomUUID(), domain = UUID.randomUUID();
        jdbc.update("insert into modeling_warehouse_plan values (?, 'tenant', 'DRAFT', 'dept')", plan);
        var readAccess = mock(ModelSpecDomainReadAccessPort.class);
        when(readAccess.visibleDomainIds()).thenReturn(Set.of(domain));
        var access = new ModelSpecAccessService(jdbc, mock(AdminDirectoryGateway.class), readAccess,
            mock(ModelingPermissionAudit.class), "tenant");
        var arrivedAtPlan = new CountDownLatch(count);
        var repository = new ModelSpecRepository(jdbc, new ObjectMapper()) {
            @Override
            public Optional<PlanState> lockPlan(String tenant, UUID planId) {
                var result = super.lockPlan(tenant, planId);
                // Hold acquired locks briefly so concurrent transactions overlap on the real plan row.
                arrivedAtPlan.countDown();
                try {
                    arrivedAtPlan.await(200, TimeUnit.MILLISECONDS);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(error);
                }
                return result;
            }
        };
        var models = mock(ModelSpecApplicationService.class);
        var lifecycle = mock(ModelLifecycleRepository.class);
        var gates = mock(ModelSpecStageGateService.class);
        var service = new ModelLifecycleService(models, repository, lifecycle, gates,
            new ModelSpecPlanWriteAccessAdapter(access), mock(ModelLifecycleCompilerPort.class),
            mock(ModelLifecycleTestEvidencePort.class), Clock.systemUTC());
        var ids = new ArrayList<UUID>();
        String checksum = "a".repeat(64);
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            jdbc.update("insert into modeling_model_spec values (?, 'tenant', ?, ?, 'DIMENSION', 'DRAFT', null, null)", id, plan, domain);
            var model = mock(ModelSpecView.class);
            when(model.id()).thenReturn(id);
            when(model.planId()).thenReturn(plan);
            when(model.revision()).thenReturn(1);
            when(model.checksum()).thenReturn(checksum);
            when(model.implementationMode()).thenReturn(ImplementationMode.DBT_MANAGED);
            when(models.get("tenant", id)).thenReturn(model);
            var owner = new ImplementationView(UUID.randomUUID(), id, plan, 1, checksum, ImplementationMode.DBT_MANAGED,
                "dts", "model.dts.m_" + i, "ACTIVE", 1, checksum, InputMode.GENERATED, List.of(), List.of(), Map.of(), "table");
            when(lifecycle.findImplementation("tenant", id)).thenReturn(Optional.of(owner));
            when(lifecycle.lockImplementation("tenant", id, owner)).thenReturn(true);
            when(lifecycle.currentArtifactTypes("tenant", id, owner)).thenReturn(Set.of("SQL", "SCHEMA"));
            when(lifecycle.listArtifacts("tenant", id, 1)).thenReturn(List.of());
            when(gates.evaluateAll("tenant", id)).thenReturn(List.of(new ModelSpecStageGateService.GateView(id, 1, checksum,
                ModelSpecStageGateService.Stage.IMPLEMENTATION_READY, ModelSpecStageGateService.GateStatus.READY, List.of())));
        }
        var user = mock(ModelingUser.class);
        when(user.id()).thenReturn("alice");
        when(user.roles()).thenReturn(List.of("ROLE_ADMIN"));
        var start = new CyclicBarrier(count);
        var failures = new ArrayList<Throwable>();
        try (var pool = Executors.newFixedThreadPool(count)) {
            var tasks = new ArrayList<Future<?>>();
            for (UUID id : ids) tasks.add(pool.submit(() -> {
                try (var identity = mockStatic(ModelingIdentity.class)) {
                    identity.when(ModelingIdentity::current).thenReturn(user);
                    identity.when(() -> ModelingIdentity.matchesActor("alice")).thenReturn(true);
                    identity.when(() -> ModelingIdentity.department("dept")).thenReturn(true);
                    start.await(10, TimeUnit.SECONDS);
                    new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(status ->
                        service.compile("tenant", "alice", id, new ModelSpecApplicationService.ExpectedVersion(id, 1, checksum),
                            new ModelLifecycleService.ExpectedImplementationVersion(id, 1, checksum), "compile-" + id));
                }
                return null;
            }));
            for (var task : tasks) {
                try { task.get(30, TimeUnit.SECONDS); }
                catch (ExecutionException error) { failures.add(error.getCause()); }
            }
        }
        assertThat(failures).as("all concurrent compile requests must commit").isEmpty();
        verify(lifecycle, times(count)).promoteImportedArtifactsToCompiled(eq("tenant"), any(), any(), any());
    }
}
