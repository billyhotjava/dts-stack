package com.yuzhi.dts.admin.service.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminApprovalRequestRepository;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.AdminRoleAssignmentRepository;
import com.yuzhi.dts.admin.repository.AdminRoleMemberRepository;
import com.yuzhi.dts.admin.repository.ChangeRequestRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.repository.PersonImportRecordRepository;
import com.yuzhi.dts.admin.repository.PersonProfileRepository;
import com.yuzhi.dts.admin.security.TriadAccountRegistry;
import com.yuzhi.dts.admin.service.ChangeRequestService;
import com.yuzhi.dts.admin.service.audit.AuditActionRequest;
import com.yuzhi.dts.admin.service.audit.AuditResultStatus;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.audit.ButtonCodes;
import com.yuzhi.dts.admin.service.audit.ChangeSnapshotFormatter;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakGroupDTO;
import com.yuzhi.dts.admin.service.dto.keycloak.KeycloakUserDTO;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.AuditContext;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.Issue;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.Mode;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.Outcome;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.RunView;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.SkipReason;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.UserResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.HttpClientErrorException;

/** 现场旧审批只改了属性和快照：属性写成组织 ID，人还挂在旧部门组里。批量修复要以已审批部门为准对齐。 */
@ExtendWith(MockitoExtension.class)
class UserDepartmentRepairServiceTest {

    private static final String TOKEN = "token";
    private static final AuditContext AUDIT = new AuditContext("sysadmin", List.of("ROLE_SYS_ADMIN"), "10.0.0.1", "test", "/api", "POST");

    @Mock
    private AdminKeycloakUserRepository userRepository;

    @Mock
    private OrganizationRepository organizationRepository;

    @Mock
    private PersonImportRecordRepository importRecordRepository;

    @Mock
    private KeycloakAdminClient keycloakAdminClient;

    @Mock
    private TriadAccountRegistry triadAccounts;

    @Mock
    private AuditV2Service auditV2Service;

    private final OrganizationNode root = org(1L, "ROOT", "院", null, null);
    private final OrganizationNode oldDept = org(123L, "D01", "旧部门", "g-old", root);
    private final OrganizationNode newDept = org(456L, "D02", "新部门", "g-new", root);
    private final List<Runnable> pending = new ArrayList<>();
    private final Map<String, KeycloakUserDTO> remoteUsers = new HashMap<>();
    private final Map<String, List<KeycloakGroupDTO>> remoteGroups = new HashMap<>();
    private final Map<String, KeycloakGroupDTO> groupDefinitions = new HashMap<>();
    private long nextUserId = 1;
    private AdminUserService adminUserService;

