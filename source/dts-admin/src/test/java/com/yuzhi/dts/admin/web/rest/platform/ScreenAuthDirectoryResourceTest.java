package com.yuzhi.dts.admin.web.rest.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.AdminRoleAssignment;
import com.yuzhi.dts.admin.domain.AdminRoleMember;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.domain.PersonProfile;
import com.yuzhi.dts.admin.domain.enumeration.PersonLifecycleStatus;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.AdminRoleAssignmentRepository;
import com.yuzhi.dts.admin.repository.AdminRoleMemberRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.repository.PersonProfileRepository;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

class ScreenAuthDirectoryResourceTest {

    private AdminInboundServiceAuthenticator authenticator;
    private AdminKeycloakUserRepository userRepository;
    private PersonProfileRepository profileRepository;
    private OrganizationRepository organizationRepository;
    private AdminRoleMemberRepository roleMemberRepository;
    private AdminRoleAssignmentRepository roleAssignmentRepository;
    private ScreenAuthDirectoryResource resource;

    @BeforeEach
    void setUp() {
        authenticator = mock(AdminInboundServiceAuthenticator.class);
        userRepository = mock(AdminKeycloakUserRepository.class);
        profileRepository = mock(PersonProfileRepository.class);
        organizationRepository = mock(OrganizationRepository.class);
        roleMemberRepository = mock(AdminRoleMemberRepository.class);
        roleAssignmentRepository = mock(AdminRoleAssignmentRepository.class);
        resource = new ScreenAuthDirectoryResource(
            authenticator,
            userRepository,
            profileRepository,
            organizationRepository,
            roleMemberRepository,
            roleAssignmentRepository
        );
    }

    @Test
    void mergesRealmRolesAndLocalRoleBindingsWithoutExternalCalls() {
        HttpServletRequest request = new MockHttpServletRequest();
        when(authenticator.authenticate(request, "dts-platform"))
            .thenReturn(new AdminInboundServiceAuthenticator.Decision(true, "dts-platform", "accepted"));

        AdminKeycloakUser snapshot = new AdminKeycloakUser();
        snapshot.setKeycloakId("kc-001");
        snapshot.setUsername("zhangsan");
        snapshot.setFullName("张三");
        snapshot.setDeptCode("D02");
        snapshot.setDeptName("财务部");
        snapshot.setRealmRoles(List.of("employee", "offline_access", "default-roles-dts"));
        snapshot.setEnabled(true);
        snapshot.setMdmEnabled(1);
        snapshot.setAccessState("ACTIVE");
        snapshot.setSyncState("SYNCED");
        snapshot.setPersonSecurityLevel("GENERAL");
        when(userRepository.findByUsernameIgnoreCase("zhangsan")).thenReturn(Optional.of(snapshot));
        when(profileRepository.findByAnyIdentifierLowerIn(Set.of("kc-001", "zhangsan"))).thenReturn(List.of());

        OrganizationNode org = new OrganizationNode();
        org.setId(20L);
        org.setDeptCode("D02");
        org.setName("财务部");
        org.setRoot(false);
        org.setStatus("ACTIVE");
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("D02")).thenReturn(Optional.of(org));

        AdminRoleMember customMember = new AdminRoleMember();
        customMember.setRole("planning-screen-reader");
        customMember.setUsername("zhangsan");
        when(roleMemberRepository.findByUsernameIgnoreCase("zhangsan")).thenReturn(List.of(customMember));
        when(roleMemberRepository.findByKeycloakId("kc-001")).thenReturn(List.of());

        AdminRoleAssignment dataOwner = new AdminRoleAssignment();
        dataOwner.setRole("ROLE_DEPT_LEADER");
        dataOwner.setUsername("zhangsan");
        when(roleAssignmentRepository.findByUsernameIgnoreCase("zhangsan")).thenReturn(List.of(dataOwner));
        when(roleAssignmentRepository.findByKeycloakId("kc-001")).thenReturn(List.of());

