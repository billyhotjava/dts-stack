package com.yuzhi.dts.platform.service.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.domain.catalog.CatalogDatasetAccessRequest;
import com.yuzhi.dts.platform.domain.catalog.CatalogDatasetGrant;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetAccessRequestRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetAccessTaskRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetGrantRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTransport;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.WorkflowStepDto;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient.WorkflowTemplateDto;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.web.server.ResponseStatusException;

class AutomaticAccessApprovalTest {
    private final AccessChecker access = mock(AccessChecker.class);
    private final CatalogDatasetGrantRepository grants = mock(CatalogDatasetGrantRepository.class);
    private final CatalogDatasetAccessRequestRepository requests = mock(CatalogDatasetAccessRequestRepository.class);
    private final CatalogDatasetAccessTaskRepository tasks = mock(CatalogDatasetAccessTaskRepository.class);
    private final AdminGatewayTransport transport = mock(AdminGatewayTransport.class);
    private final AdminWorkflowConfigClient workflows = new AdminWorkflowConfigClient(transport, new PlatformOutboundAdminProperties());
    private final DatasetDataAccessApprovalService service = new DatasetDataAccessApprovalService(
        access, mock(OrganizationVisibilityService.class), mock(CatalogDatasetRepository.class), grants, requests, tasks, workflows
    );
    private final CatalogDataset dataset = new CatalogDataset();

    @BeforeEach
    void setUp() {
        List<GrantedAuthority> roles = List.of(new SimpleGrantedAuthority(AuthoritiesConstants.DEPT_DATA_OWNER));
        var principal = new DefaultOAuth2AuthenticatedPrincipal("alice", Map.of(
            "sub", "alice-id", "preferred_username", "alice", "dept_code", "D01"
        ), roles);
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, "", roles));
        dataset.setId(UUID.randomUUID());
        dataset.setOwnerDept("D01");
        dataset.setEnabled(true);
        dataset.setLifecycleStatus("ACTIVE");
        dataset.setClassification("INTERNAL");
        when(access.canRead(dataset)).thenReturn(true);
        when(access.departmentAllowed(dataset, "D01")).thenReturn(true);
        when(requests.save(any())).thenAnswer(call -> {
            CatalogDatasetAccessRequest request = call.getArgument(0);
            if (request.getId() == null) request.setId(UUID.randomUUID());
            return request;
        });
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADS", "ODS", "DWD", "DWS"})
    void noTemplateApprovesTheActualUsersRequestAndWritesOnlyRequestedRights(String layer) {
        dataset.setWarehouseLayer(layer);
        respond(List.of());
        assertThat(service.previewWorkflow(dataset).source()).isEqualTo("AUTO");
        var request = submit();
        assertThat(request.getStatus()).isEqualTo("APPROVED");
        assertThat(request.getDecidedBy()).isEqualTo("system");
        var grant = ArgumentCaptor.forClass(CatalogDatasetGrant.class);
        verify(grants).save(grant.capture());
        assertThat(grant.getValue().getSourceRequestId()).isEqualTo(request.getId());
        assertThat(grant.getValue().getGranteeId()).isEqualTo("alice-id");
        assertThat(grant.getValue().getCanPreview()).isTrue();
        assertThat(grant.getValue().getCanQuery()).isFalse();
        verifyNoInteractions(tasks);
    }

    @Test
    void highestPriorityEmptyTemplateOverridesLowerPriorityReviewer() {
        respond(List.of(template(9, List.of()), template(1, List.of(new WorkflowStepDto(1, "ROLE_DEPT_LEADER", true)))));
        assertThat(submit().getStatus()).isEqualTo("APPROVED");
        verifyNoInteractions(tasks);
    }

    @Test
    void configuredNodeRemainsPendingUntilDecision() {
        respond(List.of(template(1, List.of(new WorkflowStepDto(1, "ROLE_DEPT_LEADER", true)))));
        assertThat(service.previewWorkflow(dataset).steps()).singleElement().satisfies(step -> assertThat(step.deptCode()).isEqualTo("D01"));
        assertThat(submit().getStatus()).isEqualTo("PENDING");
        verify(tasks).saveAll(anyList());
        verifyNoInteractions(grants);
    }

    @Test
    void singleReviewUsesHighestPriorityRoleAndOnlyExplicitEmptyStepsAllowAutomaticApproval() {
        var type = AdminWorkflowConfigClient.Workflow.DATA_FILLING;
        var automatic = new WorkflowTemplateDto(UUID.randomUUID(), type.name(), "auto", true, 1, "ANY", null, null, List.of());
        var manual = new WorkflowTemplateDto(UUID.randomUUID(), type.name(), "manual", true, 2, "ANY", null, null,
            List.of(new WorkflowStepDto(1, "ROLE_INST_LEADER", false)));
        respond(List.of(automatic));
        assertThat(workflows.automatic(type)).isTrue();
        respond(List.of(manual, automatic));
        assertThat(workflows.automatic(type)).isFalse();
        assertThatThrownBy(() -> workflows.requireReviewer(type)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void gatewayFailureAndIncompleteResponsesNeverGrantAccess() {
        doThrow(new AdminGatewayException("unavailable")).doReturn(null).doReturn(List.of(template(1, null)))
            .when(transport).exchangeEnvelopeData(any(), any(), any(), isNull(), any(), any());
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(this::submit).isInstanceOf(ResponseStatusException.class).hasMessageContaining("503");
        }
        verifyNoInteractions(grants, tasks);
    }

    @Test
    void accessDenialIsCheckedBeforeWorkflowSelection() {
        when(access.canRead(dataset)).thenReturn(false);
        assertThatThrownBy(this::submit).hasMessageContaining("无权限");
        verifyNoInteractions(transport, grants, tasks, requests);
    }

    private CatalogDatasetAccessRequest submit() {
        return service.createRequest(dataset, false, true, Instant.now(), Instant.now().plusSeconds(3600),
            "preview", "other-id", "alice", "Alice", "D02", "D01");
    }

    private void respond(List<WorkflowTemplateDto> templates) {
        doReturn(templates).when(transport).exchangeEnvelopeData(any(), any(), any(), isNull(), any(), any());
    }

    private WorkflowTemplateDto template(int priority, List<WorkflowStepDto> steps) {
        return new WorkflowTemplateDto(UUID.randomUUID(), "DATASET_DATA_ACCESS", "access", true, priority, "ANY", null, null, steps);
    }
}
