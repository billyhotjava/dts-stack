package com.yuzhi.dts.admin.service.dept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.admin.config.MdmGatewayProperties;
import com.yuzhi.dts.admin.domain.AdminDeptUnificationState;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminDeptUnificationStateRepository;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.service.OrganizationService;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakGroupDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import com.yuzhi.dts.admin.service.dto.personnel.PersonnelPayload;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import com.yuzhi.dts.admin.service.personnel.KeycloakUserProvisioningService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Unit tests for V225-F5 / F10 S1 ({@link DepartmentAuthorityResolver}, {@link DepartmentCodePolicy},
 * {@link OrganizationService}, {@link KeycloakUserProvisioningService}) covering F4-TC01~TC07, TC19~TC21.
 */
class DepartmentAuthorityResolverTest {

    @Test
    @DisplayName("F4-TC03: 全局部门编码大小写不敏感唯一（不按 orgCode/上级区分）")
    void enforcesGlobalCaseInsensitiveUniquenessRegardlessOfOrgCodeOrParent() {
        OrganizationRepository repo = mock(OrganizationRepository.class);
        OrganizationNode existing = org(10L, "DTS-FIN01", "财务一部", "ORG-A", "1");
        when(repo.findAllByDeptCodeIgnoreCase("dts-fin01")).thenReturn(List.of(existing));

        DepartmentAuthorityResolver resolver = new DepartmentAuthorityResolver(repo);

        assertThatThrownBy(() -> resolver.prepareLocalDeptCode("dts-fin01", null))
            .isInstanceOf(DepartmentCodeException.class)
            .satisfies(ex -> assertThat(((DepartmentCodeException) ex).getErrorCode()).isEqualTo(DepartmentCodePolicy.ERR_DEPT_CODE_DUPLICATE));
    }

    @Test
    @DisplayName("F4-TC03: 本地组织自动生成 DTS- 前缀编码并校验命名空间与合法格式")
    void validatesAndGeneratesLocalDtsPrefixedCode() {
        OrganizationRepository repo = mock(OrganizationRepository.class);
        when(repo.findAll()).thenReturn(List.of(org(1L, "D01", "院部", "ORG-1", "1")));
        when(repo.findAllByDeptCodeIgnoreCase(any())).thenReturn(List.of());
        when(repo.findFirstByDeptCodeIgnoreCase(any())).thenReturn(Optional.empty());

        DepartmentAuthorityResolver resolver = new DepartmentAuthorityResolver(repo);

        String generated = resolver.prepareLocalDeptCode(null, null);
        assertThat(generated).startsWith("DTS-").hasSizeLessThanOrEqualTo(64);
        assertThat(DepartmentCodePolicy.isValidFormat(generated)).isTrue();

        assertThatThrownBy(() -> resolver.prepareLocalDeptCode("LOCAL01", null))
            .isInstanceOf(DepartmentCodeException.class)
            .satisfies(ex -> assertThat(((DepartmentCodeException) ex).getErrorCode()).isEqualTo(DepartmentCodePolicy.ERR_DEPT_CODE_NAMESPACE));

        assertThatThrownBy(() -> resolver.prepareLocalDeptCode("DTS-非法 空格", null))
            .isInstanceOf(DepartmentCodeException.class)
            .satisfies(ex -> assertThat(((DepartmentCodeException) ex).getErrorCode()).isEqualTo(DepartmentCodePolicy.ERR_DEPT_CODE_INVALID));

        String validManual = resolver.prepareLocalDeptCode("DTS-TEAM01", null);
        assertThat(validManual).isEqualTo("DTS-TEAM01");
    }