    @BeforeEach
    void setUp() {
        root.setRoot(true);
        adminUserService = spy(
            new AdminUserService(
                userRepository,
                mock(AdminApprovalRequestRepository.class),
                keycloakAdminClient,
                mock(AuditV2Service.class),
                mock(ChangeRequestService.class),
                mock(ChangeRequestRepository.class),
                mock(AdminRoleAssignmentRepository.class),
                mock(AdminRoleMemberRepository.class),
                organizationRepository,
                mock(PersonProfileRepository.class),
                mock(ChangeSnapshotFormatter.class),
                new ObjectMapper(),
                mock(KeycloakAuthService.class),
                "",
                "",
                "dts-system",
                false
            )
        );
        lenient().doReturn(new AdminUserService.ManagementToken(TOKEN, Instant.now().plusSeconds(3_600)))
            .when(adminUserService).resolveDepartmentManagementToken();
        lenient().when(triadAccounts.protectedUsernames()).thenReturn(Set.of("sysadmin"));
        lenient().when(organizationRepository.findAll(any(org.springframework.data.domain.Sort.class))).thenReturn(List.of(root, oldDept, newDept));
        lenient().when(organizationRepository.findByKeycloakGroupId("g-old")).thenReturn(Optional.of(oldDept));
        lenient().when(organizationRepository.findByKeycloakGroupId("g-new")).thenReturn(Optional.of(newDept));
        lenient().when(importRecordRepository.findLatestAppliedMdmRecords()).thenReturn(List.of());
        lenient().when(userRepository.tryLockDirectoryRepair()).thenReturn(true);
        lenient().when(userRepository.updateRepairedDepartment(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        lenient().when(keycloakAdminClient.findByIdStrict(anyString(), eq(TOKEN)))
            .thenAnswer(call -> Optional.ofNullable(remoteUsers.get(call.<String>getArgument(0))));
        lenient().when(keycloakAdminClient.listUserGroupsStrict(anyString(), eq(TOKEN)))
            .thenAnswer(call -> List.copyOf(remoteGroups.get(call.<String>getArgument(0))));
        groupDefinitions.put("g-new", group("g-new", "/院/新部门"));
        groupDefinitions.put("g-old", group("g-old", "/院/旧部门"));
        lenient().doAnswer(call -> {
            remoteUsers.get(call.<KeycloakUserDTO>getArgument(0).getId())
                .setAttributes(new LinkedHashMap<>(call.<Map<String, List<String>>>getArgument(1)));
            return null;
        }).when(keycloakAdminClient).replaceUserAttributes(any(), any(), eq(TOKEN));
        lenient().doAnswer(call -> {
            remoteGroups.get(call.<String>getArgument(0)).add(groupDefinitions.get(call.<String>getArgument(1)));
            return null;
        }).when(keycloakAdminClient).addUserToGroup(anyString(), anyString(), eq(TOKEN));
        lenient().doAnswer(call -> {
            remoteGroups.get(call.<String>getArgument(0)).removeIf(group -> group.getId().equals(call.<String>getArgument(1)));
            return null;
        }).when(keycloakAdminClient).removeUserFromGroup(anyString(), anyString(), eq(TOKEN));
    }

    @Test
    void checkReportsTheFieldCaseWithoutChangingAnything() {
        users(snapshot("alice", "D02", "新部门"));
        keycloakUser("alice", "456", "新部门", group("g-old", "/院/旧部门"), group("g-special", "/专项组"));

        RunView view = run(Mode.CHECK);

        UserResult alice = view.items().getFirst();
        assertThat(alice.outcome()).isEqualTo(Outcome.NEEDS_REPAIR);
        assertThat(alice.issues()).contains(Issue.MISSING_GROUP, Issue.OLD_GROUP, Issue.ATTRIBUTE);
        assertThat(alice.keycloakDeptCode()).isEqualTo("456");
        assertThat(alice.departmentGroups()).containsExactly("/院/旧部门");
        assertThat(alice.targetGroupPath()).isEqualTo("/院/新部门");
        verify(keycloakAdminClient, never()).addUserToGroup(anyString(), anyString(), anyString());
        verify(keycloakAdminClient, never()).removeUserFromGroup(anyString(), anyString(), anyString());
        verify(keycloakAdminClient, never()).replaceUserAttributes(any(), any(), anyString());
        verify(userRepository, never()).updateRepairedDepartment(any(), any(), any(), any(), any(), any(), any(), any());
        verify(auditV2Service).record(argThat((AuditActionRequest request) -> ButtonCodes.ORG_USER_DEPT_CHECK.equals(request.buttonCode())));
    }

    @Test
    void repairMovesGroupsKeepsSpecialGroupAndOnlyRewritesDepartmentAttributes() {
        AdminKeycloakUser alice = snapshot("alice", "456", "新部门");
        users(alice);
        KeycloakUserDTO remote = keycloakUser("alice", "456", "新部门", group("g-old", "/院/旧部门"), group("g-special", "/专项组"));
        remote.getAttributes().put("phone", List.of("01012345678"));

        RunView view = run(Mode.REPAIR);

        assertThat(view.status()).isEqualTo("DONE");
        assertThat(view.items().getFirst().outcome()).isEqualTo(Outcome.REPAIRED);
        assertThat(view.items().getFirst().approvedDeptCode()).isEqualTo("456");
        verify(keycloakAdminClient).removeUserFromGroup("kc-alice", "g-old", TOKEN);
        verify(keycloakAdminClient).addUserToGroup("kc-alice", "g-new", TOKEN);
        verify(keycloakAdminClient, never()).removeUserFromGroup("kc-alice", "g-special", TOKEN);
        verify(keycloakAdminClient).replaceUserAttributes(
            argThat((KeycloakUserDTO current) -> "kc-alice".equals(current.getId()) && "alice@example.test".equals(current.getEmail())),
            argThat(update ->
                update.get("dept_code").equals(List.of("D02")) &&
                update.get("phone").equals(List.of("01012345678"))
            ),
            eq(TOKEN)
        );
        verify(userRepository).updateRepairedDepartment(
            eq(alice.getId()), eq("kc-alice"), eq("456"), eq("新部门"), anyString(), eq("D02"), eq("新部门"),
            argThat(paths -> paths.contains("/院/新部门") && paths.contains("/专项组") && !paths.contains("/院/旧部门"))
        );
        verify(auditV2Service).record(argThat((AuditActionRequest request) -> ButtonCodes.ORG_USER_DEPT_REPAIR.equals(request.buttonCode())));
    }

    @Test
    void consistentUsersAndDepartmentsWithoutCodeAreLeftAlone() {
        OrganizationNode noCode = org(42L, null, "无编码部门", "g-42", root);
        when(organizationRepository.findAll(any(org.springframework.data.domain.Sort.class))).thenReturn(List.of(root, noCode));
        users(snapshot("bob", "42", "无编码部门"));
        keycloakUser("bob", "42", "无编码部门", group("g-42", "/院/无编码部门"));

        RunView view = run(Mode.CHECK);

        assertThat(view.outcomes()).containsEntry(Outcome.CONSISTENT, 1);
        assertThat(view.items()).isEmpty();
        verify(keycloakAdminClient, never()).replaceUserAttributes(any(), any(), anyString());
        verify(userRepository, never()).updateRepairedDepartment(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void reportsUndecidableDepartmentsWithoutTouchingKeycloak() {
        OrganizationNode codedAs123 = org(789L, "123", "编码重号部门", "g-789", root);
        newDept.setStatus("0");
        when(organizationRepository.findAll(any(org.springframework.data.domain.Sort.class))).thenReturn(List.of(root, oldDept, newDept, codedAs123));
        users(snapshot("amb", "123", "?"), snapshot("off", "D02", "新部门"), snapshot("gone", "D99", "?"), snapshot("none", null, null));

        RunView view = run(Mode.CHECK);

        assertThat(view.items())
            .extracting(UserResult::username, UserResult::skipReason)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("amb", SkipReason.DEPARTMENT_AMBIGUOUS),
                org.assertj.core.groups.Tuple.tuple("off", SkipReason.DEPARTMENT_UNASSIGNABLE),
                org.assertj.core.groups.Tuple.tuple("gone", SkipReason.DEPARTMENT_NOT_FOUND),
                org.assertj.core.groups.Tuple.tuple("none", SkipReason.NO_DEPARTMENT)
            );
        verify(keycloakAdminClient, never()).findByIdStrict(anyString(), anyString());
    }

    @Test
    void attributeFailureLeavesGroupsAloneAndContinuesWithTheNextUser() {
        users(snapshot("alice", "D02", "新部门"), snapshot("carol", "456", "新部门"));
        keycloakUser("alice", "456", "新部门", group("g-old", "/院/旧部门"));
        keycloakUser("carol", "456", "新部门", group("g-new", "/院/新部门"));
        doThrow(new IllegalStateException("Keycloak 拒绝")).when(keycloakAdminClient)
            .replaceUserAttributes(argThat((KeycloakUserDTO current) -> "kc-alice".equals(current.getId())), any(), eq(TOKEN));

        RunView view = run(Mode.REPAIR);

        assertThat(view.items().getFirst()).satisfies(item -> {
            assertThat(item.username()).isEqualTo("alice");
            assertThat(item.outcome()).isEqualTo(Outcome.FAILED);
            assertThat(item.error()).isEqualTo("Keycloak 拒绝");
        });
        assertThat(view.outcomes()).containsEntry(Outcome.REPAIRED, 1);
        verify(keycloakAdminClient, never()).removeUserFromGroup(eq("kc-alice"), anyString(), eq(TOKEN));
        verify(keycloakAdminClient, never()).addUserToGroup(eq("kc-alice"), anyString(), eq(TOKEN));
        verify(userRepository, never()).updateRepairedDepartment(any(), eq("kc-alice"), any(), any(), any(), any(), any(), any());
    }

    @Test
    void keycloakAttributePointingToAnotherDepartmentIsOnlyReported() {
        users(snapshot("dave", "D02", "新部门"), snapshot("erin", "D02", "新部门"));
        keycloakUser("dave", "D01", "旧部门", group("g-old", "/院/旧部门"));
        keycloakUser("erin", "123", "旧部门", group("g-old", "/院/旧部门"));

        RunView view = run(Mode.CHECK);

        assertThat(view.items())
            .extracting(UserResult::username, UserResult::skipReason, UserResult::keycloakDeptName)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("dave", SkipReason.KEYCLOAK_DEPARTMENT_CONFLICT, "旧部门"),
                org.assertj.core.groups.Tuple.tuple("erin", SkipReason.KEYCLOAK_DEPARTMENT_CONFLICT, "旧部门")
            );
        verify(keycloakAdminClient, never()).listUserGroupsStrict(anyString(), anyString());
        verify(keycloakAdminClient, never()).replaceUserAttributes(any(), any(), anyString());
        verify(userRepository, never()).updateRepairedDepartment(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void skipsDepartmentApprovedAfterCheckAndNeverWritesTheOldTarget() {
        AdminKeycloakUser listed = snapshot("frank", "D02", "新部门");
        users(listed);
        keycloakUser("frank", "456", "新部门", group("g-old", "/院/旧部门"));
        UserDepartmentRepairService service = service(Runnable::run);
        RunView check = service.start(Mode.CHECK, AUDIT);
        AdminKeycloakUser approvedMeanwhile = copyOf(listed, "D01", "旧部门");
        when(userRepository.findById(listed.getId())).thenReturn(Optional.of(approvedMeanwhile));

        RunView view = service.startRepair(check.runId(), AUDIT);

        assertThat(view.items().getFirst().skipReason()).isEqualTo(SkipReason.CHECK_CHANGED);
        assertThat(approvedMeanwhile.getDeptCode()).isEqualTo("D01");
        verify(keycloakAdminClient, never()).replaceUserAttributes(any(), any(), anyString());
        verify(keycloakAdminClient, never()).addUserToGroup(anyString(), anyString(), anyString());
        verify(userRepository, never()).updateRepairedDepartment(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void onlyTheCompletedCheckOwnedByTheAdministratorCanAuthorizeWrites() {
        AdminKeycloakUser alice = snapshot("alice", "D02", "新部门");
        users(alice);
        keycloakUser("alice", "456", "新部门", group("g-new", "/院/新部门"));
        UserDepartmentRepairService service = service(Runnable::run);
        AuditContext other = new AuditContext("other", AUDIT.actorRoles(), AUDIT.clientIp(), AUDIT.userAgent(), AUDIT.uri(), AUDIT.method());
        assertThatThrownBy(() -> service.startRepair("missing-check", AUDIT)).isInstanceOf(IllegalStateException.class);

        RunView check = service.start(Mode.CHECK, AUDIT);
        assertThatThrownBy(() -> service.startRepair(check.runId(), other)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.startRepair("old-check", AUDIT)).isInstanceOf(IllegalStateException.class);

        users(alice, snapshot("bob", "D02", "新部门"));
        keycloakUser("bob", "456", "新部门", group("g-old", "/院/旧部门"));
        RunView view = service.startRepair(check.runId(), AUDIT);

        assertThat(view.total()).isEqualTo(1);
        assertThat(view.outcomes()).containsEntry(Outcome.REPAIRED, 1);
        verify(keycloakAdminClient, never()).findByIdStrict(eq("kc-bob"), anyString());
        assertThatThrownBy(() -> service.startRepair(check.runId(), AUDIT)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void repairSkipsWhileAnotherDirectoryWriterHasTheLock() {
        users(snapshot("alice", "D02", "新部门"));
        keycloakUser("alice", "456", "新部门", group("g-new", "/院/新部门"));
        when(userRepository.tryLockDirectoryRepair()).thenReturn(false);

        RunView view = run(Mode.REPAIR);

        assertThat(view.items()).singleElement().extracting(UserResult::skipReason).isEqualTo(SkipReason.DIRECTORY_BUSY);
        verify(keycloakAdminClient, never()).replaceUserAttributes(any(), any(), anyString());
        verify(userRepository, never()).updateRepairedDepartment(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void repairingTheSnapshotAloneConvergesAfterRemoteGroupsAlreadyMoved() {
        AdminKeycloakUser stale = snapshot("alice", "D02", "新部门");
        stale.setGroupPaths(List.of("/院/旧部门"));
        users(stale);
        keycloakUser("alice", "D02", "新部门", group("g-new", "/院/新部门"));

        RunView view = run(Mode.REPAIR);

        assertThat(view.items()).singleElement().satisfies(item -> {
            assertThat(item.outcome()).isEqualTo(Outcome.REPAIRED);
            assertThat(item.issues()).contains(Issue.SNAPSHOT);
        });
        verify(userRepository).updateRepairedDepartment(
            stale.getId(), "kc-alice", "D02", "新部门", "[\"/院/旧部门\"]", "D02", "新部门", "[\"/院/新部门\"]"
        );
        verify(keycloakAdminClient, never()).addUserToGroup(anyString(), anyString(), anyString());
        verify(keycloakAdminClient, never()).removeUserFromGroup(anyString(), anyString(), anyString());
        verify(keycloakAdminClient, never()).replaceUserAttributes(any(), any(), anyString());
    }

    @Test
    void reportsCaseFoldedCodesAndAmbiguousRemoteLegacyValuesWithoutWriting() {
        OrganizationNode codedAs123 = org(789L, "123", "编码重号部门", "g-789", root);
        OrganizationNode codedAsLower = org(791L, "d01", "大小写重号部门", "g-791", root);
        when(organizationRepository.findAll(any(org.springframework.data.domain.Sort.class)))
            .thenReturn(List.of(root, oldDept, newDept, codedAs123, codedAsLower));
        users(snapshot("amb-local", "D01", "旧部门"), snapshot("amb-remote", "D02", "新部门"));
        keycloakUser("amb-remote", "123", "未知部门", group("g-new", "/院/新部门"));

        RunView view = run(Mode.CHECK);

        assertThat(view.items())
            .extracting(UserResult::skipReason)
            .containsExactly(SkipReason.DEPARTMENT_AMBIGUOUS, SkipReason.KEYCLOAK_DEPARTMENT_AMBIGUOUS);
        verify(keycloakAdminClient, never()).replaceUserAttributes(any(), any(), anyString());
    }

    @Test
    void reportsAccountIdentityMismatchWithoutWriting() {
        users(snapshot("alice", "D02", "新部门"));
        KeycloakUserDTO remote = keycloakUser("alice", "456", "新部门", group("g-old", "/院/旧部门"));
        remote.setUsername("another-account");

        RunView view = run(Mode.CHECK);

        assertThat(view.items()).singleElement().extracting(UserResult::skipReason).isEqualTo(SkipReason.KEYCLOAK_USER_MISMATCH);
        verify(keycloakAdminClient, never()).replaceUserAttributes(any(), any(), anyString());
    }

    @Test
    void obtainsAFreshManagementTokenBeforeReadingTheNextAccount() {
        users(snapshot("alice", "D02", "新部门"), snapshot("bob", "D02", "新部门"));
        keycloakUser("alice", "D02", "新部门", group("g-new", "/院/新部门"));
        keycloakUser("bob", "D02", "新部门", group("g-new", "/院/新部门"));
        doReturn(new AdminUserService.ManagementToken(TOKEN, Instant.now().plusSeconds(1)))
            .doReturn(new AdminUserService.ManagementToken(TOKEN, Instant.now().plusSeconds(3_600)))
            .when(adminUserService).resolveDepartmentManagementToken();

        assertThat(run(Mode.CHECK).outcomes()).containsEntry(Outcome.CONSISTENT, 2);
        verify(adminUserService, times(2)).resolveDepartmentManagementToken();
    }

    @Test
    void invalidKeycloakCredentialsStopTheRunAndAuditItAsFailed() {
        users(snapshot("alice", "D02", "新部门"), snapshot("bob", "D02", "新部门"));
        when(keycloakAdminClient.findByIdStrict("kc-alice", TOKEN)).thenThrow(new HttpClientErrorException(HttpStatus.UNAUTHORIZED));

        RunView view = run(Mode.CHECK);

        assertThat(view.status()).isEqualTo("FAILED");
        assertThat(view.processed()).isEqualTo(1);
        assertThat(view.outcomes()).containsEntry(Outcome.FAILED, 1);
        verify(keycloakAdminClient, never()).findByIdStrict(eq("kc-bob"), anyString());
        verify(auditV2Service).record(argThat(request -> request.result() == AuditResultStatus.FAILED));
    }

    @Test
    void auditFailureIsShownInTheResult() {
        users(snapshot("gina", "D02", "新部门"));
        keycloakUser("gina", "D02", "新部门", group("g-new", "/院/新部门"));
        UserDepartmentRepairService service = service(pending::add);
        when(auditV2Service.record(any())).thenAnswer(call -> {
            assertThat(service.latest().orElseThrow().status()).isEqualTo("RUNNING");
            throw new IllegalStateException("审计库不可用");
        });

        assertThat(service.start(Mode.CHECK, AUDIT).status()).isEqualTo("RUNNING");
        pending.removeFirst().run();
        RunView view = service.latest().orElseThrow();

        assertThat(view.status()).isEqualTo("DONE");
        assertThat(view.auditError()).isEqualTo("审计库不可用");
    }

    @Test
    void unexpectedErrorStillEndsTheRunAndRecordsAudit() {
        users(snapshot("hank", "D02", "新部门"));
        when(keycloakAdminClient.findByIdStrict("kc-hank", TOKEN)).thenThrow(new StackOverflowError());
        UserDepartmentRepairService service = service(Runnable::run);

        assertThatThrownBy(() -> service.start(Mode.CHECK, AUDIT)).isInstanceOf(StackOverflowError.class);

        assertThat(service.latest()).get().extracting(RunView::status).isEqualTo("FAILED");
        verify(auditV2Service).record(any());
        users();
        assertThat(service.start(Mode.CHECK, AUDIT).runId()).isNotBlank();
    }

    @Test
    void anAttributeWriteThatDropsTheEmailFailsBeforeGroupsMove() {
        users(snapshot("ivy", "456", "新部门"));
        keycloakUser("ivy", "456", "新部门", group("g-old", "/院/旧部门"));
        doAnswer(call -> {
            KeycloakUserDTO stored = remoteUsers.get(call.<KeycloakUserDTO>getArgument(0).getId());
            stored.setAttributes(new LinkedHashMap<>(call.<Map<String, List<String>>>getArgument(1)));
            stored.setEmail(null);
            return null;
        }).when(keycloakAdminClient).replaceUserAttributes(any(), any(), eq(TOKEN));

        RunView view = run(Mode.REPAIR);

        assertThat(view.items().getFirst()).satisfies(item -> {
            assertThat(item.outcome()).isEqualTo(Outcome.FAILED);
            assertThat(item.error()).contains("邮箱");
        });
        verify(keycloakAdminClient, never()).addUserToGroup(anyString(), anyString(), anyString());
        verify(keycloakAdminClient, never()).removeUserFromGroup(anyString(), anyString(), anyString());
        verify(userRepository, never()).updateRepairedDepartment(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void oneFailedAccountInTheCheckDoesNotBlockRepairingTheOthers() {
        users(snapshot("jack", "456", "新部门"), snapshot("kate", "456", "新部门"));
        keycloakUser("jack", "456", "新部门", group("g-old", "/院/旧部门"));
        keycloakUser("kate", "456", "新部门", group("g-old", "/院/旧部门"));
        remoteGroups.get("kc-kate").add(new KeycloakGroupDTO());

        UserDepartmentRepairService service = service(Runnable::run);
        RunView check = service.start(Mode.CHECK, AUDIT);
        assertThat(check.status()).isEqualTo("PARTIAL");
        assertThat(check.outcomes()).containsEntry(Outcome.NEEDS_REPAIR, 1).containsEntry(Outcome.FAILED, 1);

        RunView repair = service.startRepair(check.runId(), AUDIT);

        assertThat(repair.items()).singleElement().satisfies(item -> {
            assertThat(item.username()).isEqualTo("jack");
            assertThat(item.outcome()).isEqualTo(Outcome.REPAIRED);
        });
        verify(keycloakAdminClient).addUserToGroup("kc-jack", "g-new", TOKEN);
        verify(keycloakAdminClient, never()).addUserToGroup(eq("kc-kate"), anyString(), anyString());
    }

    @Test
    void onlyOneRunAtATime() {
        users();
        UserDepartmentRepairService service = service(pending::add);

        RunView check = service.start(Mode.CHECK, AUDIT);

        assertThatThrownBy(() -> service.startRepair(check.runId(), AUDIT)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.start(Mode.CHECK, AUDIT)).isInstanceOf(IllegalStateException.class);
        pending.forEach(Runnable::run);
        assertThat(service.latest()).get().extracting(RunView::status).isEqualTo("DONE");
    }

    private RunView run(Mode mode) {
        UserDepartmentRepairService service = service(Runnable::run);
        RunView check = service.start(Mode.CHECK, AUDIT);
        return mode == Mode.CHECK ? check : service.startRepair(check.runId(), AUDIT);
    }

    private UserDepartmentRepairService service(Executor executor) {
        return new UserDepartmentRepairService(
            adminUserService,
            userRepository,
            organizationRepository,
            importRecordRepository,
            keycloakAdminClient,
            triadAccounts,
            auditV2Service,
            new ObjectMapper(),
            mock(PlatformTransactionManager.class),
            executor
        );
    }

    private void users(AdminKeycloakUser... users) {
        lenient().when(userRepository.findAllExcludingUsernames(any(), any())).thenReturn(new PageImpl<>(List.of(users)));
        for (AdminKeycloakUser user : users) {
            lenient().when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        }
    }

    private static AdminKeycloakUser copyOf(AdminKeycloakUser source, String deptCode, String deptName) {
        AdminKeycloakUser copy = snapshotWithId(source.getId(), source.getUsername(), deptCode, deptName);
        copy.setPhone(source.getPhone());
        copy.setEnabled(source.isEnabled());
        return copy;
    }

    private KeycloakUserDTO keycloakUser(String username, String deptCode, String deptName, KeycloakGroupDTO... groups) {
        KeycloakUserDTO dto = new KeycloakUserDTO();
        dto.setId("kc-" + username);
        dto.setUsername(username);
        dto.setEmail(username + "@example.test");
        Map<String, List<String>> attributes = new LinkedHashMap<>();
        attributes.put("dept_code", List.of(deptCode));
        attributes.put("dept_name", List.of(deptName));
        dto.setAttributes(attributes);
        remoteUsers.put(dto.getId(), dto);
        remoteGroups.put(dto.getId(), new ArrayList<>(List.of(groups)));
        return dto;
    }

    private static KeycloakGroupDTO group(String id, String path) {
        KeycloakGroupDTO group = new KeycloakGroupDTO();
        group.setId(id);
        group.setPath(path);
        return group;
    }

    private AdminKeycloakUser snapshot(String username, String deptCode, String deptName) {
        return snapshotWithId(nextUserId++, username, deptCode, deptName);
    }

    private static AdminKeycloakUser snapshotWithId(Long id, String username, String deptCode, String deptName) {
        AdminKeycloakUser user = new AdminKeycloakUser();
        user.setId(id);
        user.setUsername(username);
        user.setKeycloakId("kc-" + username);
        user.setDeptCode(deptCode);
        user.setDeptName(deptName);
        if (deptName != null) {
            user.setGroupPaths(List.of("/院/" + deptName));
        }
        return user;
    }

    private static OrganizationNode org(Long id, String deptCode, String name, String groupId, OrganizationNode parent) {
        OrganizationNode node = new OrganizationNode();
        node.setId(id);
        node.setDeptCode(deptCode);
        node.setName(name);
        node.setKeycloakGroupId(groupId);
        node.setParent(parent);
        return node;
    }
}
