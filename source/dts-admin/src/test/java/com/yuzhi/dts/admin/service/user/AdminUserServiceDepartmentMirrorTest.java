package com.yuzhi.dts.admin.service.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminApprovalRequest;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.ChangeRequest;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminApprovalRequestRepository;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.AdminRoleAssignmentRepository;
import com.yuzhi.dts.admin.repository.AdminRoleMemberRepository;
import com.yuzhi.dts.admin.repository.ChangeRequestRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.repository.PersonProfileRepository;
import com.yuzhi.dts.admin.service.ChangeRequestService;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.audit.ChangeSnapshotFormatter;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakGroupDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import com.yuzhi.dts.common.security.SecurityLevelCatalog;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 在 DTS 中新建/编辑用户后同步快照时，部门列要跟着 Keycloak 的 dept_code 走，
 * 否则列表会一直显示 MDM 写入的旧部门。
 */
@ExtendWith(MockitoExtension.class)
class AdminUserServiceDepartmentMirrorTest {

    @Mock
    private AdminKeycloakUserRepository userRepository;

    @Mock
    private AdminApprovalRequestRepository approvalRepository;

    @Mock
    private ChangeRequestService changeRequestService;

    @Mock
    private OrganizationRepository organizationRepository;

    @Mock
    private KeycloakAdminClient keycloakAdminClient;

    private AdminUserService service;

    @BeforeEach
    void setUp() {
        service = new AdminUserService(
            userRepository,
            approvalRepository,
            keycloakAdminClient,
            org.mockito.Mockito.mock(AuditV2Service.class),
            changeRequestService,
            org.mockito.Mockito.mock(ChangeRequestRepository.class),
            org.mockito.Mockito.mock(AdminRoleAssignmentRepository.class),
            org.mockito.Mockito.mock(AdminRoleMemberRepository.class),
            organizationRepository,
            org.mockito.Mockito.mock(PersonProfileRepository.class),
            org.mockito.Mockito.mock(ChangeSnapshotFormatter.class),
            new ObjectMapper(),
            org.mockito.Mockito.mock(KeycloakAuthService.class),
            "",
            "",
            "dts-system",
            false
        );
        lenient().when(userRepository.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void createApprovalRecordsDepartmentCodeFromOrganizationPath() throws Exception {
        stubApprovalPersistence();
        OrganizationNode department = org(42L, " D002 ", "新部门");
        when(organizationRepository.findFirstByNameAndParentIsNull("新部门")).thenReturn(Optional.of(department));
        UserOperationRequest request = operationRequest();
        request.setGroupPaths(List.of("/新部门"));
        request.setAttributes(Map.of("dept_code", List.of("CLIENT-CODE"), "phone", List.of("01012345678")));

        var approval = service.submitCreate(request, "operator", "127.0.0.1");
        JsonNode payload = new ObjectMapper().readTree(approval.items.getFirst().payload);

        assertThat(payload.path("requestedDeptCode").asText()).isEqualTo("D002");
        assertThat(payload.path("attributes").has("dept_code")).isFalse();
        assertThat(payload.path("attributes").path("phone").get(0).asText()).isEqualTo("01012345678");
        verify(changeRequestService).draft(eq("USER"), eq("CREATE"), eq("alice"), argThat(after ->
            after instanceof Map<?, ?> map && "D002".equals(map.get("requestedDeptCode"))), any(), any());
        var formatted = new ChangeSnapshotFormatter(new ObjectMapper())
            .format(Map.of(), Map.of("requestedDeptCode", payload.path("requestedDeptCode").asText()), "USER");
        assertThat(formatted).singleElement().satisfies(change ->
            assertThat(change).containsEntry("label", "申请部门编码").containsEntry("after", "D002"));
    }

    @Test
    void updateApprovalRecordsNodeIdWhenDepartmentCodeIsMissing() throws Exception {
        stubApprovalPersistence();
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(snapshot("D001", "旧部门")));
        OrganizationNode department = org(42L, null, "新部门");
        when(organizationRepository.findFirstByNameAndParentIsNull("专项组")).thenReturn(Optional.empty());
        when(organizationRepository.findFirstByNameAndParentIsNull("新部门")).thenReturn(Optional.of(department));
        UserOperationRequest request = operationRequest();
        request.setGroupPaths(List.of("/专项组", "/新部门"));

        var approval = service.submitUpdate("alice", request, "operator", "127.0.0.1");
        JsonNode payload = new ObjectMapper().readTree(approval.items.getFirst().payload);

        assertThat(payload.path("requestedDeptCode").asText()).isEqualTo("42");
        assertThat(payload.path("groupPaths").get(0).asText()).isEqualTo("/专项组");
        verify(changeRequestService).draft(eq("USER"), eq("UPDATE"), eq("alice"), argThat(after ->
            after instanceof Map<?, ?> map && "42".equals(map.get("requestedDeptCode"))), any(), any());
    }

    @Test
    void profileOnlyApprovalOmitsDepartmentChangeFields() throws Exception {
        stubApprovalPersistence();
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(snapshot("D001", "旧部门")));
        UserOperationRequest request = operationRequest();
        request.setPhone("01012345678");

        var approval = service.submitUpdate("alice", request, "operator", "127.0.0.1");
        JsonNode payload = new ObjectMapper().readTree(approval.items.getFirst().payload);

        assertThat(payload.has("requestedDeptCode")).isFalse();
        assertThat(payload.has("groupPaths")).isFalse();
        assertThat(payload.path("phone").asText()).isEqualTo("01012345678");
    }

