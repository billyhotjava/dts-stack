package com.yuzhi.dts.platform.web.rest.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.security.SessionDepartmentValidator;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.AssetWorkspace;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.LifecycleMetrics;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.PendingLifecycleRequestView;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;

class CatalogGovernanceWorkbenchResourceTest {

    private CatalogGovernanceWorkbenchService workbenchService;
    private SessionDepartmentValidator validator;
    private CurrentUserDeptResolver deptResolver;
    private CatalogGovernanceWorkbenchResource resource;

    @BeforeEach
    void setUp() {
        workbenchService = mock(CatalogGovernanceWorkbenchService.class);
        validator = mock(SessionDepartmentValidator.class);
        deptResolver = new CurrentUserDeptResolver(validator);
        resource = new CatalogGovernanceWorkbenchResource(workbenchService, deptResolver);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void nonInstituteRolesIgnoreSpoofedOwnerDeptAndBindToCallerDept() {
        authenticate("dept_owner", AuthoritiesConstants.DEPT_DATA_OWNER, "D01");
        when(validator.validateDepartmentCode("D01"))
            .thenReturn(new SessionDepartmentValidator.CodeResolution(
                SessionDepartmentValidator.CodeResolutionStatus.RESOLVED_BY_CODE,
                "D01",
                "研发一部",
                null,
                null
            ));
        PendingLifecycleRequestView d01Row = new PendingLifecycleRequestView(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "d01_dataset",
            "D01",
            "ARCHIVE",
            "PENDING",
            "IN_USE",
            "ARCHIVED",
            null,
            "alice",
            Instant.now(),
            "LEGACY_REQUEST",
            null,
            null,
            null
        );
        when(workbenchService.pendingLifecycleRequests("D01", 50)).thenReturn(List.of(d01Row));
        when(workbenchService.lifecycleMetrics("D01", "INTERNAL", 30))
            .thenReturn(new LifecycleMetrics(List.of(), List.of(), 30, "D01", "INTERNAL"));

        ApiResponse<List<PendingLifecycleRequestView>> pendingResp = resource.pendingLifecycleRequests("D02", 50);
        assertThat(pendingResp.getData()).containsExactly(d01Row);
        verify(workbenchService).pendingLifecycleRequests("D01", 50);
        verify(workbenchService, never()).pendingLifecycleRequests(eq("D02"), anyInt());
        verify(workbenchService, never()).pendingLifecycleRequests(isNull(), anyInt());

        ApiResponse<LifecycleMetrics> metricsResp = resource.lifecycleMetrics("D02", "INTERNAL", 30);
        assertThat(metricsResp.getData().ownerDept()).isEqualTo("D01");
        verify(workbenchService).lifecycleMetrics("D01", "INTERNAL", 30);
        verify(workbenchService, never()).lifecycleMetrics(eq("D02"), anyString(), anyInt());
        verify(workbenchService, never()).lifecycleMetrics(isNull(), anyString(), anyInt());
    }

    @Test
    void nonInstituteRoleWithoutResolvedDeptFailsClosed() {
        authenticate("gov_admin", "ROLE_GOV_ADMIN", null);

        ApiResponse<List<PendingLifecycleRequestView>> pendingResp = resource.pendingLifecycleRequests("D02", 50);
        assertThat(pendingResp.getData()).isEmpty();

        ApiResponse<LifecycleMetrics> metricsResp = resource.lifecycleMetrics("D02", "secret", 30);
        assertThat(metricsResp.getData().current()).isEmpty();
        assertThat(metricsResp.getData().trends()).isEmpty();
        assertThat(metricsResp.getData().ownerDept()).isNull();
        assertThat(metricsResp.getData().classification()).isEqualTo("SECRET");

        verify(workbenchService, never()).pendingLifecycleRequests(anyString(), anyInt());
        verify(workbenchService, never()).pendingLifecycleRequests(isNull(), anyInt());
        verify(workbenchService, never()).lifecycleMetrics(anyString(), anyString(), anyInt());
        verify(workbenchService, never()).lifecycleMetrics(isNull(), anyString(), anyInt());
    }

    @Test
    void institutePrivilegedRoleSupportsInstituteWideNullOrExplicitOwnerDeptFilter() {
        authenticate("inst_owner", AuthoritiesConstants.INST_DATA_OWNER, "D00");

        resource.pendingLifecycleRequests(null, 50);
        verify(workbenchService).pendingLifecycleRequests(null, 50);

        resource.pendingLifecycleRequests(" D02 ", 50);
        verify(workbenchService).pendingLifecycleRequests("D02", 50);

        resource.lifecycleMetrics(null, null, 30);
        verify(workbenchService).lifecycleMetrics(null, null, 30);

        resource.lifecycleMetrics("D02", "SECRET", 30);
        verify(workbenchService).lifecycleMetrics("D02", "SECRET", 30);
    }

    @Test
    void assetWorkspaceNormalizesActiveDeptThroughCurrentUserDeptResolver() {
        authenticate("dept_leader", AuthoritiesConstants.DEPT_LEADER, "D01");
        when(validator.validateDepartmentCode("D01"))
            .thenReturn(new SessionDepartmentValidator.CodeResolution(
                SessionDepartmentValidator.CodeResolutionStatus.RESOLVED_BY_CODE,
                "D01",
                "研发一部",
                null,
                null
            ));
        UUID datasetId = UUID.randomUUID();
        AssetWorkspace expected = mock(AssetWorkspace.class);
        when(workbenchService.workspace(datasetId, "ASSET:ds", "D01")).thenReturn(expected);

        ApiResponse<AssetWorkspace> resp = resource.assetWorkspace(datasetId, "ASSET:ds", "D02");

        assertThat(resp.getData()).isSameAs(expected);
        verify(workbenchService).workspace(datasetId, "ASSET:ds", "D01");
        verify(workbenchService, never()).workspace(datasetId, "ASSET:ds", "D02");
    }

    private static void authenticate(String login, String role, String deptCode) {
        Map<String, Object> claims = deptCode == null
            ? Map.of("preferred_username", login)
            : Map.of("preferred_username", login, "dept_code", deptCode);
        List<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority(role));
        var principal = new DefaultOAuth2AuthenticatedPrincipal(login, claims, authorities);
        SecurityContextHolder.getContext()
            .setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, "n/a", authorities));
    }
}
