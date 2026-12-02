package com.yuzhi.dts.admin.service.dept;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.AdminDeptMigrationRowLog;
import com.yuzhi.dts.admin.domain.AdminDeptUnificationState;
import com.yuzhi.dts.admin.domain.AdminKeycloakUser;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminDeptMigrationRowLogRepository;
import com.yuzhi.dts.admin.repository.AdminDeptUnificationStateRepository;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * Unit tests for S3 {@link DeptCodeUnificationService} covering F4-TC12~TC17, TC22.
 */
class DeptCodeUnificationServiceTest {

    @Test
    @DisplayName("F4-TC12: 只读盘点识别缺码组织、大小写重复编码、ID 与编码重号、待转旧 ID、未知部门与院停用 DTS 启用账号且零写入")
    void reportIdentifiesAllConflictCategoriesWithoutMutatingRows() {
        OrganizationRepository orgRepo = mock(OrganizationRepository.class);
        AdminKeycloakUserRepository userRepo = mock(AdminKeycloakUserRepository.class);
        AdminDeptUnificationStateRepository stateRepo = mock(AdminDeptUnificationStateRepository.class);
        AdminDeptMigrationRowLogRepository logRepo = mock(AdminDeptMigrationRowLogRepository.class);

        OrganizationNode orgCanonical = org(10L, "D01", "研发一部", "1");
        OrganizationNode orgDupCase = org(11L, "d01", "研发一部重名", "1");
        OrganizationNode orgMissing = org(12L, null, "临时本地组", "1");
        OrganizationNode orgIdOwner = org(20L, "D02", "财务部", "1");
        OrganizationNode orgCollisionCode = org(30L, "20", "二十所", "1");
        OrganizationNode orgClean = org(40L, "D04", "规划部", "1");

        AdminKeycloakUser userLegacy = user(1L, "u-legacy", "40", "规划部", true, 1);
        AdminKeycloakUser userCollision = user(2L, "u-collide", "20", "模糊", true, 1);
        AdminKeycloakUser userUnknown = user(3L, "u-unknown", "NO_SUCH", "未知", true, 1);
        AdminKeycloakUser userMdmDisabled = user(4L, "u-rehire", "D04", "规划部", true, 0);
        AdminKeycloakUser userDupName1 = user(5L, "sameUser", "D04", "规划部", true, 1);
        AdminKeycloakUser userDupName2 = user(6L, "SAMEUSER", "D04", "规划部", true, 1);

        when(orgRepo.findAll()).thenReturn(List.of(orgCanonical, orgDupCase, orgMissing, orgIdOwner, orgCollisionCode, orgClean));
        when(userRepo.findAll()).thenReturn(List.of(userLegacy, userCollision, userUnknown, userMdmDisabled, userDupName1, userDupName2));
        when(stateRepo.findById(AdminDeptUnificationState.SINGLETON_ID)).thenReturn(Optional.empty());

        DeptCodeUnificationService service = new DeptCodeUnificationService(orgRepo, userRepo, stateRepo, logRepo, new ObjectMapper());

        var report = service.report();
        assertThat(report.unificationMode()).isEqualTo(DepartmentCodePolicy.MODE_COMPAT);
        assertThat(report.summary().totalOrganizations()).isEqualTo(6);
        assertThat(report.summary().totalUsers()).isEqualTo(6);
        assertThat(report.summary().missingOrgDeptCodes()).isEqualTo(1);
        assertThat(report.summary().duplicateOrgDeptCodes()).isEqualTo(2);
        assertThat(report.summary().numericIdCollisions()).isEqualTo(2); // org 30 + user 2
        assertThat(report.summary().convertibleLegacyUserDepts()).isEqualTo(1); // user 1 ("40" -> "D04")
        assertThat(report.summary().unknownUserDepts()).isEqualTo(1);
        assertThat(report.summary().localUsernameConflicts()).isEqualTo(2);
        assertThat(report.summary().mdmDisabledDtsEnabledUsers()).isEqualTo(1);
        assertThat(report.summary().blockingConflicts()).isGreaterThan(0);

        // Strictly read-only: zero saves anywhere
        verify(orgRepo, never()).save(any());
        verify(userRepo, never()).save(any());
        verify(stateRepo, never()).save(any());
        verify(logRepo, never()).save(any());
    }

