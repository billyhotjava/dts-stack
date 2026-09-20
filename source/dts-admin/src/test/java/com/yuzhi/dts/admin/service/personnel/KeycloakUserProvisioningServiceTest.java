package com.yuzhi.dts.admin.service.personnel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.admin.config.MdmGatewayProperties;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakGroupDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import com.yuzhi.dts.admin.service.dto.personnel.PersonnelPayload;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService.TokenResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KeycloakUserProvisioningServiceTest {

    @Test
    void provisionShouldNotCreateUserWhenStrictUsernameLookupFails() {
        KeycloakAdminClient keycloakAdminClient = org.mockito.Mockito.mock(KeycloakAdminClient.class);
        KeycloakAuthService keycloakAuthService = org.mockito.Mockito.mock(KeycloakAuthService.class);
        OrganizationRepository organizationRepository = org.mockito.Mockito.mock(OrganizationRepository.class);
        KeycloakUserProvisioningService service = new KeycloakUserProvisioningService(
            keycloakAdminClient,
            keycloakAuthService,
            organizationRepository,
            new MdmGatewayProperties(),
            "admin-cli",
            "secret"
        );
        PersonnelPayload payload = payload("alice");
        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        when(keycloakAdminClient.findByUsernameStrict("alice", "token")).thenThrow(new IllegalStateException("Keycloak 查询失败"));

        assertThatThrownBy(() -> service.provision(payload, "alice")).isInstanceOf(IllegalStateException.class).hasMessageContaining("Keycloak 查询失败");

        verify(keycloakAdminClient, never()).createUser(any(KeycloakUserDTO.class), eq("token"));
    }


    @Test
    void provisionShouldRemoveStaleDeptGroupWhenDeptCodeChanges() {
        KeycloakAdminClient keycloakAdminClient = org.mockito.Mockito.mock(KeycloakAdminClient.class);
        KeycloakAuthService keycloakAuthService = org.mockito.Mockito.mock(KeycloakAuthService.class);
        OrganizationRepository organizationRepository = org.mockito.Mockito.mock(OrganizationRepository.class);
        KeycloakUserProvisioningService service = new KeycloakUserProvisioningService(
            keycloakAdminClient,
            keycloakAuthService,
            organizationRepository,
            new MdmGatewayProperties(),
            "admin-cli",
            "secret"
        );

        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        KeycloakUserDTO existing = new KeycloakUserDTO();
        existing.setId("kc-1");
        existing.setUsername("alice");
        existing.setFullName("Alice");
        when(keycloakAdminClient.findByUsernameStrict("alice", "token")).thenReturn(java.util.Optional.of(existing));

        OrganizationNode newDept = new OrganizationNode();
        newDept.setDeptCode("D002");
        newDept.setName("新部门");
        newDept.setKeycloakGroupId("grp-new");
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("D002")).thenReturn(java.util.Optional.of(newDept));

        KeycloakGroupDTO staleGroup = new KeycloakGroupDTO();
        staleGroup.setId("grp-old");
        staleGroup.setPath("/旧部门");
        when(keycloakAdminClient.listUserGroups("kc-1", "token")).thenReturn(java.util.List.of(staleGroup));

        OrganizationNode oldDept = new OrganizationNode();
        oldDept.setDeptCode("D001");
        oldDept.setName("旧部门");
        oldDept.setKeycloakGroupId("grp-old");
        when(organizationRepository.findByKeycloakGroupId("grp-old")).thenReturn(java.util.Optional.of(oldDept));

        String userId = service.provision(payloadWithDept("alice", "D002"), "alice").keycloakUserId();

        assertThat(userId).isEqualTo("kc-1");
        verify(keycloakAdminClient).removeUserFromGroup("kc-1", "grp-old", "token");
        verify(keycloakAdminClient).addUserToGroup("kc-1", "grp-new", "token");
    }

    @Test
    void provisionShouldKeepNonDepartmentGroupsUntouched() {
        KeycloakAdminClient keycloakAdminClient = org.mockito.Mockito.mock(KeycloakAdminClient.class);
        KeycloakAuthService keycloakAuthService = org.mockito.Mockito.mock(KeycloakAuthService.class);
        OrganizationRepository organizationRepository = org.mockito.Mockito.mock(OrganizationRepository.class);
        KeycloakUserProvisioningService service = new KeycloakUserProvisioningService(
            keycloakAdminClient,
            keycloakAuthService,
            organizationRepository,
            new MdmGatewayProperties(),
            "admin-cli",
            "secret"
        );

        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        KeycloakUserDTO existing = new KeycloakUserDTO();
        existing.setId("kc-1");
        existing.setUsername("alice");
        existing.setFullName("Alice");
        when(keycloakAdminClient.findByUsernameStrict("alice", "token")).thenReturn(java.util.Optional.of(existing));

        OrganizationNode newDept = new OrganizationNode();
        newDept.setDeptCode("D002");
        newDept.setName("新部门");
        newDept.setKeycloakGroupId("grp-new");
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("D002")).thenReturn(java.util.Optional.of(newDept));

        KeycloakGroupDTO adhocGroup = new KeycloakGroupDTO();
        adhocGroup.setId("grp-adhoc");
        adhocGroup.setPath("/专项组");
        when(keycloakAdminClient.listUserGroups("kc-1", "token")).thenReturn(java.util.List.of(adhocGroup));
        when(organizationRepository.findByKeycloakGroupId("grp-adhoc")).thenReturn(java.util.Optional.empty());

        service.provision(payloadWithDept("alice", "D002"), "alice");

        verify(keycloakAdminClient, never()).removeUserFromGroup(eq("kc-1"), eq("grp-adhoc"), eq("token"));
        verify(keycloakAdminClient).addUserToGroup("kc-1", "grp-new", "token");
    }


    /**
     * 对应 06patch 联调样例 {@code same-file-user-conflict.json}：同一个文件里同一账号出现两次，
     * 部门从甲变成乙。两条 payload 按文件顺序依次 provision，结果必须只留最后那个部门组。
     */
    @Test
    void provisionTwiceInOneFileShouldLeaveOnlyLastDeptGroup() {
        KeycloakAdminClient keycloakAdminClient = org.mockito.Mockito.mock(KeycloakAdminClient.class);
        KeycloakAuthService keycloakAuthService = org.mockito.Mockito.mock(KeycloakAuthService.class);
        OrganizationRepository organizationRepository = org.mockito.Mockito.mock(OrganizationRepository.class);
        KeycloakUserProvisioningService service = new KeycloakUserProvisioningService(
            keycloakAdminClient,
            keycloakAuthService,
            organizationRepository,
            new MdmGatewayProperties(),
            "admin-cli",
            "secret"
        );

        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        KeycloakUserDTO existing = new KeycloakUserDTO();
        existing.setId("kc-1");
        existing.setUsername("alice");
        existing.setFullName("Alice");
        when(keycloakAdminClient.findByUsernameStrict("alice", "token")).thenReturn(java.util.Optional.of(existing));

        OrganizationNode deptA = deptNode("PATCH06_SAME_A", "部门甲", "grp-a");
        OrganizationNode deptB = deptNode("PATCH06_SAME_B", "部门乙", "grp-b");
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("PATCH06_SAME_A")).thenReturn(java.util.Optional.of(deptA));
        when(organizationRepository.findFirstByDeptCodeIgnoreCase("PATCH06_SAME_B")).thenReturn(java.util.Optional.of(deptB));
        when(organizationRepository.findByKeycloakGroupId("grp-a")).thenReturn(java.util.Optional.of(deptA));
        when(organizationRepository.findByKeycloakGroupId("grp-b")).thenReturn(java.util.Optional.of(deptB));

        // 用可变列表模拟 Keycloak 侧的组成员状态随调用推进。
        java.util.List<KeycloakGroupDTO> current = new java.util.ArrayList<>();
        when(keycloakAdminClient.listUserGroups("kc-1", "token")).thenAnswer(call -> java.util.List.copyOf(current));
        org.mockito.Mockito.doAnswer(call -> {
            current.add(group(call.getArgument(1)));
            return null;
        }).when(keycloakAdminClient).addUserToGroup(eq("kc-1"), any(), eq("token"));
        org.mockito.Mockito.doAnswer(call -> {
            String removed = call.getArgument(1);
            current.removeIf(g -> removed.equals(g.getId()));
            return null;
        }).when(keycloakAdminClient).removeUserFromGroup(eq("kc-1"), any(), eq("token"));

        service.provision(payloadWithDept("alice", "PATCH06_SAME_A"), "alice");
        service.provision(payloadWithDept("alice", "PATCH06_SAME_B"), "alice");

        assertThat(current).extracting(KeycloakGroupDTO::getId).containsExactly("grp-b");
        verify(keycloakAdminClient).removeUserFromGroup("kc-1", "grp-a", "token");
    }

    private OrganizationNode deptNode(String deptCode, String name, String groupId) {
        OrganizationNode node = new OrganizationNode();
        node.setDeptCode(deptCode);
        node.setName(name);
        node.setKeycloakGroupId(groupId);
        return node;
    }

    private KeycloakGroupDTO group(String id) {
        KeycloakGroupDTO dto = new KeycloakGroupDTO();
        dto.setId(id);
        dto.setPath("/" + id);
        return dto;
    }

    private PersonnelPayload payloadWithDept(String account, String deptCode) {
        return new PersonnelPayload(
            "P001",
            "EXT001",
            account,
            "Alice",
            null,
            deptCode,
            null,
            null,
            null,
            null,
            null,
            null,
            "ACTIVE",
            null,
            null,
            Map.of("person_security_level", "3")
        );
    }

    @Test
    void provisionShouldCreateNewUserDisabledEvenWhenMdmStatusIsActive() {
        KeycloakAdminClient keycloakAdminClient = org.mockito.Mockito.mock(KeycloakAdminClient.class);
        KeycloakAuthService keycloakAuthService = org.mockito.Mockito.mock(KeycloakAuthService.class);
        KeycloakUserProvisioningService service = new KeycloakUserProvisioningService(
            keycloakAdminClient,
            keycloakAuthService,
            org.mockito.Mockito.mock(OrganizationRepository.class),
            new MdmGatewayProperties(),
            "admin-cli",
            "secret"
        );
        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        when(keycloakAdminClient.findByUsernameStrict("newbie", "token")).thenReturn(java.util.Optional.empty());
        KeycloakUserDTO created = new KeycloakUserDTO();
        created.setId("kc-new");
        when(keycloakAdminClient.createUser(any(KeycloakUserDTO.class), eq("token"))).thenReturn(created);
        // 院级状态为 1（可用），新建账号仍须禁用
        PersonnelPayload payload = new PersonnelPayload(
            "newbie", null, "newbie", "新人", null, null, null, null, null, null, null, null, "ACTIVE", null, null,
            Map.of("status", "1", "person_security_level", "3")
        );

        KeycloakUserProvisioningService.ProvisionResult result = service.provision(payload, "newbie");

        org.mockito.ArgumentCaptor<KeycloakUserDTO> sent = org.mockito.ArgumentCaptor.forClass(KeycloakUserDTO.class);
        verify(keycloakAdminClient).createUser(sent.capture(), eq("token"));
        assertThat(sent.getValue().getEnabled()).isFalse();
        assertThat(result.created()).isTrue();
        assertThat(result.enabled()).isFalse();
        assertThat(result.keycloakUserId()).isEqualTo("kc-new");
    }

    @Test
    void provisionShouldKeepEnabledStateOfExistingUser() {
        KeycloakAdminClient keycloakAdminClient = org.mockito.Mockito.mock(KeycloakAdminClient.class);
        KeycloakAuthService keycloakAuthService = org.mockito.Mockito.mock(KeycloakAuthService.class);
        KeycloakUserProvisioningService service = new KeycloakUserProvisioningService(
            keycloakAdminClient,
            keycloakAuthService,
            org.mockito.Mockito.mock(OrganizationRepository.class),
            new MdmGatewayProperties(),
            "admin-cli",
            "secret"
        );
        when(keycloakAuthService.obtainClientCredentialsToken("admin-cli", "secret"))
            .thenReturn(new TokenResponse("token", null, null, null, null, null, null, null));
        KeycloakUserDTO existing = new KeycloakUserDTO();
        existing.setId("kc-1");
        existing.setUsername("alice");
        existing.setFullName("旧名字");
        existing.setEnabled(true);
        when(keycloakAdminClient.findByUsernameStrict("alice", "token")).thenReturn(java.util.Optional.of(existing));
        // 院级状态为 0（禁用），不应改动已有账号的启用状态
        PersonnelPayload payload = new PersonnelPayload(
            "alice", null, "alice", "Alice", null, null, null, null, null, null, null, null, "INACTIVE", null, null,
            Map.of("status", "0", "person_security_level", "3")
        );

        KeycloakUserProvisioningService.ProvisionResult result = service.provision(payload, "alice");

        org.mockito.ArgumentCaptor<KeycloakUserDTO> sent = org.mockito.ArgumentCaptor.forClass(KeycloakUserDTO.class);
        verify(keycloakAdminClient).updateUser(eq("kc-1"), sent.capture(), eq("token"));
        assertThat(sent.getValue().getEnabled()).isTrue();
        assertThat(result.created()).isFalse();
        assertThat(result.enabled()).isTrue();
        verify(keycloakAdminClient, never()).createUser(any(KeycloakUserDTO.class), eq("token"));
    }

    private PersonnelPayload payload(String account) {
        return new PersonnelPayload(
            "P001",
            "EXT001",
            account,
            "Alice",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            "ACTIVE",
            null,
            null,
            Map.of("person_security_level", "3")
        );
    }
}
