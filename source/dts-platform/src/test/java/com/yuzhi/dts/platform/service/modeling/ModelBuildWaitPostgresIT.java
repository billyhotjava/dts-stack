package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelBuildWaitRepository.*;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.service.modeling.ModelImplementationDependencyService.*;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelMaterializationPlanContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import javax.sql.DataSource;
import liquibase.*;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** Uses only an explicitly supplied disposable f2_ database. No Spring application or production datasource. */
@EnabledIfEnvironmentVariable(named = "DTS_F2_PG_URL", matches = ".+")
class ModelBuildWaitPostgresIT {
    private static final String TENANT = "review";
    private static final String ACTOR = "maintainer";
    private final UUID plan = UUID.randomUUID();
    private final UUID model = UUID.randomUUID();
    private final UUID candidateId = UUID.randomUUID();
    private final Group group = new Group(TENANT, plan, "dev");
    private String url, user, password, schema;
    private DataSource dataSource;
    private JdbcTemplate jdbc;
    private SnapshotWaitRepository waits;
    private final ModelImplementationDependencyService dependencies = mock(ModelImplementationDependencyService.class);
    private final ModelReleaseCandidateApplicationService candidates = mock(ModelReleaseCandidateApplicationService.class);
    private final ModelReleaseCandidateRepository repository = mock(ModelReleaseCandidateRepository.class);
    private final ModelReleaseCandidateBuildService builds = mock(ModelReleaseCandidateBuildService.class);
    private final ModelingExecutionAuthorization authorization = mock(ModelingExecutionAuthorization.class);
    private ModelBuildWaitService service;

