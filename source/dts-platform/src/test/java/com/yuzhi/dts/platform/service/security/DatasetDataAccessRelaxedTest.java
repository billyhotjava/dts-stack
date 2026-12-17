package com.yuzhi.dts.platform.service.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.config.GovernanceProperties;
import com.yuzhi.dts.platform.domain.catalog.CatalogDataset;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetAccessRequestRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetAccessTaskRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetGrantRepository;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.policy.PolicyErrorCodes;
import com.yuzhi.dts.platform.service.catalog.CatalogLifecycleUsageRecorder;
import com.yuzhi.dts.platform.service.security.DatasetDataAccessApprovalService.DataAction;
import com.yuzhi.dts.platform.service.workflow.AdminWorkflowConfigClient;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;

@ExtendWith(MockitoExtension.class)
class DatasetDataAccessRelaxedTest {
    @Mock private AccessChecker accessChecker;
    @Mock private OrganizationVisibilityService organizationVisibilityService;
    @Mock private CatalogDatasetRepository datasetRepository;
    @Mock private CatalogDatasetGrantRepository grantRepository;
    @Mock private CatalogDatasetAccessRequestRepository requestRepository;
    @Mock private CatalogDatasetAccessTaskRepository taskRepository;
    @Mock private AdminWorkflowConfigClient adminWorkflowConfigClient;
    @Mock private CatalogLifecycleUsageRecorder lifecycleUsageRecorder;
    @Spy private GovernanceProperties properties = new GovernanceProperties();
    @InjectMocks private DatasetDataAccessApprovalService service;
    private CatalogDataset dataset;

    @BeforeEach
    void setup() {
        properties.setRelaxed(true);
        dataset = new CatalogDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setName("Orders");
        dataset.setOwnerDept("dept-a");
        dataset.setClassification("DATA_INTERNAL");
        dataset.setWarehouseLayer("ADS");
        dataset.setEnabled(true);
        dataset.setLifecycleStatus("ACTIVE");
        lenient().when(accessChecker.canRead(dataset)).thenReturn(true);
        authenticate(AuthoritiesConstants.EMPLOYEE, "dept-a");
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @EnumSource(DataAction.class)
    void sameDepartmentReadsNeedNoIndividualPermit(DataAction action) {
        assertThat(service.checkDataAccess(dataset, action, "dept-a").allowed()).isTrue();
        verifyNoInteractions(grantRepository);
    }

    @Test
    void trustedSameDepartmentEmployeeNeedsNoOldShareGrantEither() {
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isTrue();
        verifyNoInteractions(grantRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = { AuthoritiesConstants.EMPLOYEE, AuthoritiesConstants.DEPT_DATA_OWNER })
    void oldSharesAndSpoofedContextCannotOpenCrossDepartmentReads(String role) {
        authenticate(role, "dept-b");
        lenient().when(accessChecker.departmentAllowed(dataset, "dept-a")).thenReturn(true);
        lenient().when(grantRepository.existsActiveQueryGrantForUser(any(), any(), any(), any())).thenReturn(true);
        var decision = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.message()).contains("跨部门");
        verifyNoInteractions(grantRepository);
    }

    @Test
    void missingOwnerOrTrustedDepartmentCannotBeTreatedAsSameDepartment() {
        authenticate(AuthoritiesConstants.EMPLOYEE, null);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isFalse();
        authenticate(AuthoritiesConstants.EMPLOYEE, "dept-a");
        dataset.setOwnerDept(null);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isFalse();
        verifyNoInteractions(grantRepository);
    }

    @Test
    void textualSuffixIsNotTheSameDepartment() {
        dataset.setOwnerDept("dept-ba");
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-ba").allowed()).isFalse();
        verifyNoInteractions(grantRepository);
    }

    @Test
    void existingClassificationLayerAndLifecycleGatesRemainRequired() {
        when(accessChecker.canRead(dataset)).thenReturn(false);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isFalse();
        when(accessChecker.canRead(dataset)).thenReturn(true);
        dataset.setWarehouseLayer("ODS");
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isFalse();
        dataset.setWarehouseLayer("ADS");
        dataset.setLifecycleStatus("ARCHIVED");
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isFalse();
        dataset.setLifecycleStatus("ACTIVE");
        dataset.setEnabled(false);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isFalse();
        dataset.setEnabled(true);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isTrue();
        verifyNoInteractions(grantRepository);
    }

    @Test
    void instituteResponsibilityKeepsItsExistingScopeButCannotBypassTheExistingChecks() {
        authenticate(AuthoritiesConstants.INST_DATA_OWNER, "dept-b");
        when(accessChecker.departmentAllowed(dataset, "dept-b")).thenReturn(true);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-b").allowed()).isTrue();
        when(accessChecker.canRead(dataset)).thenReturn(false);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-b").allowed()).isFalse();
        when(accessChecker.canRead(dataset)).thenReturn(true);
        when(accessChecker.departmentAllowed(dataset, "dept-b")).thenReturn(false);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-b").allowed()).isFalse();
        verifyNoInteractions(grantRepository);
    }

    @Test
    void strictModeKeepsTheOriginalIndividualPermitRequirement() {
        properties.setRelaxed(false);
        properties.setQueryApprovalRequired(true);
        when(accessChecker.departmentAllowed(dataset, "dept-a")).thenReturn(true);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").code())
            .isEqualTo(PolicyErrorCodes.TEMP_PERMIT_REQUIRED);
        when(grantRepository.existsActiveQueryGrantForUser(any(), any(), any(), any())).thenReturn(true);
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isTrue();
    }

    @Test
    void relaxedModeCannotCreateNewApprovalRequestsOrIssueGrantsFromOldDecisions() {
        assertThatThrownBy(() -> service.createRequest(dataset, true, true, Instant.now(),
            Instant.now().plusSeconds(3600), "reason", "target-id", "target", "Target", "dept-a", "dept-a"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("暂未开放");
        assertThatThrownBy(() -> service.decideTask(UUID.randomUUID(), true, "approved", "dept-a"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("暂未开放");
        verifyNoInteractions(requestRepository, taskRepository, grantRepository);
    }

    private static void authenticate(String role, String dept) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", "actor-id");
        claims.put("preferred_username", "actor");
        if (dept != null) claims.put("dept_code", dept);
        List<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(role));
        var principal = new DefaultOAuth2AuthenticatedPrincipal("actor", claims, authorities);
        SecurityContextHolder.getContext().setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(principal, "n/a", authorities));
    }
}
