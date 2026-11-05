package com.yuzhi.dts.platform.service.modeling.imports.delivery;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.*;
import com.yuzhi.dts.platform.service.modeling.*;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.*;
import com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchDeliveryService.*;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider;
import com.yuzhi.dts.platform.service.modeling.warehouse.WarehousePlanActorProvider.WarehousePlanActor;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelImportBatchDeliveryDbTest {
    private static final String TENANT = "t", CHECKSUM = "b".repeat(64);
    private final UUID run = UUID.randomUUID(), plan = UUID.randomUUID(), attempt = UUID.randomUUID(), candidateId = UUID.randomUUID();
    private final Instant now = Instant.now();
    private ImportDbFixture database;
    private ModelImportBatchDeliveryService service;
    private ModelImportBatchPublicationScope scope;
    private ModelReleaseCandidateApplicationService commands;
    private final Set<UUID> hidden = new HashSet<>();
    private final Map<UUID, ModelSpecView> views = new HashMap<>();
    private final AtomicReference<CandidateView> candidate = new AtomicReference<>();
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @BeforeEach void setUp() throws Exception {
        database = new ImportDbFixture();
        for (String sql : List.of(
            "create table modeling_model_release_candidate (id uuid primary key, tenant_id text, plan_id uuid, environment text, status text, version integer, created_date timestamptz)",
            "create table modeling_pipeline_run (id uuid primary key, tenant_id text, model_spec_id uuid, model_revision integer, plan_id uuid, release_candidate_id uuid, pipeline_run_group_id uuid, run_purpose text, environment text, status text, message text, created_date timestamptz)",
            "create table modeling_model_release_candidate_entry (id uuid primary key, tenant_id text, candidate_id uuid, model_spec_id uuid, revision integer, checksum text, sort_order integer)",
            "create table modeling_model_spec_import_run (id uuid primary key, tenant_id text, plan_id uuid, status text, created_date timestamptz)",
            "create table modeling_model_spec_import_apply_attempt (id uuid primary key, tenant_id text, run_id uuid)",
            "create table modeling_model_spec_import_apply_result (id uuid primary key, attempt_id uuid, run_id uuid, seq integer, dbt_unique_id text, status text, applied_action text, model_spec_id uuid, model_revision integer, created_date timestamptz)",
            "create table modeling_model_spec (id uuid primary key, tenant_id text, plan_id uuid, domain_id uuid, revision integer, current_checksum text)",
            "create table modeling_model_spec_revision (tenant_id text, model_spec_id uuid, revision integer, contract_version integer, snapshot_json jsonb)",
            "create table modeling_model_lifecycle_event (id uuid primary key, tenant_id text, model_spec_id uuid, model_revision integer, event_type text, status text, details_json jsonb, created_date timestamptz)"
        )) database.jdbc.execute(sql);
        database.migrate("20261019_03_model_import_delivery_group.xml");
        database.jdbc.update("insert into modeling_model_spec_import_run values (?, ?, ?, 'APPLIED', ?)", run, TENANT, plan, Timestamp.from(now));
        database.jdbc.update("insert into modeling_model_spec_import_apply_attempt values (?, ?, ?)", attempt, TENANT, run);
        var actors = mock(WarehousePlanActorProvider.class); when(actors.currentActor()).thenReturn(new WarehousePlanActor("bob", "dept"));
        var plans = mock(ModelSpecPlanWriteAccessPort.class);
        when(plans.canReadPlan(TENANT, plan)).thenReturn(true); when(plans.canMaintain(TENANT, plan, "bob")).thenReturn(true);
        var access = mock(ModelSpecAccessService.class);
        when(access.capabilities(eq(TENANT), anyCollection())).thenAnswer(invocation -> {
            Collection<UUID> ids = invocation.getArgument(1);
            Map<UUID, ModelSpecAccessService.Capabilities> result = new HashMap<>();
            for (UUID id : ids) if (!hidden.contains(id)) result.put(id, new ModelSpecAccessService.Capabilities("bob", "Bob", true, true, "dept"));
            return result;
        });
        var modelRepository = mock(ModelSpecRepository.class);
        var codec = mock(ModelSpecSnapshotCodec.class);
        when(modelRepository.findCurrent(eq(TENANT), any())).thenAnswer(invocation -> {
            UUID id = invocation.getArgument(1);
            var stored = mock(ModelSpecRepository.StoredModelSpec.class); when(stored.currentSnapshot()).thenReturn(id.toString()); return Optional.of(stored);
        });
        when(codec.readView(anyString())).thenAnswer(invocation -> views.get(UUID.fromString(invocation.getArgument(0))));
        scope = new ModelImportBatchPublicationScope(database.jdbc, mapper, modelRepository, codec);
        commands = mock(ModelReleaseCandidateApplicationService.class);
        when(commands.get(eq(TENANT), eq("bob"), eq(plan), eq(candidateId))).thenAnswer(invocation -> candidate.get());
        when(commands.allowedActionsForRead(anyString(), anyString(), any(), any())).thenReturn(List.of(DeliveryAction.APPROVE));
        var quality = mock(CandidateGovernanceQualityEvidenceService.class);
        when(quality.evaluate(any())).thenReturn(new GovernanceQualitySummaryView(false, EvidenceState.PASSED, null, null, 3600, List.of()));
        service = new ModelImportBatchDeliveryService(database.jdbc, mapper, commands, scope, plans, access, actors, quality, new ReleaseActionPolicy("ALL"), TENANT);
    }
    @AfterEach void tearDown() { if (database != null) database.close(); }
    private static UUID modelId(int index) { return new UUID(1, index + 1); }

    private void seed(int count) throws Exception {
        // One shared view and batched inserts keep 500-model fixtures well inside the default per-test timeout.
        var view = mock(ModelSpecView.class);
        when(view.revision()).thenReturn(1); when(view.checksum()).thenReturn(CHECKSUM);
        when(view.dependsOn()).thenReturn(List.of()); when(view.dimensionRefs()).thenReturn(List.of());
        List<Object[]> models = new ArrayList<>(), revisions = new ArrayList<>(), results = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            UUID id = modelId(i);
            models.add(new Object[] { id, TENANT, plan, new UUID(2, 1), CHECKSUM });
            revisions.add(new Object[] { TENANT, id,
                mapper.writeValueAsString(Map.of("name", "模型 " + i, "layer", "DWD", "fields", List.of(Map.of("name", "id", "securityLevel", "INTERNAL")))) });
            results.add(new Object[] { UUID.randomUUID(), attempt, run, i, "model.demo.m" + i, id, Timestamp.from(now) });
            views.put(id, view);
        }
        database.jdbc.batchUpdate("insert into modeling_model_spec values (?, ?, ?, ?, 1, ?)", models);
        database.jdbc.batchUpdate("insert into modeling_model_spec_revision values (?, ?, 1, 2, cast(? as jsonb))", revisions);
        database.jdbc.batchUpdate("insert into modeling_model_spec_import_apply_result values (?, ?, ?, ?, ?, 'CREATED', 'CREATE', ?, 1, ?)", results);
    }
    private CandidateView pending(int count) {
        List<EntryView> entries = new ArrayList<>();
        database.jdbc.update("insert into modeling_model_release_candidate (id, tenant_id, plan_id, environment, status, version, created_date, import_run_id) values (?, ?, ?, 'dev', 'REVIEW_PENDING', 7, ?, ?)",
            candidateId, TENANT, plan, Timestamp.from(now), run);
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            UUID entryId = UUID.randomUUID();
            entries.add(new EntryView(entryId, TENANT, candidateId, plan, modelId(i), 1, CHECKSUM, UUID.randomUUID(), ImplementationMode.DBT_MANAGED, DeliveryStatus.REVIEW_PENDING, i, "MATERIALIZATION_ROOT"));
            rows.add(new Object[] { entryId, TENANT, candidateId, modelId(i), CHECKSUM, i });
        }
        database.jdbc.batchUpdate("insert into modeling_model_release_candidate_entry values (?, ?, ?, ?, 1, ?, ?)", rows);
        CandidateView result = new CandidateView(candidateId, TENANT, plan, "dev", DeliveryStatus.REVIEW_PENDING, 7, "create-key",
            "a".repeat(64), new DeliveryAuditView("alice", now.minusSeconds(10), "alice", now.minusSeconds(5), null, null, null, null),
            "alice", now, entries);
        candidate.set(result); return result;
    }

    @Test void readsFiveHundredRealRowsWithCurrentBuildAndPublicationFacts() throws Exception {
        seed(500);
        database.jdbc.update("insert into modeling_pipeline_run (id, tenant_id, model_spec_id, model_revision, plan_id, pipeline_run_group_id, run_purpose, environment, status, created_date, import_run_id) values (?, ?, ?, 1, ?, ?, 'RELEASE_BUILD', 'dev', 'BUILT', ?, ?)",
            UUID.randomUUID(), TENANT, modelId(0), plan, UUID.randomUUID(), Timestamp.from(now), run);
        database.jdbc.update("insert into modeling_model_lifecycle_event values (?, ?, ?, 1, 'RELEASE', 'PUBLISHED', '{\"environment\":\"dev\"}', ?)",
            UUID.randomUUID(), TENANT, modelId(0), Timestamp.from(now));
        long started = System.nanoTime();
        var result = service.get(run, "dev");
        assertThat(result.rows()).hasSize(500);
        assertThat(result.rows().getFirst().buildStatus()).isEqualTo("BUILT");
        assertThat(result.rows().getFirst().publishedRevision()).isEqualTo(1);
        assertThat((System.nanoTime() - started) / 1_000_000).isLessThan(3000);
    }
    @Test void ignoresBuildsOfTheSameModelFromOtherImportRunsOrCandidates() throws Exception {
        seed(1);
        UUID otherRun = UUID.randomUUID(), otherCandidate = UUID.randomUUID();
        database.jdbc.update("insert into modeling_model_release_candidate (id, tenant_id, plan_id, environment, status, version, created_date, import_run_id, review_excluded_model_ids) values (?, ?, ?, 'dev', 'BUILD_FAILED', 3, ?, ?, cast(? as jsonb))",
            otherCandidate, TENANT, plan, Timestamp.from(now), otherRun, "[\"" + modelId(0) + "\"]");
        database.jdbc.update("insert into modeling_pipeline_run (id, tenant_id, model_spec_id, model_revision, plan_id, release_candidate_id, pipeline_run_group_id, run_purpose, environment, status, created_date, import_run_id) values (?, ?, ?, 1, ?, ?, ?, 'RELEASE_BUILD', 'dev', 'FAILED', ?, ?)",
            UUID.randomUUID(), TENANT, modelId(0), plan, otherCandidate, UUID.randomUUID(), Timestamp.from(now.plusSeconds(60)), otherRun);
        var row = service.get(run, "dev").rows().getFirst();
        assertThat(row.buildStatus()).isNull();
        assertThat(row.candidateId()).isNull();
        assertThat(row.excluded()).isFalse();
    }
    @Test void doesNotDuplicateHeadsWhenLegacyAndCanonicalRevisionsCoexist() throws Exception {
        seed(1);
        database.jdbc.update("insert into modeling_model_spec_revision values (?, ?, 1, 1, '{\"name\":\"legacy\"}')", TENANT, modelId(0));
        assertThat(service.get(run, "dev").rows()).hasSize(1);
    }
    @Test void filtersHiddenModelsAndRejectsForeignRunsOrUnrelatedBuildRoots() throws Exception {
        seed(2); hidden.add(modelId(0));
        assertThat(service.get(run, "dev").rows()).extracting(BatchRow::modelSpecId).containsExactly(modelId(1));
        assertThatThrownBy(() -> service.get(UUID.randomUUID(), "dev")).hasMessageContaining("不存在");
        assertThatThrownBy(() -> service.start(run, new StartRequest(List.of(UUID.randomUUID()), "dev", "a".repeat(64), null, "key", "构建"))).hasMessageContaining("必须来自");
    }
    @Test void delegatesTheApprovalSelectionToTheSharedApplicationCommand() throws Exception {
        seed(300); var original = pending(300);
        Set<UUID> excluded = new HashSet<>();
        for (int i = 0; i < 5; i++) excluded.add(modelId(i));
        var expected = new CommandResult(original, false, List.of());
        when(commands.approve(TENANT, "bob", plan, candidateId, 7, "approve-key", "确认", excluded)).thenReturn(expected);
        assertThat(service.action(run, candidateId, "APPROVE", new ActionRequest(7, "approve-key", "确认", excluded)))
            .isSameAs(expected);
        verify(commands).approve(TENANT, "bob", plan, candidateId, 7, "approve-key", "确认", excluded);
        assertThat(original.entries()).hasSize(300);
    }

    @Test void forwardsAnEmptyApprovalSelectionToTheSharedApplicationCommand() throws Exception {
        seed(3); var original = pending(3);
        var expected = new CommandResult(original, false, List.of());
        when(commands.approve(TENANT, "bob", plan, candidateId, 7, "approve-key", "确认", Set.of())).thenReturn(expected);
        assertThat(service.action(run, candidateId, "APPROVE", new ActionRequest(7, "approve-key", "确认", Set.of())))
            .isSameAs(expected);
        verify(commands).approve(TENANT, "bob", plan, candidateId, 7, "approve-key", "确认", Set.of());
    }

    @Test void cancellationUsesTheSameActionNameAsTheAllowedActionsContract() throws Exception {
        seed(1); var original = pending(1);
        var expected = new CommandResult(original, false, List.of());
        when(commands.cancel(TENANT, "bob", plan, candidateId, 7, "cancel-key", "取消发布单")).thenReturn(expected);
        assertThat(service.action(run, candidateId, "CANCEL_CANDIDATE", new ActionRequest(7, "cancel-key", "取消发布单", Set.of())))
            .isSameAs(expected);
    }

    @Test void publicationFailureAfterApprovalKeepsTheApprovedSelectionCommitted() throws Exception {
        seed(2); var original = pending(2);
        var transitions = mock(ModelReleaseCandidateService.class);
        when(transitions.transition(eq(TENANT), eq("bob"), eq(candidateId), any())).thenAnswer(invocation -> {
            database.jdbc.update("update modeling_model_release_candidate set status='APPROVED',version=8 where id=?", candidateId);
            return new CommandResult(original, false, List.of());
        });
        var repository = mock(ModelReleaseCandidateRepository.class);
        when(repository.find(TENANT, candidateId)).thenReturn(Optional.of(original));
        var duties = mock(ReleaseDutyResolver.class);
        when(duties.currentDuties()).thenReturn(Set.of(DeliveryActorRole.RELEASE_REVIEWER));
        var approval = database.transactional(new ModelReleaseApprovalService(database.jdbc, mapper, transitions,
            repository, scope, mock(ModelSpecAccessService.class), duties));
        Set<UUID> excluded = Set.of(modelId(0));
        org.mockito.stubbing.Answer<CommandResult> approveThenFail = invocation -> {
            approval.approve(TENANT, "bob", original, 7, "approve-key", "确认", excluded);
            throw new IllegalStateException("publication admission failed");
        };
        when(commands.approve(TENANT, "bob", plan, candidateId, 7, "approve-key", "确认")).thenAnswer(approveThenFail);
        when(commands.approve(TENANT, "bob", plan, candidateId, 7, "approve-key", "确认", excluded)).thenAnswer(approveThenFail);
        service = database.transactional(service);
        assertThatThrownBy(() -> service.action(run, candidateId, "APPROVE", new ActionRequest(7, "approve-key", "确认", excluded)))
            .hasMessage("publication admission failed");
        assertThat(database.jdbc.queryForObject("select status from modeling_model_release_candidate where id=?", String.class, candidateId))
            .isEqualTo("APPROVED");
        assertThat(scope.excluded(original)).containsExactly(modelId(0));
    }

    @Test void publicationFailureDoesNotRollbackThePartialPublicationFacts() throws Exception {
        seed(1); pending(1);
        service = database.transactional(service);
        when(commands.publish(anyString(), anyString(), any(), any(), anyInt(), anyString(), anyString())).thenAnswer(invocation -> {
            database.jdbc.update("update modeling_model_release_candidate set status='PARTIAL', version=9 where id=?", candidateId);
            throw new IllegalStateException("publication transport failed");
        });
        assertThatThrownBy(() -> service.action(run, candidateId, "PUBLISH", new ActionRequest(7, "publish-key", "发布", Set.of())))
            .hasMessage("publication transport failed");
        assertThat(database.jdbc.queryForObject("select status from modeling_model_release_candidate where id=?", String.class, candidateId))
            .isEqualTo("PARTIAL");
    }

    @Test void theForwardGroupingMigrationRollsBackWithoutRemovingOriginalRows() throws Exception {
        seed(1);
        database.rollback("20261019_03_model_import_delivery_group.xml", 1);
        assertThat(database.jdbc.queryForObject("select count(*) from modeling_model_spec", Integer.class)).isEqualTo(1);
        assertThat(database.jdbc.queryForObject("select count(*) from information_schema.columns where table_schema = ? and table_name = 'modeling_pipeline_run' and column_name = 'import_run_id'", Integer.class, database.schema)).isZero();
    }
}