    @BeforeEach
    void prepare() throws Exception {
        url = System.getenv("DTS_F2_PG_URL"); user = System.getenv("DTS_F2_PG_USER"); password = System.getenv("DTS_F2_PG_PASSWORD");
        schema = "qa_wait_" + UUID.randomUUID().toString().replace("-", "");
        try (var c = DriverManager.getConnection(url, user, password); var s = c.createStatement()) {
            try (var r = s.executeQuery("select current_database()")) { r.next(); assertThat(r.getString(1)).startsWith("f2_"); }
            s.execute("create schema " + schema);
        }
        dataSource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
        jdbc = new JdbcTemplate(dataSource);
        try (var c = dataSource.getConnection(); var resources = new ClassLoaderResourceAccessor()) {
            var database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(c));
            database.setDefaultSchemaName(schema); database.setLiquibaseSchemaName(schema);
            try (var liquibase = new Liquibase("config/liquibase/changelog/20261102_05_model_build_wait.xml", resources, database)) {
                liquibase.update(new Contexts(), new LabelExpression());
            }
        }
        jdbc.execute("create table modeling_model_release_candidate_entry(tenant_id text, candidate_id uuid, model_spec_id uuid, revision integer, implementation_revision integer)");
        jdbc.execute("create table trial_side_effect(candidate_id uuid)");
        waits = new SnapshotWaitRepository(jdbc);
        service = new ModelBuildWaitService(waits, dependencies, candidates, repository, builds, authorization, new DataSourceTransactionManager(dataSource));
        var spec = mock(ModelSpecView.class); when(spec.id()).thenReturn(model); when(spec.revision()).thenReturn(1);
        var implementation = mock(ImplementationView.class); when(implementation.implementationRevision()).thenReturn(1);
        var resolution = new PlanResolution(List.of(model), Map.of(model, new ResolvedModel(spec, implementation, null)), Map.of());
        when(dependencies.resolvePlan(eq(TENANT), eq(plan), anyList())).thenReturn(resolution);
        when(repository.listActiveForPlan(TENANT, plan)).thenReturn(List.of());
        var preview = mock(Preview.class); when(preview.blockers()).thenReturn(List.of());
        when(candidates.previewMaterializationPlan(eq(TENANT), eq(ACTOR), eq(plan), any())).thenReturn(preview);
        var candidate = mock(CandidateView.class); when(candidate.id()).thenReturn(candidateId); when(candidate.status()).thenReturn(DeliveryStatus.BUILDING);
        var commandResult = new CommandResult(candidate, false, List.of(), List.of());
        when(builds.build(eq(TENANT), eq(ACTOR), eq(plan), anyString(), any())).thenAnswer(call -> {
            jdbc.update("insert into trial_side_effect values (?)", candidateId);
            jdbc.update("insert into modeling_model_release_candidate_entry values (?,?,?,?,?)", TENANT, candidateId, model, 1, 1);
            return commandResult;
        });
        register();
    }

    @AfterEach
    void cleanup() throws Exception {
        if (schema != null) try (var c = DriverManager.getConnection(url, user, password); var s = c.createStatement()) {
            s.execute("drop schema " + schema + " cascade");
        }
    }

    @Test
    void aSuccessfulCancellationAfterTheSnapshotPreventsAnyBuild() {
        waits.afterSnapshot = rows -> {
            try (var executor = Executors.newSingleThreadExecutor()) {
                assertThat(executor.submit(() -> waits.cancel(TENANT, plan, "dev", List.of(model), ACTOR)).get(10, TimeUnit.SECONDS)).isEqualTo(1);
            } catch (Exception failure) { throw new AssertionError(failure); }
        };

        var result = service.advance(group);

        assertThat(result.startedCandidates()).isEmpty();
        verifyNoInteractions(builds);
        assertThat(waits.latest(TENANT, plan, "dev").getFirst().status()).isEqualTo(Status.CANCELLED);
        assertThat(jdbc.queryForObject("select count(*) from trial_side_effect", Integer.class)).isZero();
    }

    @Test
    void replacingARequestInvalidatesItsOldIdentityAndIntent() {
        var before = waits.waiting(group).getFirst();
        register();
        var after = waits.waiting(group).getFirst();
        assertThat(after.id()).isNotEqualTo(before.id());
        assertThat(ModelBuildWaitService.intent(List.of(after))).isNotEqualTo(ModelBuildWaitService.intent(List.of(before)));
    }

    @Test
    void replacingARequestAfterTheSnapshotCannotStartItsOldIntent() {
        waits.afterSnapshot = rows -> register();
        assertThat(service.advance(group).startedCandidates()).isEmpty();
        verifyNoInteractions(builds);
        assertThat(waits.latest(TENANT, plan, "dev").getFirst().status()).isEqualTo(Status.WAITING);
        assertThat(service.advance(group).startedCandidates()).containsExactly(candidateId);
    }

    @Test
    void theCandidateAndStartedWaitCommitTogether() {
        service.advance(group);
        var row = waits.latest(TENANT, plan, "dev").getFirst();
        assertThat(row.status()).isEqualTo(Status.STARTED);
        assertThat(row.candidateId()).isEqualTo(candidateId);
        assertThat(jdbc.queryForObject("select count(*) from trial_side_effect", Integer.class)).isEqualTo(1);
    }

    @Test
    void aConcurrentCancelCannotSucceedOnceTheTrialOwnsTheWait() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pendingCancel = new java.util.concurrent.atomic.AtomicReference<Future<Integer>>();
            waits.beforePinCheck = () -> {
                var future = executor.submit(() -> waits.cancel(TENANT, plan, "dev", List.of(model), ACTOR));
                pendingCancel.set(future);
                assertThatThrownBy(() -> future.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            };
            service.advance(group);
            assertThat(pendingCancel.get().get(10, TimeUnit.SECONDS)).isZero();
            assertThat(waits.latest(TENANT, plan, "dev").getFirst().status()).isEqualTo(Status.STARTED);
        }
    }

    @Test
    void aDifferentImplementationPinRollsBackTheBuildBeforeDroppingTheWait() {
        waits.beforePinCheck = () -> jdbc.update("update modeling_model_release_candidate_entry set implementation_revision=2");
        var result = service.advance(group);
        assertThat(result.startedCandidates()).isEmpty();
        var row = waits.latest(TENANT, plan, "dev").getFirst();
        assertThat(row.status()).isEqualTo(Status.DROPPED);
        assertThat(row.outcomeCode()).isEqualTo("MODEL_CHANGED_WHILE_WAITING");
        assertThat(jdbc.queryForObject("select count(*) from trial_side_effect", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from modeling_model_release_candidate_entry", Integer.class)).isZero();
    }

    @Test
    void failingToRecordStartedRollsBackTheCandidateAndKeepsTheWaitRetryable() {
        waits.beforeMarkStarted = () -> jdbc.update("update modeling_build_wait set status='CANCELLED'");
        service.advance(group);
        var row = waits.latest(TENANT, plan, "dev").getFirst();
        assertThat(row.status()).isEqualTo(Status.WAITING);
        assertThat(row.attemptCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from trial_side_effect", Integer.class)).isZero();
    }

    @Test
    void waitingAfterReadsOnlyTheOpenWaitsOfTheGivenStructureBuilds() {
        UUID structure = UUID.randomUUID();
        UUID otherStructure = UUID.randomUUID();
        UUID cancelledModel = UUID.randomUUID();
        UUID otherModel = UUID.randomUUID();
        waits.register(TENANT, plan, "dev", "WITH_MISSING_UPSTREAMS", ACTOR, structure,
            List.of(new NewWait(model, 1, 1), new NewWait(cancelledModel, 1, 1)));
        waits.register(TENANT, plan, "dev", "WITH_MISSING_UPSTREAMS", ACTOR, otherStructure, List.of(new NewWait(otherModel, 1, 1)));
        waits.cancel(TENANT, plan, "dev", List.of(cancelledModel), ACTOR);

        assertThat(waits.waitingAfter(TENANT, List.of(structure))).extracting(ModelBuildWaitRepository.Wait::modelSpecId).containsExactly(model);
        assertThat(waits.waitingAfter(TENANT, List.of(structure, otherStructure)))
            .extracting(ModelBuildWaitRepository.Wait::modelSpecId).containsExactlyInAnyOrder(model, otherModel);
        assertThat(waits.waitingAfter("other-tenant", List.of(structure))).isEmpty();
        assertThat(waits.waitingAfter(TENANT, List.of())).isEmpty();
    }

    private void register() {
        waits.register(TENANT, plan, "dev", "WITH_MISSING_UPSTREAMS", ACTOR, null, List.of(new NewWait(model, 1, 1)));
    }

    private static class SnapshotWaitRepository extends ModelBuildWaitRepository {
        private Consumer<List<Wait>> afterSnapshot;
        private Runnable beforePinCheck;
        private Runnable beforeMarkStarted;
        SnapshotWaitRepository(JdbcTemplate jdbc) { super(jdbc); }
        @Override public boolean matchesBuild(Wait row, UUID candidateId) {
            if (beforePinCheck != null) beforePinCheck.run();
            return super.matchesBuild(row, candidateId);
        }
        @Override public int markStarted(Collection<UUID> ids, UUID candidateId) {
            if (beforeMarkStarted != null) beforeMarkStarted.run();
            return super.markStarted(ids, candidateId);
        }
        @Override public List<Wait> waiting(Group group) {
            var rows = super.waiting(group);
            var callback = afterSnapshot; afterSnapshot = null;
            if (callback != null) callback.accept(rows);
            return rows;
        }
    }
}
