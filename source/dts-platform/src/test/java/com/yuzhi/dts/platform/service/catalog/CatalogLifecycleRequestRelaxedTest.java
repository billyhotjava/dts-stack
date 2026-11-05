package com.yuzhi.dts.platform.service.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogLifecycleRequest;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogLifecycleRequestRepository;
import com.yuzhi.dts.platform.security.policy.AssetAction;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.catalog.request.LifecycleRequestCreateRequest;
import com.yuzhi.dts.platform.service.catalog.request.LifecycleRequestDecisionRequest;
import com.yuzhi.dts.platform.service.security.AccessChecker;
import com.yuzhi.dts.platform.service.security.OrganizationVisibilityService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

class CatalogLifecycleRequestRelaxedTest {
    private final CatalogDatasetRepository datasets = mock(CatalogDatasetRepository.class);
    private final CatalogLifecycleRequestRepository requests = mock(CatalogLifecycleRequestRepository.class);
    private final AccessChecker access = mock(AccessChecker.class);
    private final CatalogLifecycleControlService controls = mock(CatalogLifecycleControlService.class);
    private final GovernanceProperties governance = new GovernanceProperties();
    private CatalogLifecycleRequestService service;
    private CatalogDataset dataset;

    @BeforeEach void setUp() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "alice", "unused", List.of(new SimpleGrantedAuthority("ROLE_GOV_ADMIN"))));
        dataset = new CatalogDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setName("catalog-test");
        dataset.setOwner("alice");
        dataset.setOwnerDept("D1");
        dataset.setEnabled(true);
        dataset.setLifecycleStatus("ACTIVE");
        when(datasets.findById(dataset.getId())).thenReturn(Optional.of(dataset));
        when(access.canRead(dataset)).thenReturn(true);
        when(access.departmentAllowed(dataset, "D1")).thenReturn(true);
        when(access.canPerform(eq(dataset), any())).thenReturn(true);
        var stored = new AtomicReference<CatalogLifecycleRequest>();
        when(requests.save(any())).thenAnswer(call -> {
            CatalogLifecycleRequest request = call.getArgument(0);
            if (request.getId() == null) request.setId(UUID.randomUUID());
            if (request.getCreatedBy() == null) request.setCreatedBy("alice");
            stored.set(request);
            return request;
        });
        when(requests.findById(any())).thenAnswer(call -> Optional.ofNullable(stored.get()));
        service = new CatalogLifecycleRequestService(datasets, requests, access,
            mock(OrganizationVisibilityService.class), mock(AuditService.class), controls);
        governance.setRelaxed(true);
        ReflectionTestUtils.setField(service, "governanceProperties", governance);
    }

    @AfterEach void clearIdentity() { SecurityContextHolder.clearContext(); }

    @Test void relaxedArchiveIsConfirmedAndExecutedByItsRequester() {
        var result = service.submit(command("ARCHIVE"), "alice", "D1");
        assertThat(result.getStatus()).isEqualTo("APPROVED");
        assertThat(result.getDecidedBy()).isEqualTo("alice");
        assertThat(result.getDecidedAt()).isNotNull();
        assertThat(dataset.getLifecycleStatus()).isEqualTo("ARCHIVED");
        verify(access, org.mockito.Mockito.atLeastOnce()).canPerform(dataset, AssetAction.ARCHIVE);
    }

    @Test void relaxedDisposalUsesTheSameActorThroughTheExistingTrashAdapter() {
        var result = service.submit(command("DISPOSE"), "alice", "D1");
        assertThat(result.getStatus()).isEqualTo("APPROVED");
        verify(controls).recordLegacyTrash(eq(dataset.getId()), eq(result.getId()), eq("alice"), eq("alice"), any());
    }

    @Test void strictModeRetainsPendingAndRejectsRequesterSelfApproval() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "alice", "unused", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        governance.setRelaxed(false);
        var requested = service.submit(command("ARCHIVE"), "alice", "D1");
        assertThat(requested.getStatus()).isEqualTo("PENDING");
        assertThatThrownBy(() -> service.decide(requested.getId(), approved(), "alice", "D1"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("申请人不能审批");
        assertThat(service.get(requested.getId(), "D1").getStatus()).isEqualTo("PENDING");
    }

    @Test void anOldPendingRequestCanBeConfirmedByTheSameAuthorizedRequester() {
        governance.setRelaxed(false);
        var requested = service.submit(command("EXTEND_RETENTION"), "alice", "D1");
        governance.setRelaxed(true);
        var result = service.decide(requested.getId(), approved(), "alice", "D1");
        assertThat(result.getStatus()).isEqualTo("APPROVED");
        assertThat(result.getCreatedBy()).isEqualTo("alice");
        assertThat(result.getDecidedBy()).isEqualTo("alice");
        assertThat(dataset.getRetentionDays()).isEqualTo(90);
    }

    @Test void relaxedModeDoesNotReplaceTheAssetActionOrDepartmentChecks() {
        when(access.canPerform(dataset, AssetAction.ARCHIVE)).thenReturn(false);
        assertThatThrownBy(() -> service.submit(command("ARCHIVE"), "alice", "D1")).isInstanceOf(AccessDeniedException.class);
        verify(requests, never()).save(any());
        when(access.departmentAllowed(dataset, "D1")).thenReturn(false);
        assertThatThrownBy(() -> service.submit(command("DISPOSE"), "alice", "D1")).isInstanceOf(AccessDeniedException.class);
        verify(controls, never()).recordLegacyTrash(any(), any(), any(), any(), any());
    }

    private LifecycleRequestCreateRequest command(String type) {
        var input = new LifecycleRequestCreateRequest();
        input.setDatasetId(dataset.getId());
        input.setRequestType(type);
        input.setRetentionDays(90);
        return input;
    }

    private LifecycleRequestDecisionRequest approved() {
        var decision = new LifecycleRequestDecisionRequest();
        decision.setApproved(true);
        return decision;
    }
}
