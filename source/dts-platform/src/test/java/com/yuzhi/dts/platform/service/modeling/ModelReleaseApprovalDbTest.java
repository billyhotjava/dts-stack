package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.ModelReleaseCandidateRepository;
import com.yuzhi.dts.platform.repository.modeling.ModelSpecRepository;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ModelSpecView;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.modeling.imports.delivery.ModelImportBatchPublicationScope;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** The fixture is an isolated schema in the explicitly supplied ephemeral PostgreSQL database. */
@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class ModelReleaseApprovalDbTest {
    private static final String TENANT = "approval-test", CHECKSUM = "a".repeat(64);
    private final UUID id = UUID.randomUUID(), plan = UUID.randomUUID();
    private final List<UUID> models = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    private final Instant now = Instant.now();
    private ImportDbFixture database;
    private ModelReleaseApprovalService service;
    private ModelReleaseCandidateService commands;
    private ModelReleaseCandidateRepository repository;
    private ModelImportBatchPublicationScope scope;
    private ModelSpecAccessService access;
    private CandidateView original;

    @BeforeEach void setUp() throws Exception {
        database = new ImportDbFixture();
        database.jdbc.execute("""
            create table modeling_model_release_candidate (
                id uuid primary key, tenant_id text, status text, version integer,
                review_excluded_model_ids jsonb not null default '[]', review_selection_hash text)
            """);
        database.jdbc.execute("""
            create table modeling_model_spec (
                id uuid primary key, tenant_id text, revision integer, current_checksum text)
            """);
        database.jdbc.update("insert into modeling_model_release_candidate (id,tenant_id,status,version) values (?,?,'REVIEW_PENDING',7)", id, TENANT);
        List<EntryView> entries = new ArrayList<>();
        var modelRepository = mock(ModelSpecRepository.class);
        var codec = mock(ModelSpecSnapshotCodec.class);
        var view = mock(ModelSpecView.class);
        when(view.revision()).thenReturn(1);
        when(view.checksum()).thenReturn(CHECKSUM);
        when(view.dependsOn()).thenReturn(List.of());
        when(view.dimensionRefs()).thenReturn(List.of());
        when(codec.readView(anyString())).thenReturn(view);
        for (UUID model : models) {
            database.jdbc.update("insert into modeling_model_spec values (?,?,1,?)", model, TENANT, CHECKSUM);
            entries.add(new EntryView(UUID.randomUUID(), TENANT, id, plan, model, 1, CHECKSUM,
                UUID.randomUUID(), ImplementationMode.DBT_MANAGED, DeliveryStatus.REVIEW_PENDING, entries.size(), "MATERIALIZATION_ROOT"));
            var stored = mock(ModelSpecRepository.StoredModelSpec.class);
            when(stored.currentSnapshot()).thenReturn(model.toString());
            when(modelRepository.findCurrent(TENANT, model)).thenReturn(Optional.of(stored));
        }
        original = candidate(DeliveryStatus.REVIEW_PENDING, 7, entries);
        var mapper = new ObjectMapper().findAndRegisterModules();
        scope = spy(new ModelImportBatchPublicationScope(database.jdbc, mapper, modelRepository, codec));
        commands = mock(ModelReleaseCandidateService.class);
        repository = mock(ModelReleaseCandidateRepository.class);
        when(repository.find(TENANT, id)).thenAnswer(invocation -> Optional.of(current()));
        access = mock(ModelSpecAccessService.class);
        var duties = mock(ReleaseDutyResolver.class);
        when(duties.currentDuties()).thenReturn(Set.of(DeliveryActorRole.RELEASE_REVIEWER));
        when(commands.transition(eq(TENANT), eq("bob"), eq(id), any())).thenAnswer(invocation -> {
            TransitionCommand command = invocation.getArgument(3);
            database.jdbc.update("update modeling_model_release_candidate set status='APPROVED',version=? where id=?",
                command.expectedVersion() + 1, id);
            return new CommandResult(current(), false, List.of());
        });
        service = database.transactional(new ModelReleaseApprovalService(
            database.jdbc, mapper, commands, repository, scope, access, duties));
    }

    @AfterEach void tearDown() { if (database != null) database.close(); }

    @Test void ordinaryMultiModelApprovalFreezesTheSelectionBeforeItsStatusTransition() {
        when(commands.transition(eq(TENANT), eq("bob"), eq(id), any())).thenAnswer(invocation -> {
            assertThat(scope.selected(original).entries()).extracting(EntryView::modelSpecId).containsExactly(models.get(1), models.get(2));
            database.jdbc.update("update modeling_model_release_candidate set status='APPROVED',version=8 where id=?", id);
            return new CommandResult(current(), false, List.of());
        });
        var result = approve(Set.of(models.getFirst()));
        assertThat(result.candidate().status()).isEqualTo(DeliveryStatus.APPROVED);
        assertThat(scope.excluded(original)).containsExactly(models.getFirst());
        assertThat(original.entries()).hasSize(3);
        assertThat(selectionHash()).isNotBlank();
    }

    @Test void changedModelIsExcludedWithoutChangingTheOriginalBuildScope() {
        database.jdbc.update("update modeling_model_spec set revision=2 where id=?", models.getFirst());
        approve(Set.of());
        assertThat(scope.excluded(original)).containsExactly(models.getFirst());
        assertThat(original.entries()).hasSize(3);
    }

    @Test void transitionFailureRollsBackTheSelectionAndStatusTogether() {
        when(commands.transition(eq(TENANT), eq("bob"), eq(id), any())).thenAnswer(invocation -> {
            database.jdbc.update("update modeling_model_release_candidate set status='APPROVED',version=8 where id=?", id);
            throw new IllegalStateException("approval audit failed");
        });
        assertThatThrownBy(() -> approve(Set.of(models.getFirst()))).hasMessage("approval audit failed");
        assertThat(scope.excluded(original)).isEmpty();
        assertThat(selectionHash()).isNull();
        assertThat(current().status()).isEqualTo(DeliveryStatus.REVIEW_PENDING);
        assertThat(current().version()).isEqualTo(7);
    }

    @Test void excludedDependencyRejectsTheApprovalBeforeAnyStateWrite() {
        doThrow(new ModelReleaseCandidateException("MODEL_IMPORT_REVIEW_DEPENDENCY_EXCLUDED", "依赖被剔除",
            ModelReleaseCandidateException.Kind.CONFLICT)).when(scope).requireDependencyClosure(any(), eq(Set.of(models.getFirst())));
        assertThatThrownBy(() -> approve(Set.of(models.getFirst()))).hasMessage("依赖被剔除");
        assertThat(current().status()).isEqualTo(DeliveryStatus.REVIEW_PENDING);
        assertThat(scope.excluded(original)).isEmpty();
        verifyNoInteractions(commands);
    }

    @Test void staleCallerSnapshotCannotOverrideTheCurrentDatabaseVersion() {
        database.jdbc.update("update modeling_model_release_candidate set version=8 where id=?", id);
        assertThatThrownBy(() -> approve(Set.of())).isInstanceOf(ModelReleaseCandidateException.class);
        assertThat(current().version()).isEqualTo(8);
        assertThat(selectionHash()).isNull();
        verifyNoInteractions(commands);
    }

    @Test void rejectsForeignAndEmptySelectionsBeforeTransitioning() {
        assertThatThrownBy(() -> approve(Set.of(UUID.randomUUID()))).isInstanceOf(ModelReleaseCandidateException.class);
        assertThatThrownBy(() -> approve(Set.copyOf(models))).isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(commands);
    }

    @Test void replayOfAnApprovedSelectionReturnsTheCurrentPublicationState() throws Exception {
        replay(DeliveryStatus.PARTIAL, hash(Set.of(models.getFirst())), Set.of(models.getFirst()));
        var result = approve(Set.of(models.getFirst()));
        assertThat(result.replayed()).isTrue();
        assertThat(result.candidate().status()).isEqualTo(DeliveryStatus.PARTIAL);
        assertThat(result.candidate().version()).isEqualTo(11);
        assertThat(scope.excluded(original)).containsExactly(models.getFirst());
    }

    @Test void legacyApprovalWithoutASelectionRecordCanReplayAndReturnCurrentState() throws Exception {
        replay(DeliveryStatus.PUBLISHED, null, Set.of());
        var result = approve(Set.of());
        assertThat(result.replayed()).isTrue();
        assertThat(result.candidate().status()).isEqualTo(DeliveryStatus.PUBLISHED);
        assertThat(result.candidate().version()).isEqualTo(11);
        verify(commands).transition(TENANT, "bob", id, new TransitionCommand(7, DeliveryStatus.APPROVED, "approve-key", "确认"));
    }

    @Test void legacyApprovalCannotReplayWithANewExclusion() throws Exception {
        replay(DeliveryStatus.APPROVED, null, Set.of());
        assertThatThrownBy(() -> approve(Set.of(models.getFirst()))).isInstanceOf(ModelReleaseCandidateException.class);
        assertThat(scope.excluded(original)).isEmpty();
        verifyNoInteractions(commands);
    }

    @Test void anotherActorCannotReplayTheApprovalReceipt() throws Exception {
        replay(DeliveryStatus.PUBLISHED, null, Set.of());
        assertThatThrownBy(() -> service.approve(TENANT, "carol", original, 7, "approve-key", "确认", Set.of()))
            .isInstanceOf(ModelReleaseCandidateException.class);
        verifyNoInteractions(commands);
    }

    private CommandResult approve(Set<UUID> excluded) {
        return service.approve(TENANT, "bob", original, 7, "approve-key", "确认", excluded);
    }

    private void replay(DeliveryStatus status, String hash, Set<UUID> excluded) throws Exception {
        database.jdbc.update("""
            update modeling_model_release_candidate set status=?,version=11,
                review_selection_hash=?,review_excluded_model_ids=cast(? as jsonb) where id=?
            """, status.name(), hash, new ObjectMapper().writeValueAsString(excluded), id);
        when(repository.findCommandByIdempotencyKey(TENANT, "approve-key")).thenReturn(Optional.of(
            new CommandEventView(UUID.randomUUID(), TENANT, id, plan, 8, CommandEventType.STATUS_CHANGED,
                DeliveryStatus.REVIEW_PENDING, DeliveryStatus.APPROVED, "bob", now, "确认", "approve-key", CHECKSUM, "{}")));
        when(commands.transition(eq(TENANT), eq("bob"), eq(id), any())).thenReturn(
            new CommandResult(candidate(DeliveryStatus.APPROVED, 8, original.entries()), true, List.of()));
    }

    private CandidateView current() {
        return database.jdbc.queryForObject("select status,version from modeling_model_release_candidate where id=?",
            (row, index) -> candidate(DeliveryStatus.valueOf(row.getString("status")), row.getInt("version"), original.entries()), id);
    }

    private CandidateView candidate(DeliveryStatus status, int version, List<EntryView> entries) {
        boolean approved = status != DeliveryStatus.REVIEW_PENDING;
        boolean published = status == DeliveryStatus.PUBLISHED || status == DeliveryStatus.PARTIAL;
        List<EntryView> currentEntries = entries.stream().map(entry -> new EntryView(
            entry.id(), entry.tenantId(), entry.candidateId(), entry.planId(), entry.modelSpecId(), entry.revision(),
            entry.checksum(), entry.implementationId(), entry.implementationMode(), status, entry.sortOrder(), entry.selectedReason())).toList();
        return new CandidateView(id, TENANT, plan, "dev", status, version, "create-key", CHECKSUM,
            new DeliveryAuditView("alice", now.minusSeconds(10), "alice", now.minusSeconds(5),
                approved ? "bob" : null, approved ? now.minusSeconds(2) : null,
                published ? "bob" : null, published ? now.minusSeconds(1) : null),
            "alice", now, currentEntries);
    }

    private String selectionHash() {
        return database.jdbc.queryForObject("select review_selection_hash from modeling_model_release_candidate where id=?", String.class, id);
    }

    private static String hash(Set<UUID> excluded) throws Exception {
        String value = "7|approve-key|确认|" + new TreeSet<>(excluded);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