    @Test
    @DisplayName("P1: 同一值既是某组织标准编码又是另一组织旧节点 ID 时显式拒绝（DEPT_CODE_AMBIGUOUS_COLLISION）")
    void rejectsAmbiguousCollisionBetweenCanonicalDeptCodeAndAnotherOrgNumericId() {
        OrganizationRepository repo = mock(OrganizationRepository.class);
        OrganizationNode orgByCode = org(30L, "20", "二十部", "ORG-1", "1");
        OrganizationNode orgById = org(20L, "D02", "财务部", "ORG-1", "1");
        when(repo.findAllByDeptCodeIgnoreCase("20")).thenReturn(List.of(orgByCode));
        when(repo.findById(20L)).thenReturn(Optional.of(orgById));

        DepartmentAuthorityResolver resolver = new DepartmentAuthorityResolver(repo);
        DepartmentAuthorityResolver.ResolutionResult res = resolver.resolve("20", true);

        assertThat(res.status()).isEqualTo(DepartmentAuthorityResolver.ResolutionStatus.AMBIGUOUS_COLLISION);
        assertThat(res.isConflict()).isTrue();
        assertThat(res.errorCode()).isEqualTo(DepartmentCodePolicy.ERR_DEPT_CODE_AMBIGUOUS_COLLISION);
        assertThat(res.canonicalCode()).isNull();
    }

    @Test
    @DisplayName("P1: 无重号旧数字 ID 在兼容期解析并规范化为标准编码；COMPLETE 模式下拒绝旧数字 ID")
    void resolvesUnambiguousLegacyIdInCompatModeAndRejectsInCompleteMode() {
        OrganizationRepository repo = mock(OrganizationRepository.class);
        AdminDeptUnificationStateRepository stateRepo = mock(AdminDeptUnificationStateRepository.class);
        OrganizationNode finance = org(20L, "D02", "财务部", "ORG-1", "1");
        when(repo.findAllByDeptCodeIgnoreCase("20")).thenReturn(List.of());
        when(repo.findFirstByDeptCodeIgnoreCase("20")).thenReturn(Optional.empty());
        when(repo.findById(20L)).thenReturn(Optional.of(finance));

        AdminDeptUnificationState compat = new AdminDeptUnificationState();
        compat.setUnificationMode(DepartmentCodePolicy.MODE_COMPAT);
        when(stateRepo.findById(AdminDeptUnificationState.SINGLETON_ID)).thenReturn(Optional.of(compat));

        DepartmentAuthorityResolver resolver = new DepartmentAuthorityResolver(repo, stateRepo);
        var compatRes = resolver.resolve("20", true);
        assertThat(compatRes.status()).isEqualTo(DepartmentAuthorityResolver.ResolutionStatus.RESOLVED_BY_LEGACY_ID);
        assertThat(compatRes.canonicalCode()).isEqualTo("D02");

        // Switch to COMPLETE: legacy numeric ID must be rejected
        AdminDeptUnificationState complete = new AdminDeptUnificationState();
        complete.setUnificationMode(DepartmentCodePolicy.MODE_COMPLETE);
        when(stateRepo.findById(AdminDeptUnificationState.SINGLETON_ID)).thenReturn(Optional.of(complete));

        var strictRes = resolver.resolve("20", true);
        assertThat(strictRes.status()).isEqualTo(DepartmentAuthorityResolver.ResolutionStatus.NOT_FOUND);
        assertThat(strictRes.errorCode()).isEqualTo(DepartmentCodePolicy.ERR_DEPT_CODE_UNKNOWN);
    }

