package com.yuzhi.dts.platform.service.modeling.imports.delivery;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.repository.modeling.*;
import com.yuzhi.dts.platform.service.modeling.*;
import com.yuzhi.dts.platform.service.modeling.ModelLifecycleContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelReleaseCandidateContract.*;
import com.yuzhi.dts.platform.service.modeling.ModelSpecContract.ImplementationMode;
import com.yuzhi.dts.platform.service.ops.WarehousePlanOperationsReadPort;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class ModelImportBatchReadActionsTest {
    private final UUID plan = UUID.randomUUID(), id = UUID.randomUUID(), model = UUID.randomUUID();
    private final ModelReleaseCandidateRepository repository = mock(ModelReleaseCandidateRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private ModelReleaseCandidateApplicationService service;
    @BeforeEach void setUp() {
        var plans = mock(ModelSpecPlanWriteAccessPort.class);
        when(plans.canReadPlan("t", plan)).thenReturn(true); when(plans.canMaintain("t", plan, "alice")).thenReturn(true);
        when(plans.canMaintain("t", plan, "charlie")).thenReturn(true);
        var reads = mock(WarehousePlanOperationsReadPort.class); when(reads.canReadPlan(plan)).thenReturn(true);
        var duties = mock(ReleaseDutyResolver.class); when(duties.currentDuties()).thenReturn(EnumSet.allOf(DeliveryActorRole.class));
        service = new ModelReleaseCandidateApplicationService(repository, mock(ModelReleaseCandidateService.class),
            mock(ModelMaterializationStartService.class), plans, reads, duties, mock(CandidatePublicationAdmissionService.class),
            mock(CandidatePublicationCoordinator.class), mock(CandidateRollbackCommitService.class),
            mock(ReleaseCandidateWorkbenchEvidencePort.class), mock(ModelMaterializationPlanService.class),
            mock(ModelReleaseCandidatePreflightService.class), mock(CandidateGovernanceQualityEvidenceService.class));
        var access = mock(ModelSpecAccessService.class);
        when(access.capabilities(eq("t"), anyCollection())).thenReturn(Map.of(model, new ModelSpecAccessService.Capabilities("alice", "Alice", true, true, "dept")));
        ReflectionTestUtils.setField(service, "modelAccess", access);
        ReflectionTestUtils.setField(service, "importBatchScope", new ModelImportBatchPublicationScope(jdbc, new ObjectMapper(),
            mock(ModelSpecRepository.class), mock(ModelSpecSnapshotCodec.class)));
    }
    private CandidateView candidate(DeliveryStatus status, boolean approved) {
        Instant now = Instant.now();
        var entry = new EntryView(UUID.randomUUID(), "t", id, plan, model, 1, "b".repeat(64), null, ImplementationMode.DBT_MANAGED, status, 0, "root");
        var audit = new DeliveryAuditView("alice", now, approved ? "alice" : null, approved ? now : null,
            approved ? "bob" : null, approved ? now : null, null, null);
        var candidate = new CandidateView(id, "t", plan, "dev", status, 1, "key", "a".repeat(64), audit, "alice", now, List.of(entry));
        when(repository.find("t", id)).thenReturn(Optional.of(candidate));
        return candidate;
    }
    @Test void aPublisherCanStillSubmitAnImportBatchForIndependentReview() {
        candidate(DeliveryStatus.QUALITY_PASSED, false);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("t"), eq(id))).thenReturn(true);
        assertThat(service.allowedActionsForRead("t", "alice", plan, id)).contains(DeliveryAction.SUBMIT_REVIEW).doesNotContain(DeliveryAction.PUBLISH);
    }
    @Test void approvedImportBatchesExposePublication() {
        candidate(DeliveryStatus.APPROVED, true);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("t"), eq(id))).thenReturn(true);
        assertThat(service.allowedActionsForRead("t", "charlie", plan, id)).contains(DeliveryAction.PUBLISH);
    }
    @Test void aReleaseRoleWithoutPlanMaintenanceCannotPublish() {
        candidate(DeliveryStatus.APPROVED, true);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("t"), eq(id))).thenReturn(true);
        assertThat(service.allowedActionsForRead("t", "outside", plan, id)).isEmpty();
    }
    @Test void ordinaryCandidatesKeepTheirExistingPublicationPreference() {
        candidate(DeliveryStatus.QUALITY_PASSED, false);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("t"), eq(id))).thenReturn(false);
        assertThat(service.allowedActionsForRead("t", "alice", plan, id)).contains(DeliveryAction.PUBLISH).doesNotContain(DeliveryAction.SUBMIT_REVIEW);
    }
}