    @Test
    void inactiveDepartmentIsRejectedBeforeApprovalIsCreated() {
        OrganizationNode department = org(42L, "D002", "停用部门");
        department.setStatus("0");
        when(organizationRepository.findFirstByNameAndParentIsNull("停用部门")).thenReturn(Optional.of(department));
        UserOperationRequest request = operationRequest();
        request.setGroupPaths(List.of("/停用部门"));

        assertThatThrownBy(() -> service.submitCreate(request, "operator", "127.0.0.1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("组织机构不可分配: /停用部门");
        verify(approvalRepository, never()).save(any());
    }

    private UserOperationRequest operationRequest() {
        UserOperationRequest request = new UserOperationRequest();
        request.setUsername("alice");
        request.setFullName("Alice");
        request.setPersonSecurityLevel(SecurityLevelCatalog.DEFAULT_PERSONNEL_SECURITY_LEVEL.code());
        return request;
    }

    private void stubApprovalPersistence() {
        when(changeRequestService.draft(any(), any(), any(), any(), any(), any())).thenReturn(new ChangeRequest());
        when(approvalRepository.save(any())).thenAnswer(call -> {
            AdminApprovalRequest approval = call.getArgument(0);
            approval.setId(1L);
            return approval;
        });
    }

    @Test
    @DisplayName("手工维护写入的节点 ID 被规整为组织编码与名称")
    void nodeIdAttributeIsNormalizedToDeptCode() {
        AdminKeycloakUser existing = snapshot("D001", "旧部门");
        when(userRepository.findByKeycloakId("kc-1")).thenReturn(Optional.of(existing));
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("42")).thenReturn(Optional.empty());
        when(organizationRepository.findById(42L)).thenReturn(Optional.of(org(42L, "D002", "新部门")));

        AdminKeycloakUser saved = service.syncSnapshot(user(Map.of("dept_code", List.of("42"))));

        assertThat(saved.getDeptCode()).isEqualTo("D002");
        assertThat(saved.getDeptName()).isEqualTo("新部门");
    }

    @Test
    @DisplayName("组织没有编码时保留节点 ID，名称取组织名")
    void nodeWithoutDeptCodeKeepsNodeId() {
        when(userRepository.findByKeycloakId("kc-1")).thenReturn(Optional.empty());
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("7")).thenReturn(Optional.empty());
        when(organizationRepository.findById(7L)).thenReturn(Optional.of(org(7L, null, "手工部门")));

        AdminKeycloakUser saved = service.syncSnapshot(user(Map.of("dept_code", List.of("7"))));

        assertThat(saved.getDeptCode()).isEqualTo("7");
        assertThat(saved.getDeptName()).isEqualTo("手工部门");
    }

    @Test
    @DisplayName("Keycloak 没有 dept_code 属性时不清空已有部门")
    void missingAttributeKeepsExistingDepartment() {
        AdminKeycloakUser existing = snapshot("D001", "旧部门");
        when(userRepository.findByKeycloakId("kc-1")).thenReturn(Optional.of(existing));

        AdminKeycloakUser saved = service.syncSnapshot(user(Map.of()));

        assertThat(saved.getDeptCode()).isEqualTo("D001");
        assertThat(saved.getDeptName()).isEqualTo("旧部门");
    }

    @Test
    void approvingDepartmentChangePersistsCanonicalCodeAndMovesOnlyDepartmentMembership() {
        AdminKeycloakUser existing = snapshot("D001", "旧部门");
        OrganizationNode oldDepartment = org(11L, "D001", "旧部门");
        OrganizationNode newDepartment = org(42L, "D002", "新部门");
        newDepartment.setKeycloakGroupId("new-group");
        when(userRepository.findByKeycloakId("kc-1")).thenReturn(Optional.of(existing));
        when(organizationRepository.findFirstByNameAndParentIsNull("新部门")).thenReturn(Optional.of(newDepartment));
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("D002")).thenReturn(Optional.of(newDepartment));
        when(organizationRepository.findByKeycloakGroupId("old-group")).thenReturn(Optional.of(oldDepartment));
        KeycloakGroupDTO projectGroup = group("project-group", "/专项组");
        when(keycloakAdminClient.listUserGroupsStrict("kc-1", "token"))
            .thenReturn(List.of(group("old-group", "/旧部门"), projectGroup));
        when(keycloakAdminClient.findByUsername("alice", "token"))
            .thenReturn(Optional.of(user(Map.of("dept_code", List.of("D001")))));
        when(keycloakAdminClient.updateUser(eq("kc-1"), any(), eq("token"))).thenAnswer(call -> call.getArgument(1));