    @Test
    @DisplayName("P2 + F4-TC21: MDM 状态缺失或未知时不得夺回部门维护权，保持现有维护方与 mdmEnabled")
    void unknownOrMissingMdmStatusNeverStealsDepartmentAuthority() {
        AdminKeycloakUser dtsMaintained = new AdminKeycloakUser();
        dtsMaintained.setUsername("retiree");
        dtsMaintained.setSourceSystem("MDM");
        dtsMaintained.setPersonCode("P100");
        dtsMaintained.setMdmEnabled(0);
        dtsMaintained.setDeptCode("DTS-LOCAL01");

        // Missing status
        var missingStatus = DepartmentCodePolicy.parseMdmStatus(null, null);
        assertThat(missingStatus).isEqualTo(DepartmentCodePolicy.MdmStatus.UNKNOWN);
        var decisionMissing = DepartmentCodePolicy.evaluateMdmDepartmentAuthority(dtsMaintained, missingStatus);
        assertThat(decisionMissing.allowMdmDepartmentWrite()).isFalse();
        assertThat(decisionMissing.effectiveOwner()).isEqualTo(DepartmentCodePolicy.DeptMaintenanceOwner.LOCAL);
        assertThat(decisionMissing.reclaimedByMdm()).isFalse();
        assertThat(decisionMissing.pendingVerification()).isTrue();
        assertThat(decisionMissing.nextMdmEnabled()).isEqualTo(0);

        // Unrecognized status value
        var unknownStatus = DepartmentCodePolicy.parseMdmStatus("9", "MYSTERY");
        assertThat(unknownStatus).isEqualTo(DepartmentCodePolicy.MdmStatus.UNKNOWN);
        var decisionUnknown = DepartmentCodePolicy.evaluateMdmDepartmentAuthority(dtsMaintained, unknownStatus);
        assertThat(decisionUnknown.allowMdmDepartmentWrite()).isFalse();
        assertThat(decisionUnknown.effectiveOwner()).isEqualTo(DepartmentCodePolicy.DeptMaintenanceOwner.LOCAL);
        assertThat(decisionUnknown.pendingVerification()).isTrue();
        assertThat(decisionUnknown.nextMdmEnabled()).isEqualTo(0);

        // Explicit disabled push keeps DTS-maintained department
        var disabledStatus = DepartmentCodePolicy.parseMdmStatus("0", "INACTIVE");
        var decisionDisabled = DepartmentCodePolicy.evaluateMdmDepartmentAuthority(dtsMaintained, disabledStatus);
        assertThat(decisionDisabled.allowMdmDepartmentWrite()).isFalse();
        assertThat(decisionDisabled.effectiveOwner()).isEqualTo(DepartmentCodePolicy.DeptMaintenanceOwner.LOCAL);
        assertThat(decisionDisabled.nextMdmEnabled()).isEqualTo(0);

        // Explicit re-enable reclaims authority back to MDM with reclaim flag
        var enabledStatus = DepartmentCodePolicy.parseMdmStatus("1", "ACTIVE");
        var decisionReclaim = DepartmentCodePolicy.evaluateMdmDepartmentAuthority(dtsMaintained, enabledStatus);
        assertThat(decisionReclaim.allowMdmDepartmentWrite()).isTrue();
        assertThat(decisionReclaim.effectiveOwner()).isEqualTo(DepartmentCodePolicy.DeptMaintenanceOwner.MDM);
        assertThat(decisionReclaim.reclaimedByMdm()).isTrue();
        assertThat(decisionReclaim.nextMdmEnabled()).isEqualTo(1);
    }

    @Test
    @DisplayName("F4-TC01 / TC02: MDM 组织同步跳过非法或本地命名空间编码，Keycloak 组属性写入 dept_code，修改编码报 409")
    void orgServiceEnforcesMdmValidationGroupDeptCodeAndImmutability() {
        OrganizationRepository repo = mock(OrganizationRepository.class);
        AdminKeycloakUserRepository users = mock(AdminKeycloakUserRepository.class);
        KeycloakAdminClient kc = mock(KeycloakAdminClient.class);
        KeycloakAuthService auth = mock(KeycloakAuthService.class);
        when(auth.obtainClientCredentialsToken("cli", "sec"))
            .thenReturn(new KeycloakAuthService.TokenResponse("tok", null, null, null, null, null, null, null));
        when(repo.findAll()).thenReturn(List.of());
        when(repo.findFirstByDeptCodeIgnoreCase(any())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> {
            OrganizationNode n = inv.getArgument(0);
            if (n.getId() == null) n.setId(55L);
            return n;
        });
        KeycloakGroupDTO createdGrp = new KeycloakGroupDTO();
        createdGrp.setId("grp-55");
        when(kc.createGroup(any(), any(), eq("tok"))).thenReturn(createdGrp);

        OrganizationService service = new OrganizationService(
            repo,
            users,
            kc,
            auth,
            "cli",
            "sec",
            true,
            "",
            "",
            "",
            "",
            new MdmGatewayProperties()
        );

        int changed = service.syncFromMdm(
            List.of(
                new OrganizationService.MdmOrgRecord("MDM01", "ORG1", "", "正规部门", "正规", "1", "1", "DEPT"),
                new OrganizationService.MdmOrgRecord("DTS-ILLEGAL", "ORG1", "", "抢本地前缀", "抢", "1", "2", "DEPT"),
                new OrganizationService.MdmOrgRecord("A".repeat(65), "ORG1", "", "超长编码", "超长", "1", "3", "DEPT")
            )
        );
        assertThat(changed).isEqualTo(1);

        ArgumentCaptor<KeycloakGroupDTO> groupCaptor = ArgumentCaptor.forClass(KeycloakGroupDTO.class);
        verify(kc).createGroup(groupCaptor.capture(), eq(null), eq("tok"));
        assertThat(groupCaptor.getValue().getAttributes()).containsEntry("dept_code", List.of("MDM01"));

        // Attempting to change deptCode on update must throw DEPT_CODE_IMMUTABLE
        OrganizationNode existing = org(55L, "MDM01", "正规部门", "ORG1", "1");
        existing.setRoot(true);
        when(repo.findById(55L)).thenReturn(Optional.of(existing));
        assertThatThrownBy(() -> service.update(55L, "改名", null, null, true, "MDM99"))
            .isInstanceOf(DepartmentCodeException.class)
            .satisfies(ex -> assertThat(((DepartmentCodeException) ex).getErrorCode()).isEqualTo(DepartmentCodePolicy.ERR_DEPT_CODE_IMMUTABLE));
    }