    @Test
    @DisplayName("F4-TC14/TC17: dryRun 不落库；正式迁移按行记日志且幂等；按行原子回退跳过业务修改过的整行")
    void migrateIsIdempotentAndRollbackSkipsEntireRowIfAnyMigratedFieldWasEdited() {
        OrganizationRepository orgRepo = mock(OrganizationRepository.class);
        AdminKeycloakUserRepository userRepo = mock(AdminKeycloakUserRepository.class);
        AdminDeptUnificationStateRepository stateRepo = mock(AdminDeptUnificationStateRepository.class);
        AdminDeptMigrationRowLogRepository logRepo = mock(AdminDeptMigrationRowLogRepository.class);

        OrganizationNode finance = org(40L, "D04", "规划部", "1");
        AdminKeycloakUser uUntouched = user(1L, "alice", "40", "旧名A", true, 1);
        AdminKeycloakUser uEditedAfter = user(2L, "bob", "40", "旧名B", true, 1);

        List<AdminDeptMigrationRowLog> storedLogs = new ArrayList<>();
        AdminDeptUnificationState state = new AdminDeptUnificationState();
        when(orgRepo.findAll()).thenReturn(List.of(finance));
        when(userRepo.findAll()).thenReturn(List.of(uUntouched, uEditedAfter));
        when(userRepo.findById(1L)).thenReturn(Optional.of(uUntouched));
        when(userRepo.findById(2L)).thenReturn(Optional.of(uEditedAfter));
        when(stateRepo.findById(AdminDeptUnificationState.SINGLETON_ID)).thenReturn(Optional.of(state));
        when(stateRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(logRepo.save(any())).thenAnswer(inv -> {
            AdminDeptMigrationRowLog row = inv.getArgument(0);
            if (row.getId() == null) {
                row.setId((long) (storedLogs.size() + 1));
                storedLogs.add(row);
            }
            return row;
        });
        when(logRepo.findByBatchIdOrderByIdDesc("batch-1")).thenAnswer(inv -> {
            List<AdminDeptMigrationRowLog> reversed = new ArrayList<>(storedLogs);
            java.util.Collections.reverse(reversed);
            return reversed;
        });

        DeptCodeUnificationService service = new DeptCodeUnificationService(orgRepo, userRepo, stateRepo, logRepo, new ObjectMapper());

        // Dry run must NOT touch repository saves, logs, or managed JPA entity fields
        var dryResult = service.migrate(new DeptCodeUnificationService.MigrateRequest(true, true, "batch-dry"), "sysadmin");
        assertThat(dryResult.dryRun()).isTrue();
        assertThat(dryResult.usersMigrated()).isEqualTo(2);
        verify(userRepo, never()).save(any());
        verify(orgRepo, never()).save(any());
        verify(stateRepo, never()).save(any());
        assertThat(storedLogs).isEmpty();
        assertThat(uUntouched.getDeptCode()).isEqualTo("40");
        assertThat(uUntouched.getDeptName()).isEqualTo("旧名A");
        assertThat(uEditedAfter.getDeptCode()).isEqualTo("40");
        assertThat(uEditedAfter.getDeptName()).isEqualTo("旧名B");

        // Real migrate
        var applied = service.migrate(new DeptCodeUnificationService.MigrateRequest(false, true, "batch-1"), "sysadmin");
        assertThat(applied.usersMigrated()).isEqualTo(2);
        assertThat(uUntouched.getDeptCode()).isEqualTo("D04");
        assertThat(uUntouched.getDeptName()).isEqualTo("规划部");
        assertThat(uEditedAfter.getDeptCode()).isEqualTo("D04");
        assertThat(uEditedAfter.getDeptName()).isEqualTo("规划部");

        // Idempotent re-run mutates 0 rows
        var rerun = service.migrate(new DeptCodeUnificationService.MigrateRequest(false, true, "batch-2"), "sysadmin");
        assertThat(rerun.usersMigrated()).isZero();
        assertThat(rerun.orgsMigrated()).isZero();

        // Business edits ONLY dept_name on bob (leaving dept_code == D04) -> rollback MUST skip bob's ENTIRE row!
        uEditedAfter.setDeptName("业务改名后的部门");

        var rollback = service.rollback("batch-1", "sysadmin");
        assertThat(rollback.rolledBackCount()).isEqualTo(1);
        assertThat(rollback.skippedModifiedCount()).isEqualTo(1);
        // Untouched row alice is restored completely
        assertThat(uUntouched.getDeptCode()).isEqualTo("40");
        assertThat(uUntouched.getDeptName()).isEqualTo("旧名A");
        // Edited row bob is untouched as a whole (neither dept_code nor dept_name rolled back!)
        assertThat(uEditedAfter.getDeptCode()).isEqualTo("D04");
        assertThat(uEditedAfter.getDeptName()).isEqualTo("业务改名后的部门");
    }

    @Test
    @DisplayName("F4-TC16: 存在未解决冲突时 complete 返回 409 阻断；清零后成功置为 COMPLETE")
    void completeBlockedWhenConflictsExistAndSucceedsWhenClean() {
        OrganizationRepository orgRepo = mock(OrganizationRepository.class);
        AdminKeycloakUserRepository userRepo = mock(AdminKeycloakUserRepository.class);
        AdminDeptUnificationStateRepository stateRepo = mock(AdminDeptUnificationStateRepository.class);
        AdminDeptMigrationRowLogRepository logRepo = mock(AdminDeptMigrationRowLogRepository.class);

        OrganizationNode orgClean = org(40L, "D04", "规划部", "1");
        AdminKeycloakUser userUnknown = user(1L, "alice", "BAD_CODE", "坏部门", true, 1);
        AdminDeptUnificationState state = new AdminDeptUnificationState();

        when(orgRepo.findAll()).thenReturn(List.of(orgClean));
        when(userRepo.findAll()).thenReturn(List.of(userUnknown));
        when(stateRepo.findById(AdminDeptUnificationState.SINGLETON_ID)).thenReturn(Optional.of(state));
        when(stateRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        DeptCodeUnificationService service = new DeptCodeUnificationService(orgRepo, userRepo, stateRepo, logRepo, new ObjectMapper());

        assertThatThrownBy(() -> service.complete("sysadmin"))
            .isInstanceOf(DepartmentCodeException.class)
            .satisfies(ex -> {
                DepartmentCodeException dce = (DepartmentCodeException) ex;
                assertThat(dce.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(dce.getErrorCode()).isEqualTo("DEPT_UNIFICATION_BLOCKED");
            });
        assertThat(state.getUnificationMode()).isEqualTo(DepartmentCodePolicy.MODE_COMPAT);

        // Fix user dept to canonical code -> complete succeeds
        userUnknown.setDeptCode("D04");
        var completed = service.complete("sysadmin");
        assertThat(completed.unificationMode()).isEqualTo(DepartmentCodePolicy.MODE_COMPLETE);
        assertThat(completed.remainingConflicts()).isZero();
        assertThat(state.getUnificationMode()).isEqualTo(DepartmentCodePolicy.MODE_COMPLETE);
    }

    private static OrganizationNode org(Long id, String deptCode, String name, String status) {
        OrganizationNode node = new OrganizationNode();
        node.setId(id);
        node.setDeptCode(deptCode);
        node.setName(name);
        node.setStatus(status);
        return node;
    }

    private static AdminKeycloakUser user(Long id, String username, String deptCode, String deptName, boolean enabled, int mdmEnabled) {
        AdminKeycloakUser u = new AdminKeycloakUser();
        u.setId(id);
        u.setKeycloakId("kc-" + id);
        u.setUsername(username);
        u.setDeptCode(deptCode);
        u.setDeptName(deptName);
        u.setEnabled(enabled);
        u.setMdmEnabled(mdmEnabled);
        return u;
    }
}
