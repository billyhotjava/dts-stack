package com.yuzhi.dts.admin.web.rest.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.admin.repository.AdminCustomRoleRepository;
import com.yuzhi.dts.admin.repository.AdminRoleAssignmentRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.service.dept.DepartmentAuthorityResolver;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import com.yuzhi.dts.admin.service.inmemory.InMemoryStores;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService.TokenResponse;
import com.yuzhi.dts.admin.service.user.AdminUserService;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class PlatformDirectoryResourceTest {

    @Mock
    private KeycloakAuthService keycloakAuthService;

    @Mock
    private KeycloakAdminClient keycloakAdminClient;

    @Mock
    private InMemoryStores stores;

    @Mock
    private AdminUserService adminUserService;

    @Mock
    private AdminCustomRoleRepository customRoleRepository;

    @Mock
    private AdminRoleAssignmentRepository roleAssignmentRepository;

    @Mock
    private OrganizationRepository organizationRepository;

    private PlatformDirectoryResource resource;

    @BeforeEach
    void setUp() {
        resource = new PlatformDirectoryResource(
            keycloakAuthService,
            keycloakAdminClient,
            stores,
            adminUserService,
            customRoleRepository,
            roleAssignmentRepository,
            organizationRepository
        );
        ReflectionTestUtils.setField(resource, "managementClientId", "admin-cli");
        ReflectionTestUtils.setField(resource, "managementClientSecret", "secret");
    }

    @Test
    void resolveUserByKeycloakIdAppliesTheAuthoritativeAdminDepartmentOverride() {
        KeycloakUserDTO raw = new KeycloakUserDTO();
        raw.setId("kc-100");
        raw.setUsername("alice");
        raw.setFullName("Raw Alice");
        raw.setAttributes(Map.of("dept_code", List.of("raw-dept")));
        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        when(keycloakAdminClient.findById("kc-100", "token")).thenReturn(Optional.of(raw));
        when(adminUserService.resolveDisplayNames(List.of("alice"))).thenReturn(Map.of("alice", "Alice"));
        when(adminUserService.resolveDepartments(List.of("alice")))
            .thenReturn(Map.of("alice", new AdminUserService.DepartmentInfo("authoritative-dept", "权威部门")));

        ResponseEntity<ApiResponse<PlatformDirectoryResource.UserSummary>> response = resource.resolveUser("kc-100");

        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getData())
            .isEqualTo(new PlatformDirectoryResource.UserSummary("kc-100", "alice", "Alice", "authoritative-dept", "权威部门"));
        verify(keycloakAdminClient).findById("kc-100", "token");
    }

    @Test
    void availablePersonnelCandidatesUseMdmStatusIndependentlyOfLoginEnabled() throws Exception {
        KeycloakUserDTO usable = new KeycloakUserDTO();
        usable.setId("u1"); usable.setUsername("usable"); usable.setEnabled(false);
        KeycloakUserDTO unavailable = new KeycloakUserDTO();
        unavailable.setId("u2"); unavailable.setUsername("unavailable"); unavailable.setEnabled(true);
        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        when(keycloakAdminClient.listUsers(0, 200, "token")).thenReturn(List.of(usable, unavailable));
        org.mockito.Mockito.lenient().when(adminUserService.resolveMdmEnabled(List.of("usable", "unavailable")))
            .thenReturn(Map.of("usable", 1, "unavailable", 0));

        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(resource).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/platform/directory/users").param("availableOnly", "true"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.length()").value(1))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].username").value("usable"));
    }

    @Test
    void completePersonnelDirectoryStillIncludesUnavailableRecords() throws Exception {
        KeycloakUserDTO user = new KeycloakUserDTO();
        user.setId("u1"); user.setUsername("former");
        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        when(keycloakAdminClient.listUsers(0, 200, "token")).thenReturn(List.of(user));

        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(resource).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/platform/directory/users"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].username").value("former"));
        org.mockito.Mockito.verify(adminUserService, org.mockito.Mockito.never()).resolveMdmEnabled(org.mockito.ArgumentMatchers.anyCollection());
    }

    @Test
    void unavailableSnapshotDoesNotBecomeAnAvailableCandidateOrTriggerAnotherStoreFallback() throws Exception {
        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        when(keycloakAdminClient.listUsers(0, 200, "token")).thenReturn(List.of());
        var former = new com.yuzhi.dts.admin.domain.AdminKeycloakUser();
        former.setUsername("former"); former.setMdmEnabled(0);
        when(adminUserService.listSnapshots(0, 200, "", null))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(former)));
        org.mockito.Mockito.lenient().when(adminUserService.resolveMdmEnabled(List.of("former"))).thenReturn(Map.of("former", 0));

        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(resource).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/platform/directory/users").param("availableOnly", "true"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data").isEmpty());
        org.mockito.Mockito.verifyNoInteractions(stores);
    }

    @Test
    void keywordSearchMergesFullNameMatchesFromSnapshots() throws Exception {
        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        when(keycloakAdminClient.searchUsers("财务部员工1", "token")).thenReturn(List.of());
        when(keycloakAdminClient.findByUsername("财务部员工1", "token")).thenReturn(Optional.empty());
        var test1 = new com.yuzhi.dts.admin.domain.AdminKeycloakUser();
        test1.setKeycloakId("kc-test1");
        test1.setUsername("test1");
        test1.setFullName("财务部员工1");
        test1.setDeptName("财务部");
        test1.setMdmEnabled(1);
        when(adminUserService.listSnapshots(0, 200, "财务部员工1", null))
            .thenReturn(org.springframework.data.domain.Page.empty());
        when(adminUserService.listSnapshots(0, 200, null, null, null, "财务部员工1", null, null, null))
            .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(test1)));
        when(adminUserService.resolveDisplayNames(List.of("test1"))).thenReturn(Map.of("test1", "财务部员工1"));
        when(adminUserService.resolveDepartments(List.of("test1")))
            .thenReturn(Map.of("test1", new AdminUserService.DepartmentInfo("D_FIN", "财务部")));

        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(resource).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/platform/directory/users").param("keyword", "财务部员工1"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.length()").value(1))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].username").value("test1"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].displayName").value("财务部员工1"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].deptName").value("财务部"));
    }

    @Test
    void unificationModeEndpointReturnsCompatOrCompleteBasedOnResolverState() throws Exception {
        DepartmentAuthorityResolver resolver = org.mockito.Mockito.mock(DepartmentAuthorityResolver.class);
        PlatformDirectoryResource dirWithResolver = new PlatformDirectoryResource(
            keycloakAuthService,
            keycloakAdminClient,
            stores,
            adminUserService,
            customRoleRepository,
            roleAssignmentRepository,
            organizationRepository,
            resolver
        );

        when(resolver.isStrictCompleteMode()).thenReturn(false);
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(dirWithResolver).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/platform/directory/unification-mode"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.mode").value("COMPAT"));

        when(resolver.isStrictCompleteMode()).thenReturn(true);
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(dirWithResolver).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/platform/directory/unification-mode"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.mode").value("COMPLETE"));
    }
}