    @Test
    @DisplayName("S1/T03: KeycloakUserProvisioningService 合并属性而不整表覆盖，无部门维护权时保留 DTS 部门属性与组")
    void provisioningMergesAttributesAndPreservesDtsDepartmentWhenAuthorityDenied() {
        KeycloakAdminClient kc = mock(KeycloakAdminClient.class);
        KeycloakAuthService auth = mock(KeycloakAuthService.class);
        OrganizationRepository orgRepo = mock(OrganizationRepository.class);
        when(auth.obtainClientCredentialsToken("cli", "sec"))
            .thenReturn(new KeycloakAuthService.TokenResponse("tok", null, null, null, null, null, null, null));

        KeycloakUserDTO existing = new KeycloakUserDTO();
        existing.setId("kc-9");
        existing.setUsername("bob");
        existing.setFullName("Bob");
        existing.setEnabled(true);
        existing.setAttributes(
            Map.of(
                "dept_code", List.of("DTS-LOCAL01"),
                "dept_name", List.of("本地维护部门"),
                "dts_custom_flag", List.of("keep-me")
            )
        );
        when(kc.findByUsernameStrict("bob", "tok")).thenReturn(Optional.of(existing));

        KeycloakUserProvisioningService service = new KeycloakUserProvisioningService(
            kc,
            auth,
            orgRepo,
            new MdmGatewayProperties(),
            "cli",
            "sec"
        );
        PersonnelPayload mdmPush = new PersonnelPayload(
            "P009", null, "bob", "Bob New", null, "MDM-OTHER", "院级其他部",
            null, null, null, null, null, "INACTIVE", null, null, Map.of("status", "0")
        );

        var result = service.provisionWithoutDepartmentChange(mdmPush, "bob");

        ArgumentCaptor<KeycloakUserDTO> updated = ArgumentCaptor.forClass(KeycloakUserDTO.class);
        verify(kc).updateUser(eq("kc-9"), updated.capture(), eq("tok"));
        assertThat(updated.getValue().getAttributes().get("dept_code")).containsExactly("DTS-LOCAL01");
        assertThat(updated.getValue().getAttributes().get("dept_name")).containsExactly("本地维护部门");
        assertThat(updated.getValue().getAttributes().get("dts_custom_flag")).containsExactly("keep-me");
        assertThat(result.groupPaths()).isNull();
        verify(kc, never()).addUserToGroup(any(), any(), any());
    }

    private static OrganizationNode org(Long id, String deptCode, String name, String orgCode, String status) {
        OrganizationNode node = new OrganizationNode();
        node.setId(id);
        node.setDeptCode(deptCode);
        node.setName(name);
        node.setOrgCode(orgCode);
        node.setStatus(status);
        return node;
    }
}
