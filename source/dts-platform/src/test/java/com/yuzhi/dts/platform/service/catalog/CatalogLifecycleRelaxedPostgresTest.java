package com.yuzhi.dts.platform.service.catalog;

import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.Workflow;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogClassificationSnapshot;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.modeling.imports.support.ImportDbFixture;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

@EnabledIfSystemProperty(named = "jobs.db.url", matches = ".+")
class CatalogLifecycleRelaxedPostgresTest {
    private static final String CHECKSUM = "a".repeat(64);
    private ImportDbFixture database;
    private CatalogLifecycleControlService service;
    private final GovernanceProperties governance = new GovernanceProperties();
    private CatalogDataset dataset;
    private CatalogClassificationSnapshot seal;
    private AccessChecker access;
    private CatalogManagedCopyDestructionAdapter adapter;

    @BeforeEach void setUp() throws Exception {
        database = new ImportDbFixture();
        database.jdbc.execute("create table catalog_dataset(id uuid primary key, source_id uuid, hive_database text, hive_table text, name text, enabled boolean)");
        database.jdbc.execute("create table catalog_classification_snapshot(id uuid primary key)");
        database.migrate("20260726_04_catalog_lifecycle_governance.xml");
        database.migrate("20261106_01_catalog_lifecycle_single_confirmation.xml");
        database.jdbc.execute("create table catalog_dataset_grant(dataset_id uuid, valid_to timestamp)");
        database.jdbc.execute("create table asset_grant(asset_type text, asset_id text, valid_to timestamp)");
        database.jdbc.execute("create table catalog_dataset_job(dataset_id uuid, status text, finished_at timestamp, message text, last_modified_by text, last_modified_date timestamp)");
        dataset = new CatalogDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setName("test-managed-asset");
        dataset.setType("postgresql");
        dataset.setOwner("alice");
        dataset.setOwnerDept("D1");
        dataset.setClassification("SECRET");
        dataset.setEnabled(true);
        dataset.setLifecycleStatus("ACTIVE");
        dataset.setSourceId(UUID.randomUUID());
        dataset.setHiveDatabase("public");
        dataset.setHiveTable("test_asset");
        database.jdbc.update("insert into catalog_dataset(id,name,enabled) values (?,?,true)", dataset.getId(), dataset.getName());
        seal = new CatalogClassificationSnapshot();
        seal.setId(UUID.randomUUID());
        seal.setRecordVersion(3L);
        seal.setEffectiveLevel("SECRET");
        seal.setPropagationStatus(CatalogClassificationService.STATUS_PROPAGATED);
        database.jdbc.update("insert into catalog_classification_snapshot(id) values (?)", seal.getId());
        var datasets = mock(CatalogDatasetRepository.class);
        when(datasets.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        var classifications = mock(CatalogClassificationService.class);
        when(classifications.resolve(any(), any())).thenReturn(Optional.of(seal));
        var propagation = mock(CatalogClassificationPropagationService.class);
        when(propagation.explainImpact(dataset.getId())).thenReturn(
            new CatalogClassificationPropagationService.ImpactExplanation(dataset.getId(), List.of(), List.of(), false, List.of()));
        adapter = mock(CatalogManagedCopyDestructionAdapter.class);
        when(adapter.supports(dataset)).thenReturn(true);
        access = mock(AccessChecker.class);
        when(access.canPerform(any(), any())).thenReturn(true);
        var target = new CatalogLifecycleControlService(database.jdbc, datasets, classifications, propagation,
            List.of(adapter), new ObjectMapper().findAndRegisterModules(), access);
        governance.setRelaxed(true);
        ReflectionTestUtils.setField(target, "governanceProperties", governance);
        service = database.transactional(target);
    }

    @AfterEach void close() { if (database != null) database.close(); }

    @Test void noNodeIssuesOneTimeTokenAndExecutesOrdinaryArchiveInStrictMode() {
        governance.setRelaxed(false);
        seal.setEffectiveLevel("INTERNAL");
        dataset.setClassification("INTERNAL");
        var workflows = mock(AdminWorkflowConfigClient.class);
        when(workflows.automatic(Workflow.ASSET_LIFECYCLE)).thenReturn(true);
        ReflectionTestUtils.setField(service, "workflows", workflows);
        var store = service.submit(command("STORE"), "alice");
        assertThat(store.status()).isEqualTo("APPROVED");
        assertThat(store.executionToken()).isNotBlank();
        assertThat(service.get(store.id()).executionToken()).isNull();
        var consume = new CatalogLifecycleControlService.ConsumeTokenCommand(store.executionToken(), dataset.getId(), "STORE", CHECKSUM);
        service.consume(consume, "alice");
        assertThatThrownBy(() -> service.consume(consume, "alice")).isInstanceOf(IllegalStateException.class);
        var archive = service.submit(command("ARCHIVE"), "alice");
        assertThat(archive.status()).isEqualTo("EXECUTED");
        assertThat(archive.firstApprovedBy()).isEqualTo("system");
        assertThat(archive.evidence()).containsEntry("approvalPolicy", "AUTO");
    }

    @Test void relaxedHighClassificationArchiveExecutesOnSubmissionAndKeepsAudit() {
        var result = service.submit(command("ARCHIVE"), "alice");
        assertThat(result.status()).isEqualTo("EXECUTED");
        assertThat(dataset.getLifecycleStatus()).isEqualTo("ARCHIVED");
        assertThat(result.firstApprovedBy()).isEqualTo("alice");
        assertThat(result.secondApprovedBy()).isNull();
        assertThat(result.evidence()).containsEntry("approvalPolicy", "SELF_CONFIRMATION");
        assertThat(database.jdbc.queryForList("select event_type from catalog_lifecycle_event order by occurred_at", String.class))
            .containsExactly("ARCHIVE_REQUESTED", "ARCHIVE_APPROVED", "ARCHIVE_EXECUTED");
        assertThat(database.jdbc.queryForObject("select count(*) from catalog_lifecycle_event where actor <> 'alice'", Integer.class)).isZero();
    }

    @Test void strictModeKeepsRequesterSeparationAndDualApproval() {
        governance.setRelaxed(false);
        var requested = service.submit(command("ARCHIVE"), "alice");
        assertThat(requested.status()).isEqualTo("PENDING");
        assertThatThrownBy(() -> service.approve(requested.id(), "alice", null))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("Requester cannot approve");
        assertThat(service.approve(requested.id(), "bob", null).action().status()).isEqualTo("SECOND_APPROVAL_PENDING");
        assertThat(service.approve(requested.id(), "carol", null).action().status()).isEqualTo("EXECUTED");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void relaxedModeContinuesHistoricalPendingWithoutLosingTheFirstReviewer(boolean firstReviewed) {
        governance.setRelaxed(false);
        var requested = service.submit(command("ARCHIVE"), "alice");
        if (firstReviewed) service.approve(requested.id(), "bob", "historical first decision");
        governance.setRelaxed(true);
        var result = service.approve(requested.id(), "alice", "confirm old action").action();
        assertThat(result.status()).isEqualTo("EXECUTED");
        assertThat(result.firstApprovedBy()).isEqualTo(firstReviewed ? "bob" : "alice");
        assertThat(result.secondApprovedBy()).isNull();
        assertThat(result.executedBy()).isEqualTo("alice");
    }

    @ParameterizedTest
    @ValueSource(strings = {"CREATE", "STORE"})
    void tokenActionsKeepTheirProtocolAndAllowSameActorConfirmation(String action) {
        var requested = service.submit(command(action), "alice");
        assertThat(requested.status()).isEqualTo("PENDING");
        var approved = service.approve(requested.id(), "alice", null);
        assertThat(approved.action().status()).isEqualTo("APPROVED");
        assertThat(approved.executionToken()).isNotBlank();
        assertThat(database.jdbc.queryForObject("select token_hash from catalog_lifecycle_execution_token", String.class))
            .isNotEqualTo(approved.executionToken()).hasSize(64);
        var consume = new CatalogLifecycleControlService.ConsumeTokenCommand(approved.executionToken(), dataset.getId(), action, CHECKSUM);
        service.consume(consume, "alice");
        assertThat(service.get(requested.id()).status()).isEqualTo("EXECUTED");
        assertThatThrownBy(() -> service.consume(consume, "alice"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("consumed");
    }

    @Test void continuingOldPendingPreservesBothExistingSignatures() {
        governance.setRelaxed(false);
        var requested = service.submit(command("ARCHIVE"), "alice");
        service.approve(requested.id(), "bob", "original first decision");
        database.jdbc.update("update catalog_lifecycle_control_action set second_approved_by='carol', second_approved_at=now() where id=?", requested.id());
        var historical = service.get(requested.id());
        governance.setRelaxed(true);
        var result = service.approve(requested.id(), "alice", "confirm old action").action();
        assertThat(result.status()).isEqualTo("EXECUTED");
        assertThat(result.firstApprovedBy()).isEqualTo("bob");
        assertThat(result.firstApprovedAt()).isEqualTo(historical.firstApprovedAt());
        assertThat(result.secondApprovedBy()).isEqualTo("carol");
        assertThat(result.secondApprovedAt()).isEqualTo(historical.secondApprovedAt());
        assertThat(result.executedBy()).isEqualTo("alice");
    }

    @Test void historicalPendingCannotExecuteAfterItsClassificationSealChanges() {
        governance.setRelaxed(false);
        var requested = service.submit(command("ARCHIVE"), "alice");
        governance.setRelaxed(true);
        seal.setRecordVersion(4L);
        assertThatThrownBy(() -> service.approve(requested.id(), "alice", null))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("stale");
        assertThat(service.get(requested.id()).status()).isEqualTo("PENDING");
        assertThat(dataset.getLifecycleStatus()).isEqualTo("ACTIVE");
    }

    @Test void relaxedSubmissionStillRequiresAssetPermissionAndTheExactPropagatedSeal() {
        when(access.canPerform(dataset, AssetAction.ARCHIVE)).thenReturn(false);
        assertThatThrownBy(() -> service.submit(command("ARCHIVE"), "alice")).isInstanceOf(AccessDeniedException.class);
        when(access.canPerform(dataset, AssetAction.ARCHIVE)).thenReturn(true);
        var stale = new CatalogLifecycleControlService.SubmitCommand(dataset.getId(), "ARCHIVE", CHECKSUM,
            seal.getId(), 2, "D1", null, 1);
        assertThatThrownBy(() -> service.submit(stale, "alice"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("stale");
        assertThat(database.jdbc.queryForObject("select count(*) from catalog_lifecycle_control_action", Integer.class)).isZero();
    }

    @Test void relaxedLegacyTrashAllowsTheSameActorButStrictModeDoesNot() {
        governance.setRelaxed(false);
        assertThatThrownBy(() -> service.recordLegacyTrash(dataset.getId(), UUID.randomUUID(), "alice", "alice", 30))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("Requester cannot approve");
        governance.setRelaxed(true);
        assertThat(service.recordLegacyTrash(dataset.getId(), UUID.randomUUID(), "alice", "alice", 30).status()).isEqualTo("EXECUTED");
        assertThat(dataset.getLifecycleStatus()).isEqualTo("TRASHED");
    }

    @Test void relaxedPermanentDestroyRetainsFailureEvidenceAndCanRetryWithoutASecondReviewer() {
        service.submit(command("TRASH"), "alice");
        when(adapter.destroy(any(), any())).thenReturn(CatalogManagedCopyDestructionAdapter.DestructionResult.blocked("TEST_MANAGED_COPY", "temporary failure"));
        var failed = service.submit(command("PERMANENT_DESTROY"), "alice");
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.errorMessage()).contains("temporary failure");
        when(adapter.destroy(any(), any())).thenReturn(new CatalogManagedCopyDestructionAdapter.DestructionResult(
            true, "TEST_MANAGED_COPY", List.of("managed:test_asset"), false, Map.of(), null));
        var retried = service.retryPermanentDestruction(failed.id(), "alice");
        assertThat(retried.status()).isEqualTo("EXECUTED");
        assertThat(dataset.getLifecycleStatus()).isEqualTo("DESTROYED");
        assertThat(database.jdbc.queryForObject("select count(*) from catalog_destruction_proof where second_approved_by is not null", Integer.class)).isZero();
        assertThat(database.jdbc.queryForObject("select object_manifest ->> 'confirmationPolicy' from catalog_destruction_proof order by attempt_no limit 1", String.class))
            .isEqualTo("SELF_CONFIRMATION");
        assertThat(database.jdbc.queryForList("select result_status from catalog_destruction_proof order by attempt_no", String.class))
            .containsExactly("FAILED", "SUCCEEDED");
        assertThat(database.jdbc.queryForObject("select bool_or(external_source_touched) from catalog_destruction_proof", Boolean.class)).isFalse();
    }

    private CatalogLifecycleControlService.SubmitCommand command(String action) {
        return new CatalogLifecycleControlService.SubmitCommand(dataset.getId(), action, CHECKSUM, seal.getId(),
            seal.getRecordVersion(), "D1", null, 30);
    }
}
