package com.yuzhi.dts.platform.service.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;

@ExtendWith(MockitoExtension.class)
class DatasetDataAccessStrictMaintainerGateTest {

    @Mock
    private AccessChecker accessChecker;

    @Mock
    private OrganizationVisibilityService organizationVisibilityService;

    @Mock
    private CatalogDatasetRepository datasetRepository;

    @Mock
    private CatalogDatasetGrantRepository grantRepository;

    @Mock
    private CatalogDatasetAccessRequestRepository requestRepository;

    @Mock
    private CatalogDatasetAccessTaskRepository taskRepository;

    @Mock
    private AdminWorkflowConfigClient adminWorkflowConfigClient;

    @Mock
    private CatalogLifecycleUsageRecorder lifecycleUsageRecorder;

    private GovernanceProperties properties;
    private DatasetDataAccessApprovalService service;
    private CatalogDataset dataset;

    @BeforeEach
    void setUp() {
        properties = new GovernanceProperties();
        properties.setRelaxed(false);
        service = new DatasetDataAccessApprovalService(
            accessChecker,
            organizationVisibilityService,
            datasetRepository,
            grantRepository,
            requestRepository,
            taskRepository,
            adminWorkflowConfigClient,
            lifecycleUsageRecorder,
            properties
        );
        dataset = new CatalogDataset();
        dataset.setId(UUID.randomUUID());
        dataset.setName("strict_orders");
        dataset.setOwnerDept("dept-a");
        dataset.setClassification("INTERNAL");
        dataset.setWarehouseLayer("ADS");
        dataset.setEnabled(true);
        dataset.setLifecycleStatus("ACTIVE");
        lenient().when(accessChecker.canRead(dataset)).thenReturn(true);
        lenient().when(accessChecker.departmentAllowed(dataset, "dept-a")).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            AuthoritiesConstants.INST_DATA_OWNER,
            AuthoritiesConstants.DEPT_DATA_OWNER,
            AuthoritiesConstants.INST_LEADER,
            AuthoritiesConstants.DEPT_LEADER,
        }
    )
    void nonSuperAdminMaintainersRequireActiveGrantInStrictMode(String role) {
        properties.setQueryApprovalRequired(true);
        authenticate(role, "dept-a");
        when(grantRepository.existsActiveQueryGrantForUser(eq(dataset.getId()), eq("actor-id"), eq("actor"), any()))
            .thenReturn(false);

        var denied = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.code()).isEqualTo(PolicyErrorCodes.TEMP_PERMIT_REQUIRED);
        verify(lifecycleUsageRecorder, never()).record(any(), any(), any());

        when(grantRepository.existsActiveQueryGrantForUser(eq(dataset.getId()), eq("actor-id"), eq("actor"), any()))
            .thenReturn(true);
        var allowed = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(allowed.allowed()).isTrue();
        verify(lifecycleUsageRecorder).record(dataset, "DATA_QUERIED", "actor");
    }

    @ParameterizedTest
    @ValueSource(strings = { "SECRET", "CONFIDENTIAL", "TOP_SECRET" })
    void superAdminStillRequiresActiveGrantOnHighSensitivityDatasetsInStrictMode(String classification) {
        dataset.setClassification(classification);
        authenticate(AuthoritiesConstants.ADMIN, "dept-a");
        var query = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(query.allowed()).isFalse();
        assertThat(query.code()).isEqualTo(PolicyErrorCodes.TEMP_PERMIT_REQUIRED);

        when(grantRepository.existsActivePreviewGrantForUser(eq(dataset.getId()), eq("actor-id"), eq("actor"), any()))
            .thenReturn(false);

        var denied = service.checkDataAccess(dataset, DataAction.PREVIEW, "dept-a");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.code()).isEqualTo(PolicyErrorCodes.TEMP_PERMIT_REQUIRED);

        when(grantRepository.existsActivePreviewGrantForUser(eq(dataset.getId()), eq("actor-id"), eq("actor"), any()))
            .thenReturn(true);
        var allowed = service.checkDataAccess(dataset, DataAction.PREVIEW, "dept-a");
        assertThat(allowed.allowed()).isTrue();
        verify(lifecycleUsageRecorder).record(dataset, "DATA_PREVIEWED", "actor");
    }

    @ParameterizedTest
    @ValueSource(strings = { AuthoritiesConstants.ADMIN, AuthoritiesConstants.OP_ADMIN })
    void superAdminMayReadPublicAndInternalDatasetsInStrictModeWithoutPerUserGrant(String role) {
        properties.setQueryApprovalRequired(true);
        authenticate(role, "dept-a");

        dataset.setClassification("PUBLIC");
        var publicDecision = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(publicDecision.allowed()).isTrue();

        dataset.setClassification("INTERNAL");
        var internalDecision = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(internalDecision.allowed()).isTrue();

        verifyNoInteractions(grantRepository);
        verify(lifecycleUsageRecorder, org.mockito.Mockito.times(2)).record(dataset, "DATA_QUERIED", "actor");
    }

    @ParameterizedTest
    @ValueSource(
        strings = {
            AuthoritiesConstants.INST_DATA_OWNER,
            AuthoritiesConstants.DEPT_DATA_OWNER,
            AuthoritiesConstants.INST_LEADER,
            AuthoritiesConstants.DEPT_LEADER,
        }
    )
    void nonSuperAdminMaintainersRequireActiveGrantEvenOnPublicDatasetsInStrictMode(String role) {
        properties.setQueryApprovalRequired(true);
        dataset.setClassification("PUBLIC");
        authenticate(role, "dept-a");
        when(grantRepository.existsActiveQueryGrantForUser(eq(dataset.getId()), eq("actor-id"), eq("actor"), any()))
            .thenReturn(false);

        var denied = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.code()).isEqualTo(PolicyErrorCodes.TEMP_PERMIT_REQUIRED);
    }

    @ParameterizedTest
    @ValueSource(strings = { "PUBLIC", "INTERNAL" })
    void authorizedQueriesNeedNoApprovalByDefault(String classification) {
        dataset.setClassification(classification);
        authenticate(AuthoritiesConstants.INST_DATA_OWNER, "dept-a");

        var query = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(query.allowed()).isTrue();
        verifyNoInteractions(grantRepository);
        verify(lifecycleUsageRecorder).record(dataset, "DATA_QUERIED", "actor");

        var preview = service.checkDataAccess(dataset, DataAction.PREVIEW, "dept-a");
        assertThat(preview.allowed()).isFalse();
        assertThat(preview.code()).isEqualTo(PolicyErrorCodes.TEMP_PERMIT_REQUIRED);
    }

    @Test
    void defaultQueryStillRequiresAssetAndDepartmentAccess() {
        authenticate(AuthoritiesConstants.INST_DATA_OWNER, "dept-a");
        when(accessChecker.canRead(dataset)).thenReturn(false, true);

        var inaccessible = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(inaccessible.allowed()).isFalse();
        assertThat(inaccessible.code()).isEqualTo(PolicyErrorCodes.RBAC_DENY);

        var wrongDepartment = service.checkDataAccess(dataset, DataAction.QUERY, "dept-b");
        assertThat(wrongDepartment.allowed()).isFalse();
        assertThat(wrongDepartment.code()).isEqualTo(PolicyErrorCodes.INVALID_CONTEXT);
        verifyNoInteractions(grantRepository, lifecycleUsageRecorder);
    }

    @Test
    void superAdminRequiresActiveGrantWhenDatasetClassificationIsMissingOrUnrecognizedInStrictMode() {
        authenticate(AuthoritiesConstants.ADMIN, "dept-a");
        when(grantRepository.existsActiveQueryGrantForUser(eq(dataset.getId()), eq("actor-id"), eq("actor"), any()))
            .thenReturn(false);

        dataset.setClassification(null);
        var missingDecision = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(missingDecision.allowed()).isFalse();
        assertThat(missingDecision.code()).isEqualTo(PolicyErrorCodes.TEMP_PERMIT_REQUIRED);

        dataset.setClassification("UNKNOWN_LEVEL");
        var unknownDecision = service.checkDataAccess(dataset, DataAction.QUERY, "dept-a");
        assertThat(unknownDecision.allowed()).isFalse();
        assertThat(unknownDecision.code()).isEqualTo(PolicyErrorCodes.TEMP_PERMIT_REQUIRED);
    }

    @Test
    void pendingApprovalAndArchivedDatasetsBlockAccessEvenForSuperAdmin() {
        authenticate(AuthoritiesConstants.ADMIN, "dept-a");
        dataset.setLifecycleStatus("PENDING_APPROVAL");
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isFalse();

        dataset.setLifecycleStatus("ARCHIVED");
        assertThat(service.checkDataAccess(dataset, DataAction.QUERY, "dept-a").allowed()).isFalse();
        verifyNoInteractions(grantRepository);
    }

    private static void authenticate(String role, String dept) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", "actor-id");
        claims.put("preferred_username", "actor");
        if (dept != null) {
            claims.put("dept_code", dept);
        }
        List<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(role));
        var principal = new DefaultOAuth2AuthenticatedPrincipal("actor", claims, authorities);
        SecurityContextHolder.getContext().setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(principal, "n/a", authorities)
        );
    }
}