        ReflectionTestUtils.invokeMethod(service, "applyUpdate", updatePayload(List.of("/新部门")), "token", "operator");

        var order = inOrder(keycloakAdminClient);
        order.verify(keycloakAdminClient).removeUserFromGroup("kc-1", "old-group", "token");
        order.verify(keycloakAdminClient).addUserToGroup("kc-1", "new-group", "token");
        order.verify(keycloakAdminClient).updateUser(eq("kc-1"), argThat(dto ->
            List.of("D002").equals(dto.getAttributes().get("dept_code"))), eq("token"));
        verify(keycloakAdminClient, never()).removeUserFromGroup("kc-1", "project-group", "token");
        assertThat(existing.getGroupPaths()).containsExactly("/新部门", "/专项组");
        assertThat(existing.getDeptCode()).isEqualTo("D002");
        assertThat(existing.getDeptName()).isEqualTo("新部门");
    }

    @Test
    void groupFailureDoesNotPublishNewDepartmentInUserSnapshot() {
        OrganizationNode oldDepartment = org(11L, "D001", "旧部门");
        OrganizationNode newDepartment = org(42L, "D002", "新部门");
        newDepartment.setKeycloakGroupId("new-group");
        when(organizationRepository.findFirstByNameAndParentIsNull("新部门")).thenReturn(Optional.of(newDepartment));
        when(organizationRepository.findByKeycloakGroupId("old-group")).thenReturn(Optional.of(oldDepartment));
        when(keycloakAdminClient.listUserGroupsStrict("kc-1", "token")).thenReturn(List.of(group("old-group", "/旧部门")));
        when(keycloakAdminClient.findByUsername("alice", "token"))
            .thenReturn(Optional.of(user(Map.of("dept_code", List.of("D001")))));
        doThrow(new IllegalStateException("组成员写入失败")).when(keycloakAdminClient).addUserToGroup("kc-1", "new-group", "token");

        assertThatThrownBy(() ->
            ReflectionTestUtils.invokeMethod(service, "applyUpdate", updatePayload(List.of("/新部门")), "token", "operator")
        ).isInstanceOf(IllegalStateException.class).hasMessage("组成员写入失败");

        verify(userRepository, never()).save(any());
        verify(keycloakAdminClient, never()).updateUser(any(), any(), any());
        var order = inOrder(keycloakAdminClient);
        order.verify(keycloakAdminClient).removeUserFromGroup("kc-1", "old-group", "token");
        order.verify(keycloakAdminClient).addUserToGroup("kc-1", "new-group", "token");
        order.verify(keycloakAdminClient).removeUserFromGroup("kc-1", "new-group", "token");
        order.verify(keycloakAdminClient).addUserToGroup("kc-1", "old-group", "token");
    }

    @Test
    void profileUpdateKeepsTheApprovedDepartmentEvenWhenKeycloakStillReturnsTheOldGroup() {
        AdminKeycloakUser existing = snapshot("D002", "新部门");
        existing.setGroupPaths(List.of("/新部门"));
        KeycloakUserDTO keycloakUser = user(Map.of("dept_code", List.of("11")));
        keycloakUser.setGroups(List.of("/旧部门"));
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(existing));
        when(userRepository.findByKeycloakId("kc-1")).thenReturn(Optional.of(existing));
        when(keycloakAdminClient.findByUsername("alice", "token")).thenReturn(Optional.of(keycloakUser));
        when(keycloakAdminClient.updateUser(eq("kc-1"), any(), eq("token"))).thenAnswer(call -> call.getArgument(1));

        ReflectionTestUtils.invokeMethod(service, "applyUpdate", updatePayload(List.of()), "token", "operator");

        verify(keycloakAdminClient).updateUser(eq("kc-1"), argThat(dto ->
            List.of("D002").equals(dto.getAttributes().get("dept_code"))), eq("token"));
        verify(keycloakAdminClient, never()).listUserGroupsStrict(any(), any());
        assertThat(existing.getDeptCode()).isEqualTo("D002");
        assertThat(existing.getGroupPaths()).containsExactly("/新部门");
    }

    @Test
    void savesTheDepartmentWithoutAKeycloakGroupWhenGroupProvisioningIsDisabled() {
        AdminKeycloakUser existing = snapshot("D001", "旧部门");
        OrganizationNode newDepartment = org(42L, "D002", "新部门");
        when(userRepository.findByKeycloakId("kc-1")).thenReturn(Optional.of(existing));
        when(organizationRepository.findFirstByNameAndParentIsNull("新部门")).thenReturn(Optional.of(newDepartment));
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("D002")).thenReturn(Optional.of(newDepartment));
        when(keycloakAdminClient.findByUsername("alice", "token"))
            .thenReturn(Optional.of(user(Map.of("dept_code", List.of("D001")))));
        when(keycloakAdminClient.updateUser(eq("kc-1"), any(), eq("token"))).thenAnswer(call -> call.getArgument(1));

        ReflectionTestUtils.invokeMethod(service, "applyUpdate", updatePayload(List.of("/新部门")), "token", "operator");

        verify(keycloakAdminClient, never()).listUserGroupsStrict(any(), any());
        assertThat(service.expectsDepartmentGroup("D002")).isFalse();
        assertThat(existing.getDeptCode()).isEqualTo("D002");
        assertThat(existing.getGroupPaths()).containsExactly("/新部门");
    }

    @Test
    void profileUpdateWithoutEmailKeepsTheAccountEmail() {
        AdminKeycloakUser existing = snapshot("D002", "新部门");
        KeycloakUserDTO keycloakUser = user(Map.of("dept_code", List.of("D002")));
        keycloakUser.setEmail("alice@example.test");
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(existing));
        when(userRepository.findByKeycloakId("kc-1")).thenReturn(Optional.of(existing));
        when(keycloakAdminClient.findByUsername("alice", "token")).thenReturn(Optional.of(keycloakUser));
        when(keycloakAdminClient.updateUser(eq("kc-1"), any(), eq("token"))).thenAnswer(call -> call.getArgument(1));

        ReflectionTestUtils.invokeMethod(service, "applyUpdate", updatePayload(List.of()), "token", "operator");

        verify(keycloakAdminClient).updateUser(eq("kc-1"), argThat(dto -> "alice@example.test".equals(dto.getEmail())), eq("token"));
    }

    @Test
    void profileUpdateClearsTheEmailOnlyWhenAsked() {
        AdminKeycloakUser existing = snapshot("D002", "新部门");
        KeycloakUserDTO keycloakUser = user(Map.of("dept_code", List.of("D002")));
        keycloakUser.setEmail("alice@example.test");
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.of(existing));
        when(userRepository.findByKeycloakId("kc-1")).thenReturn(Optional.of(existing));
        when(keycloakAdminClient.findByUsername("alice", "token")).thenReturn(Optional.of(keycloakUser));
        when(keycloakAdminClient.updateUser(eq("kc-1"), any(), eq("token"))).thenAnswer(call -> call.getArgument(1));
        Map<String, Object> payload = new java.util.HashMap<>(updatePayload(List.of()));
        payload.put("clearEmail", true);

        ReflectionTestUtils.invokeMethod(service, "applyUpdate", payload, "token", "operator");

        verify(keycloakAdminClient).updateUser(eq("kc-1"), argThat(dto -> "".equals(dto.getEmail())), eq("token"));
    }

    private static Map<String, Object> updatePayload(List<String> groups) {
        return Map.of(
            "username", "alice",
            "fullName", "Alice",
            "enabled", true,
            "groupPaths", groups,
            "personSecurityLevel", SecurityLevelCatalog.DEFAULT_PERSONNEL_SECURITY_LEVEL.code()
        );
    }

    private static KeycloakGroupDTO group(String id, String path) {
        KeycloakGroupDTO group = new KeycloakGroupDTO();
        group.setId(id);
        group.setPath(path);
        return group;
    }

    private KeycloakUserDTO user(Map<String, List<String>> deptAttrs) {
        Map<String, List<String>> attrs = new HashMap<>(deptAttrs);
        attrs.put("person_security_level", List.of(SecurityLevelCatalog.DEFAULT_PERSONNEL_SECURITY_LEVEL.code()));
        KeycloakUserDTO dto = new KeycloakUserDTO();
        dto.setId("kc-1");
        dto.setUsername("alice");
        dto.setEnabled(true);
        dto.setAttributes(attrs);
        return dto;
    }

    private AdminKeycloakUser snapshot(String deptCode, String deptName) {
        AdminKeycloakUser user = new AdminKeycloakUser();
        user.setKeycloakId("kc-1");
        user.setUsername("alice");
        user.setDeptCode(deptCode);
        user.setDeptName(deptName);
        return user;
    }

    private OrganizationNode org(Long id, String deptCode, String name) {
        OrganizationNode node = new OrganizationNode();
        node.setId(id);
        node.setDeptCode(deptCode);
        node.setName(name);
        return node;
    }
}