        var response = resource.authSnapshot("zhangsan", request);
        var data = response.getData();
        assertThat(data).isNotNull();
        assertThat(data.username()).isEqualTo("zhangsan");
        assertThat(data.deptCode()).isEqualTo("D02");
        assertThat(data.deptName()).isEqualTo("财务部");
        assertThat(data.active()).isTrue();
        assertThat(data.roles()).containsExactly("ROLE_EMPLOYEE", "ROLE_PLANNING_SCREEN_READER", "ROLE_DEPT_LEADER");
    }

    @Test
    void usesApprovedAccountDepartmentAfterTransferAndExcludesConflictingNumericAlias() {
        HttpServletRequest request = new MockHttpServletRequest();
        when(authenticator.authenticate(request, "dts-platform"))
            .thenReturn(new AdminInboundServiceAuthenticator.Decision(true, "dts-platform", "accepted"));

        AdminKeycloakUser snapshot = new AdminKeycloakUser();
        snapshot.setKeycloakId("kc-moved");
        snapshot.setUsername("moved");
        snapshot.setDeptCode("D02");
        snapshot.setEnabled(true);
        snapshot.setMdmEnabled(1);
        when(userRepository.findByUsernameIgnoreCase("moved")).thenReturn(Optional.of(snapshot));

        PersonProfile profile = new PersonProfile();
        profile.setId(1L);
        profile.setDeptCode("D01");
        profile.setLifecycleStatus(PersonLifecycleStatus.ACTIVE);
        when(profileRepository.findByAnyIdentifierLowerIn(Set.of("kc-moved", "moved"))).thenReturn(List.of(profile));

        OrganizationNode department = new OrganizationNode();
        department.setId(20L);
        department.setDeptCode("D02");
        department.setName("财务部");
        department.setStatus("ACTIVE");
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("D02")).thenReturn(Optional.of(department));

        var data = resource.authSnapshot("moved", request).getData();
        assertThat(data.active()).isTrue();
        assertThat(data.deptCode()).isEqualTo("D02");
        assertThat(data.deptName()).isEqualTo("财务部");
        assertThat(data.legacyDeptCode()).isEqualTo("20");

        OrganizationNode conflictingDepartment = new OrganizationNode();
        conflictingDepartment.setId(30L);
        conflictingDepartment.setDeptCode("20");
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("20")).thenReturn(Optional.of(conflictingDepartment));

        var conflictingData = resource.authSnapshot("moved", request).getData();
        assertThat(conflictingData.deptCode()).isEqualTo("D02");
        assertThat(conflictingData.legacyDeptCode()).isNull();
    }

    @Test
    void marksInactiveWhenProfileRetiredOrSuspended() {
        HttpServletRequest request = new MockHttpServletRequest();
        when(authenticator.authenticate(request, "dts-platform"))
            .thenReturn(new AdminInboundServiceAuthenticator.Decision(true, "dts-platform", "accepted"));

        AdminKeycloakUser snapshot = new AdminKeycloakUser();
        snapshot.setKeycloakId("kc-002");
        snapshot.setUsername("lisi");
        snapshot.setEnabled(true);
        snapshot.setMdmEnabled(1);
        snapshot.setAccessState("ACTIVE");
        snapshot.setPersonSecurityLevel("GENERAL");
        when(userRepository.findByUsernameIgnoreCase("lisi")).thenReturn(Optional.of(snapshot));

        PersonProfile retired = new PersonProfile();
        retired.setId(99L);
        retired.setAccount("lisi");
        retired.setDeptCode("D03");
        retired.setDeptName("研发一部");
        retired.setLifecycleStatus(PersonLifecycleStatus.LEFT);
        when(profileRepository.findByAnyIdentifierLowerIn(Set.of("kc-002", "lisi"))).thenReturn(List.of(retired));
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("D03")).thenReturn(Optional.empty());
        when(roleMemberRepository.findByUsernameIgnoreCase("lisi")).thenReturn(List.of());
        when(roleMemberRepository.findByKeycloakId("kc-002")).thenReturn(List.of());
        when(roleAssignmentRepository.findByUsernameIgnoreCase("lisi")).thenReturn(List.of());
        when(roleAssignmentRepository.findByKeycloakId("kc-002")).thenReturn(List.of());

        var data = resource.authSnapshot("lisi", request).getData();
        assertThat(data.active()).isFalse();
        assertThat(data.deptCode()).isEqualTo("D03");
    }

    @Test
    void rejectsNonPlatformCallerWithForbidden() {
        HttpServletRequest request = new MockHttpServletRequest();
        when(authenticator.authenticate(request, "dts-platform"))
            .thenReturn(new AdminInboundServiceAuthenticator.Decision(false, null, "service_unknown"));

        assertThatThrownBy(() -> resource.authSnapshot("zhangsan", request))
            .isInstanceOf(ResponseStatusException.class)
            .extracting(ex -> ((ResponseStatusException) ex).getStatusCode())
            .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void resolvesNumericIdFallbackForBlankDeptCodeAndClearsDisabledDepartment() {
        HttpServletRequest request = new MockHttpServletRequest();
        when(authenticator.authenticate(request, "dts-platform"))
            .thenReturn(new AdminInboundServiceAuthenticator.Decision(true, "dts-platform", "accepted"));

        AdminKeycloakUser xiezm = new AdminKeycloakUser();
        xiezm.setKeycloakId("kc-xiezm");
        xiezm.setUsername("xiezm");
        xiezm.setFullName("规划部员工1");
        xiezm.setDeptCode("1204");
        xiezm.setDeptName("规划部");
        xiezm.setEnabled(true);
        xiezm.setMdmEnabled(1);
        xiezm.setAccessState("ACTIVE");
        when(userRepository.findByUsernameIgnoreCase("xiezm")).thenReturn(Optional.of(xiezm));
        when(profileRepository.findByAnyIdentifierLowerIn(Set.of("kc-xiezm", "xiezm"))).thenReturn(List.of());
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("1204")).thenReturn(Optional.empty());

        OrganizationNode planningOrg = new OrganizationNode();
        planningOrg.setId(1204L);
        planningOrg.setDeptCode("");
        planningOrg.setName("规划部");
        planningOrg.setRoot(false);
        planningOrg.setStatus(null);
        when(organizationRepository.findById(1204L)).thenReturn(Optional.of(planningOrg));

        AdminRoleMember instOwner = new AdminRoleMember();
        instOwner.setRole("ROLE_INST_DATA_OWNER");
        instOwner.setUsername("xiezm");
        when(roleMemberRepository.findByUsernameIgnoreCase("xiezm")).thenReturn(List.of(instOwner));
        when(roleMemberRepository.findByKeycloakId("kc-xiezm")).thenReturn(List.of());
        when(roleAssignmentRepository.findByUsernameIgnoreCase("xiezm")).thenReturn(List.of());
        when(roleAssignmentRepository.findByKeycloakId("kc-xiezm")).thenReturn(List.of());

        var xiezmData = resource.authSnapshot("xiezm", request).getData();
        assertThat(xiezmData.active()).isTrue();
        assertThat(xiezmData.deptCode()).isEqualTo("1204");
        assertThat(xiezmData.deptName()).isEqualTo("规划部");
        assertThat(xiezmData.roles()).containsExactly("ROLE_INST_DATA_OWNER");

        AdminKeycloakUser disabledDeptUser = new AdminKeycloakUser();
        disabledDeptUser.setKeycloakId("kc-u03");
        disabledDeptUser.setUsername("it110u03");
        disabledDeptUser.setDeptCode("IT11002");
        disabledDeptUser.setDeptName("S110已停用部");
        disabledDeptUser.setEnabled(true);
        disabledDeptUser.setMdmEnabled(1);
        disabledDeptUser.setAccessState("ACTIVE");
        when(userRepository.findByUsernameIgnoreCase("it110u03")).thenReturn(Optional.of(disabledDeptUser));
        when(profileRepository.findByAnyIdentifierLowerIn(Set.of("kc-u03", "it110u03"))).thenReturn(List.of());

        OrganizationNode disabledOrg = new OrganizationNode();
        disabledOrg.setId(1653L);
        disabledOrg.setDeptCode("IT11002");
        disabledOrg.setName("S110已停用部");
        disabledOrg.setRoot(false);
        disabledOrg.setStatus("0");
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("IT11002")).thenReturn(Optional.of(disabledOrg));
        when(roleMemberRepository.findByUsernameIgnoreCase("it110u03")).thenReturn(List.of());
        when(roleMemberRepository.findByKeycloakId("kc-u03")).thenReturn(List.of());
        when(roleAssignmentRepository.findByUsernameIgnoreCase("it110u03")).thenReturn(List.of());
        when(roleAssignmentRepository.findByKeycloakId("kc-u03")).thenReturn(List.of());

        var disabledData = resource.authSnapshot("it110u03", request).getData();
        assertThat(disabledData.deptCode()).isNull();
        assertThat(disabledData.deptName()).isNull();
        assertThat(disabledData.legacyDeptCode()).isNull();
        // 停用部门不给数据范围，但带回账号部门，平台不会因此反复撤销会话。
        assertThat(disabledData.accountDeptCode()).isEqualTo("IT11002");
    }
}
