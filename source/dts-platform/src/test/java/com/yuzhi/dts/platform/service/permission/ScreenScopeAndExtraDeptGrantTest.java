package com.yuzhi.dts.platform.service.permission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.domain.permission.AssetGrant;
import com.yuzhi.dts.platform.repository.permission.AssetGrantRepository;
import com.yuzhi.dts.platform.repository.permission.AssetOwnershipRepository;
import com.yuzhi.dts.platform.security.session.PortalSessionRegistry;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.GrantCommand;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.ScreenScopeCommand;
import com.yuzhi.dts.platform.service.permission.AssetPermissionService.ScreenScopeDecision;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ScreenScopeAndExtraDeptGrantTest {

    private AssetOwnershipRepository ownershipRepository;
    private AssetGrantRepository grantRepository;
    private AdminDirectoryGateway directoryGateway;
    private PortalSessionRegistry sessionRegistry;
    private AssetPermissionService service;

    @BeforeEach
    void setUp() {
        ownershipRepository = mock(AssetOwnershipRepository.class);
        grantRepository = mock(AssetGrantRepository.class);
        directoryGateway = mock(AdminDirectoryGateway.class);
        sessionRegistry = mock(PortalSessionRegistry.class);
        service = new AssetPermissionService(
            ownershipRepository,
            grantRepository,
            null,
            directoryGateway,
            sessionRegistry
        );
    }

    @Test
    void upsertGrantMergesExtraDeptsAndPreservesManagerRank() {
        AdminDirectoryGateway.OrgNode d1 = orgNode(2601L, null, "光电研究室");
        AdminDirectoryGateway.OrgNode d2 = orgNode(2L, "D02", "财务部");
        when(directoryGateway.fetchOrgTree(true)).thenReturn(List.of(d1, d2));

        AssetGrant existing = new AssetGrant();
        existing.setId(42L);
        existing.setAssetType("SCREEN");
        existing.setAssetId("71");
        existing.setGranteeType("USER");
        existing.setGranteeId("zhangsan");
        existing.setPermission("MANAGE");
        existing.setGrantReason("analytics_screen_permission:OWNER");
        existing.setExtraDeptCodesList(List.of("D02"));
        when(grantRepository.findByAssetTypeAndAssetId("SCREEN", "71")).thenReturn(List.of(existing));
        when(grantRepository.save(any(AssetGrant.class))).thenAnswer(inv -> inv.getArgument(0));

        AssetGrant saved = service.upsertGrant(new GrantCommand(
            "SCREEN",
            "71",
            "USER",
            "zhangsan",
            "READ",
            false,
            null,
            null,
            "analytics_screen_permission:VIEWER",
            "leader01",
            List.of("2601", "D02"),
            true
        ));

        assertThat(saved.getPermission()).isEqualTo("MANAGE");
        assertThat(saved.getGrantReason()).isEqualTo("analytics_screen_permission:OWNER");
        assertThat(saved.getExtraDeptCodesList()).containsExactly("D02", "2601");
    }

    @Test
    void managerGrantKeepsViewerDeptsOnUpgradeAndAcceptsItsOwnDepts() {
        when(directoryGateway.fetchOrgTree(true)).thenReturn(List.of(orgNode(2601L, null, "光电研究室"), orgNode(2L, "D02", "财务部")));
        AssetGrant existing = new AssetGrant();
        existing.setId(43L);
        existing.setAssetType("SCREEN");
        existing.setAssetId("71");
        existing.setGranteeType("USER");
        existing.setGranteeId("zhangsan");
        existing.setPermission("READ");
        existing.setExtraDeptCodesList(List.of("D02"));
        when(grantRepository.findByAssetTypeAndAssetId("SCREEN", "71")).thenReturn(List.of(existing));
        when(grantRepository.save(any(AssetGrant.class))).thenAnswer(inv -> inv.getArgument(0));

        AssetGrant upgraded = service.upsertGrant(new GrantCommand(
            "SCREEN", "71", "USER", "zhangsan", "MANAGE", false, null, null, "analytics_screen_permission:MANAGER", "owner01", null, false
        ));
        assertThat(upgraded.getPermission()).isEqualTo("MANAGE");
        assertThat(upgraded.getExtraDeptCodesList()).containsExactly("D02");

        AssetGrant reassigned = service.upsertGrant(new GrantCommand(
            "SCREEN", "71", "USER", "zhangsan", "MANAGE", false, null, null, "analytics_screen_permission:MANAGER", "leader01", List.of("2601"), false
        ));
        assertThat(reassigned.getExtraDeptCodesList()).containsExactly("2601");
    }

    @Test
    void upsertGrantRejectsUnknownDeptCodeWhenOrgDirectoryPresent() {
        when(directoryGateway.fetchOrgTree(true)).thenReturn(List.of(orgNode(1L, "D01", "规划部")));

        assertThatThrownBy(() -> service.upsertGrant(new GrantCommand(
            "SCREEN",
            "71",
            "USER",
            "zhangsan",
            "READ",
            false,
            null,
            null,
            null,
            "admin",
            List.of("UNKNOWN_DEPT"),
            true
        ))).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("unknown department code");
    }

    @Test
    void removeGrantExtraDeptRemovesSingleDeptAndRetainsReadGrant() {
        AssetGrant existing = new AssetGrant();
        existing.setId(55L);
        existing.setAssetType("SCREEN");
        existing.setAssetId("71");
        existing.setGranteeType("USER");
        existing.setGranteeId("zhangsan");
        existing.setPermission("READ");
        existing.setExtraDeptCodesList(List.of("D01", "D03"));
        when(grantRepository.findById(55L)).thenReturn(Optional.of(existing));
        when(grantRepository.save(any(AssetGrant.class))).thenAnswer(inv -> inv.getArgument(0));

        Optional<AssetGrant> updated = service.removeGrantExtraDept("SCREEN", "71", 55L, "D01");

        assertThat(updated).isPresent();
        assertThat(updated.orElseThrow().getPermission()).isEqualTo("READ");
        assertThat(updated.orElseThrow().getExtraDeptCodesList()).containsExactly("D03");
    }

    @Test
    void resolveScreenScopeComputesUnionOfUserDeptUserGrantAndRoleGrantWithoutOrgRecursion() {
        AdminDirectoryGateway.OrgNode parent = orgNode(10L, "D01", "规划部");
        AdminDirectoryGateway.OrgNode child = orgNode(11L, "D01_SUB", "规划一室");
        parent.setChildren(List.of(child));
        AdminDirectoryGateway.OrgNode finance = orgNode(20L, "D02", "财务部");
        AdminDirectoryGateway.OrgNode rd = orgNode(30L, "D03", "研发一部");
        when(directoryGateway.fetchOrgTreeReadOnly()).thenReturn(List.of(parent, finance, rd));
        when(directoryGateway.fetchUserAuthSnapshot("zhangsan")).thenReturn(Optional.of(
            new AdminDirectoryGateway.UserAuthSnapshot(
                "kc-1",
                "zhangsan",
                "张三",
                "D02",
                "财务部",
                List.of("ROLE_EMPLOYEE", "ROLE_PLANNING_READER"),
                true,
                true,
                "ACTIVE",
                "SYNCED",
                "GENERAL",
                null,
                "D02"
            )
        ));

        AssetGrant userGrant = new AssetGrant();
        userGrant.setGranteeType("USER");
        userGrant.setGranteeId("zhangsan");
        userGrant.setPermission("READ");
        userGrant.setExtraDeptCodesList(List.of("D01"));

        AssetGrant roleGrant = new AssetGrant();
        roleGrant.setGranteeType("ROLE");
        roleGrant.setGranteeId("ROLE_PLANNING_READER");
        roleGrant.setPermission("READ");
        roleGrant.setExtraDeptCodesList(List.of("D03"));

        when(grantRepository.findActiveGrantsForUser(
            eq("SCREEN"), eq("71"), eq("zhangsan"), anyList(), eq("D02"), any(Instant.class)
        )).thenReturn(List.of(userGrant, roleGrant));

        ScreenScopeDecision decision = service.resolveScreenDataScope(new ScreenScopeCommand(
            "zhangsan",
            List.of("ROLE_EMPLOYEE"),
            "D02",
            "71",
            null,
            false,
            List.of()
        ));

        assertThat(decision.screenReadAllowed()).isTrue();
        assertThat(decision.authContextStale()).isFalse();
        assertThat(decision.scope()).isEqualTo("DEPTS");
        assertThat(decision.deptCodes()).containsExactly("D02", "D01", "D03");
        assertThat(decision.deptCodes()).doesNotContain("D01_SUB");
        assertThat(decision.deptLabels()).containsEntry("D01", "规划部").containsEntry("D02", "财务部").containsEntry("D03", "研发一部");
    }

    @Test
    void resolveScreenScopeGrantsAllToInstituteLeaderWithScreenReadGrant() {
        when(directoryGateway.fetchOrgTreeReadOnly()).thenReturn(List.of(orgNode(1L, "D01", "规划部")));
        when(directoryGateway.fetchUserAuthSnapshot("leader_inst")).thenReturn(Optional.of(
            new AdminDirectoryGateway.UserAuthSnapshot(
                "kc-leader",
                "leader_inst",
                "所领导",
                "D01",
                "规划部",
                List.of("ROLE_INST_LEADER"),
                true,
                true,
                "ACTIVE",
                "SYNCED",
                "IMPORTANT",
                null,
                "D01"
            )
        ));
        AssetGrant viewerGrant = new AssetGrant();
        viewerGrant.setGranteeType("USER");
        viewerGrant.setGranteeId("leader_inst");
        viewerGrant.setPermission("READ");
        when(grantRepository.findActiveGrantsForUser(
            eq("SCREEN"), eq("71"), eq("leader_inst"), anyList(), eq("D01"), any(Instant.class)
        )).thenReturn(List.of(viewerGrant));

        ScreenScopeDecision decision = service.resolveScreenDataScope(new ScreenScopeCommand(
            "leader_inst",
            List.of("ROLE_INST_LEADER"),
            "D01",
            "71",
            null,
            false,
            List.of()
        ));

        assertThat(decision.screenReadAllowed()).isTrue();
        assertThat(decision.scope()).isEqualTo("ALL");
    }

    @Test
    void resolveScreenScopeRevokesSessionWhenDepartmentChangedInDirectory() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user")).thenReturn(Optional.of(
            new AdminDirectoryGateway.UserAuthSnapshot(
                "kc-moved",
                "moved_user",
                "调岗员工",
                "D03",
                "研发一部",
                List.of("ROLE_EMPLOYEE"),
                true,
                true,
                "ACTIVE",
                "SYNCED",
                "GENERAL",
                null,
                "D03"
            )
        ));

        ScreenScopeDecision decision = service.resolveScreenDataScope(new ScreenScopeCommand(
            "moved_user",
            List.of("ROLE_EMPLOYEE"),
            "D01",
            "71",
            null,
            true,
            List.of()
        ));

        assertThat(decision.authContextStale()).isTrue();
        assertThat(decision.screenReadAllowed()).isFalse();
        assertThat(decision.reason()).isEqualTo("dept_changed");
        verify(sessionRegistry).invalidateByUsername("moved_user");
    }

    @Test
    void rechecksOlderCachedDepartmentBeforeRevokingSessionAfterRelogin() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user"))
            .thenReturn(Optional.of(movedUserSnapshot("D01", "10")), Optional.of(movedUserSnapshot("D03", "30")));

        assertThat(service.resolveScreenDataScope(movedUserCommand("D01")).deptCodes()).containsExactly("D01");
        assertThat(service.resolveScreenDataScope(movedUserCommand("D01")).deptCodes()).containsExactly("D01");
        ScreenScopeDecision decision = service.resolveScreenDataScope(movedUserCommand("D03"));

        assertThat(decision.authContextStale()).isFalse();
        assertThat(decision.deptCodes()).containsExactly("D03");
        verify(directoryGateway, times(2)).fetchUserAuthSnapshot("moved_user");
        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void verifiedLegacyOrgIdUsesCanonicalScopeButDoesNotAcceptPreviousDept() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user"))
            .thenReturn(Optional.of(movedUserSnapshot("D03", "30")));

        ScreenScopeDecision current = service.resolveScreenDataScope(movedUserCommand("30"));
        assertThat(current.screenReadAllowed()).isTrue();
        assertThat(current.authContextStale()).isFalse();
        assertThat(current.deptCodes()).containsExactly("D03");
        verifyNoInteractions(sessionRegistry);

        ScreenScopeDecision previous = service.resolveScreenDataScope(movedUserCommand("10"));
        assertThat(previous.authContextStale()).isTrue();
        assertThat(previous.reason()).isEqualTo("dept_changed");
        verify(sessionRegistry).invalidateByUsername("moved_user");
    }

    @Test
    void unavailableDirectoryRecheckPreservesCachedRejection() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user"))
            .thenReturn(Optional.of(movedUserSnapshot("D01", "10")))
            .thenThrow(new AdminGatewayException("directory unavailable"));

        assertThat(service.resolveScreenDataScope(movedUserCommand("D01")).screenReadAllowed()).isTrue();
        ScreenScopeDecision decision = service.resolveScreenDataScope(movedUserCommand("D03"));

        assertThat(decision.authContextStale()).isTrue();
        assertThat(decision.reason()).isEqualTo("dept_changed");
        verify(directoryGateway, times(2)).fetchUserAuthSnapshot("moved_user");
        verify(sessionRegistry).invalidateByUsername("moved_user");
    }

    @Test
    void verifiedLegacyOrgIdDoesNotPreventRevocationAfterGovernanceRoleDowngrade() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user"))
            .thenReturn(Optional.of(movedUserSnapshot("D03", "30")));

        ScreenScopeDecision decision = service.resolveScreenDataScope(
            new ScreenScopeCommand("moved_user", List.of("ROLE_DEPT_LEADER"), "30", "71", null, true, List.of())
        );

        assertThat(decision.authContextStale()).isTrue();
        assertThat(decision.reason()).isEqualTo("role_downgraded");
        verify(sessionRegistry).invalidateByUsername("moved_user");
    }

    @Test
    void accountInDisabledOrRootDepartmentGetsNoDeptScopeWithoutRevokingSession() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user")).thenReturn(Optional.of(snapshot(null, "IT11002", "ROLE_EMPLOYEE")));

        ScreenScopeDecision decision = service.resolveScreenDataScope(movedUserCommand("IT11002"));

        assertThat(decision.authContextStale()).isFalse();
        assertThat(decision.deptCodes()).isEmpty();
        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void accountWithoutDepartmentUsesProfileDepartmentWithoutRevokingSession() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user")).thenReturn(Optional.of(snapshot("D01", null, "ROLE_EMPLOYEE")));

        ScreenScopeDecision decision = service.resolveScreenDataScope(movedUserCommand(null));

        assertThat(decision.authContextStale()).isFalse();
        assertThat(decision.deptCodes()).containsExactly("D01");
        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void departmentAssignedAfterLoginStillRevokesSession() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user")).thenReturn(Optional.of(snapshot("D01", "D01", "ROLE_EMPLOYEE")));

        ScreenScopeDecision decision = service.resolveScreenDataScope(movedUserCommand(null));

        assertThat(decision.authContextStale()).isTrue();
        assertThat(decision.reason()).isEqualTo("dept_changed");
        verify(sessionRegistry).invalidateByUsername("moved_user");
    }

    @Test
    void aliasGovernanceRoleIsNotTreatedAsDowngrade() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user"))
            .thenReturn(Optional.of(snapshot("D03", "D03", "DEPARTMENT_LEADER")));

        // 登录时 DEPARTMENT_LEADER 会映射出 ROLE_DEPT_LEADER，同时保留原名。
        ScreenScopeDecision decision = service.resolveScreenDataScope(new ScreenScopeCommand(
            "moved_user", List.of("ROLE_DEPT_LEADER", "ROLE_DEPARTMENT_LEADER"), "D03", "71", null, true, List.of()
        ));

        assertThat(decision.authContextStale()).isFalse();
        verifyNoInteractions(sessionRegistry);
    }

    @Test
    void aliasInstituteLeaderKeepsInstituteScope() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user"))
            .thenReturn(Optional.of(snapshot("D03", "D03", "INSTITUTE_LEADER")));

        ScreenScopeDecision decision = service.resolveScreenDataScope(new ScreenScopeCommand(
            "moved_user", List.of("ROLE_INST_LEADER", "ROLE_INSTITUTE_LEADER"), "D03", "71", null, true, List.of()
        ));

        assertThat(decision.authContextStale()).isFalse();
        assertThat(decision.scope()).isEqualTo("ALL");
    }

    @Test
    void failedSessionRevokeIsReportedInsteadOfSendingUserToLogin() {
        when(directoryGateway.fetchUserAuthSnapshot("moved_user")).thenReturn(Optional.of(movedUserSnapshot("D03", null)));
        when(sessionRegistry.invalidateByUsername("moved_user")).thenThrow(new IllegalStateException("session store unavailable"));

        assertThatThrownBy(() -> service.resolveScreenDataScope(movedUserCommand("D01")))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("session store unavailable");
    }

    private static AdminDirectoryGateway.UserAuthSnapshot snapshot(String deptCode, String accountDeptCode, String role) {
        return new AdminDirectoryGateway.UserAuthSnapshot(
            "kc-moved", "moved_user", "调岗员工", deptCode, null, List.of(role), true, true, "ACTIVE", "SYNCED", "GENERAL", null, accountDeptCode
        );
    }

    private static AdminDirectoryGateway.UserAuthSnapshot movedUserSnapshot(String deptCode, String legacyDeptCode) {
        return new AdminDirectoryGateway.UserAuthSnapshot(
            "kc-moved", "moved_user", "调岗员工", deptCode, null, List.of("ROLE_EMPLOYEE"), true, true, "ACTIVE", "SYNCED", "GENERAL", legacyDeptCode, deptCode
        );
    }

    private static ScreenScopeCommand movedUserCommand(String deptCode) {
        return new ScreenScopeCommand("moved_user", List.of("ROLE_EMPLOYEE"), deptCode, "71", null, true, List.of());
    }

    @Test
    void screenScopedAllDeptsGrantGivesAllOnlyOnTargetScreenAndRevertsOnRevoke() {
        when(directoryGateway.fetchOrgTreeReadOnly()).thenReturn(List.of(
            orgNode(1L, "D01", "规划部"),
            orgNode(2L, "D02", "财务部")
        ));
        when(directoryGateway.fetchUserAuthSnapshot("dept_leader_fin")).thenReturn(Optional.of(
            new AdminDirectoryGateway.UserAuthSnapshot(
                "kc-dl-fin",
                "dept_leader_fin",
                "财务部领导",
                "D02",
                "财务部",
                List.of("ROLE_DEPT_LEADER"),
                true,
                true,
                "ACTIVE",
                "SYNCED",
                "IMPORTANT",
                null,
                "D02"
            )
        ));

        when(grantRepository.findByAssetTypeAndAssetId("SCREEN", "17")).thenReturn(List.of());
        when(grantRepository.save(any(AssetGrant.class))).thenAnswer(inv -> {
            AssetGrant g = inv.getArgument(0);
            if (g.getId() == null) {
                g.setId(88L);
            }
            return g;
        });

        AssetGrant saved = service.upsertGrant(new GrantCommand(
            "SCREEN",
            "17",
            "USER",
            "dept_leader_fin",
            "READ",
            false,
            null,
            null,
            "ANALYTICS_SCREEN:VIEWER",
            "xiezm",
            List.of("*"),
            true
        ));
        assertThat(saved.getExtraDeptCodesList()).containsExactly(AssetPermissionService.ALL_DEPTS_GRANT_TOKEN);

        when(grantRepository.findActiveGrantsForUser(
            eq("SCREEN"), eq("17"), eq("dept_leader_fin"), anyList(), eq("D02"), any(Instant.class)
        )).thenReturn(List.of(saved));

        ScreenScopeDecision screen17All = service.resolveScreenDataScope(new ScreenScopeCommand(
            "dept_leader_fin",
            List.of("ROLE_DEPT_LEADER"),
            "D02",
            "17",
            null,
            false,
            List.of()
        ));
        assertThat(screen17All.screenReadAllowed()).isTrue();
        assertThat(screen17All.scope()).isEqualTo("ALL");
        assertThat(screen17All.reason()).isEqualTo("screen_all_depts_grant");

        // Another screen (19) where dept_leader_fin is a regular VIEWER stays restricted to D02
        AssetGrant plainViewer = new AssetGrant();
        plainViewer.setGranteeType("USER");
        plainViewer.setGranteeId("dept_leader_fin");
        plainViewer.setPermission("READ");
        plainViewer.setExtraDeptCodesList(List.of());
        when(grantRepository.findActiveGrantsForUser(
            eq("SCREEN"), eq("19"), eq("dept_leader_fin"), anyList(), eq("D02"), any(Instant.class)
        )).thenReturn(List.of(plainViewer));

        ScreenScopeDecision screen19Depts = service.resolveScreenDataScope(new ScreenScopeCommand(
            "dept_leader_fin",
            List.of("ROLE_DEPT_LEADER"),
            "D02",
            "19",
            null,
            false,
            List.of()
        ));
        assertThat(screen19Depts.scope()).isEqualTo("DEPTS");
        assertThat(screen19Depts.deptCodes()).containsExactly("D02");

        // Revoking __ALL_DEPTS__ on screen 17 keeps READ access and reverts scope to D02 with changed policyVersion
        when(grantRepository.findById(88L)).thenReturn(Optional.of(saved));
        Optional<AssetGrant> afterRevoke = service.removeGrantExtraDept(
            "SCREEN",
            "17",
            88L,
            AssetPermissionService.ALL_DEPTS_GRANT_TOKEN
        );
        assertThat(afterRevoke).isPresent();
        assertThat(afterRevoke.orElseThrow().getExtraDeptCodesList()).isEmpty();

        ScreenScopeDecision screen17Reverted = service.resolveScreenDataScope(new ScreenScopeCommand(
            "dept_leader_fin",
            List.of("ROLE_DEPT_LEADER"),
            "D02",
            "17",
            null,
            false,
            List.of()
        ));
        assertThat(screen17Reverted.scope()).isEqualTo("DEPTS");
        assertThat(screen17Reverted.deptCodes()).containsExactly("D02");
        assertThat(screen17Reverted.policyVersion()).isNotEqualTo(screen17All.policyVersion());
    }

    @Test
    void upsertGrantWithSetSemanticsOverwritesPriorAllDeptsAndEditKeepsExtraDepts() {
        when(directoryGateway.fetchOrgTree(true)).thenReturn(List.of(
            orgNode(1202L, null, "财务部"), orgNode(1203L, null, "研发部")));
        AssetGrant existing = new AssetGrant();
        existing.setId(99L);
        existing.setAssetType("SCREEN");
        existing.setAssetId("10");
        existing.setGranteeType("USER");
        existing.setGranteeId("test1");
        existing.setPermission("READ");
        existing.setExtraDeptCodesList(List.of(AssetPermissionService.ALL_DEPTS_GRANT_TOKEN));

        when(grantRepository.findByAssetTypeAndAssetId("SCREEN", "10")).thenReturn(List.of(existing));
        when(grantRepository.save(any(AssetGrant.class))).thenAnswer(inv -> inv.getArgument(0));

        // 1. Re-selecting "本部门 + 指定部门" (mergeExtraDepts=false) replaces __ALL_DEPTS__ with ["1202"]
        AssetGrant customDepts = service.upsertGrant(new GrantCommand(
            "SCREEN",
            "10",
            "USER",
            "test1",
            "READ",
            false,
            null,
            null,
            "ANALYTICS_SCREEN:VIEWER",
            "xiezm",
            List.of("1202"),
            false
        ));
        assertThat(customDepts.getExtraDeptCodesList()).containsExactly("1202");

        // 2. Row "+部门" (mergeExtraDepts=true) appends ["1203"] onto ["1202"]
        AssetGrant appended = service.upsertGrant(new GrantCommand(
            "SCREEN",
            "10",
            "USER",
            "test1",
            "READ",
            false,
            null,
            null,
            "ANALYTICS_SCREEN:VIEWER",
            "xiezm",
            List.of("1203"),
            true
        ));
        assertThat(appended.getExtraDeptCodesList()).containsExactly("1202", "1203");

        // 3. Re-grant __ALL_DEPTS__, then re-select "仅本部门" (extraDeptCodes=[], mergeExtraDepts=false) -> clears to []
        existing.setExtraDeptCodesList(List.of(AssetPermissionService.ALL_DEPTS_GRANT_TOKEN));
        AssetGrant selfOnly = service.upsertGrant(new GrantCommand(
            "SCREEN",
            "10",
            "USER",
            "test1",
            "READ",
            false,
            null,
            null,
            "ANALYTICS_SCREEN:VIEWER",
            "xiezm",
            List.of(),
            false
        ));
        assertThat(selfOnly.getExtraDeptCodesList()).isEmpty();

        // 4. Upgrading to EDIT (MANAGER) without extraDeptCodes keeps the departments the viewer already had
        existing.setExtraDeptCodesList(List.of(AssetPermissionService.ALL_DEPTS_GRANT_TOKEN));
        AssetGrant upgraded = service.upsertGrant(new GrantCommand(
            "SCREEN",
            "10",
            "USER",
            "test1",
            "EDIT",
            false,
            null,
            null,
            "ANALYTICS_SCREEN:MANAGER",
            "xiezm",
            null,
            false
        ));
        assertThat(upgraded.getExtraDeptCodesList()).containsExactly(AssetPermissionService.ALL_DEPTS_GRANT_TOKEN);
    }

    private static AdminDirectoryGateway.OrgNode orgNode(Long id, String code, String name) {
        AdminDirectoryGateway.OrgNode node = new AdminDirectoryGateway.OrgNode();
        node.setId(id);
        node.setDeptCode(code);
        node.setName(name);
        node.setIsRoot(false);
        node.setDisabled(false);
        return node;
    }
}
