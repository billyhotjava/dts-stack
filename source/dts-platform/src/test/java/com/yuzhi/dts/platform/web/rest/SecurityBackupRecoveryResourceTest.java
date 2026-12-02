package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.security.backup.SecurityBackupService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

class SecurityBackupRecoveryResourceTest {

    private SecurityBackupService backupService;
    private AuditService auditService;
    private SecurityBackupRecoveryResource resource;

    @BeforeEach
    void setUp() {
        backupService = mock(SecurityBackupService.class);
        auditService = mock(AuditService.class);
        resource = new SecurityBackupRecoveryResource(backupService, auditService);
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "opadmin",
                "n/a",
                List.of(new SimpleGrantedAuthority(AuthoritiesConstants.OP_ADMIN))
            )
        );
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @SuppressWarnings("unchecked")
    void restoreRunSupportsIsolatedModeAndTargetSchemaAndAuditsBoth() {
        UUID runId = UUID.randomUUID();
        Map<String, Object> serviceResult = new LinkedHashMap<>();
        serviceResult.put("verified", Boolean.TRUE);
        serviceResult.put("restored", Boolean.TRUE);
        serviceResult.put("restoreMode", "ISOLATED_RESTORE");
        serviceResult.put("isolatedSchema", "dts_restore_custom_01");
        serviceResult.put("replayedTables", 3);
        serviceResult.put("replayedRows", 120L);
        serviceResult.put("deletedRowsReplayed", 4L);
        serviceResult.put("restoredRows", 116L);
        serviceResult.put("checksum", "abc123");
        serviceResult.put("chainDepth", 2);
        serviceResult.put("drillId", "drill-1");
        when(backupService.restoreRun(runId, false, "opadmin", "dts_restore_custom_01")).thenReturn(serviceResult);

        ApiResponse<Map<String, Object>> response = resource.restoreRun(
            runId,
            Map.of("mode", "ISOLATED_RESTORE", "targetSchema", "  dts_restore_custom_01  ")
        );

        assertThat(response.getData()).containsEntry("restoreMode", "ISOLATED_RESTORE");
        assertThat(response.getData()).containsEntry("isolatedSchema", "dts_restore_custom_01");
        verify(backupService).restoreRun(runId, false, "opadmin", "dts_restore_custom_01");

        ArgumentCaptor<Map<String, Object>> auditCaptor = ArgumentCaptor.forClass(Map.class);
        verify(auditService).auditAction(
            eq("SECURITY_BACKUP_RUN_RESTORE"),
            eq(AuditStage.SUCCESS),
            eq(runId.toString()),
            auditCaptor.capture()
        );
        Map<String, Object> auditPayload = auditCaptor.getValue();
        assertThat(auditPayload).containsEntry("dryRun", false);
        assertThat(auditPayload).containsEntry("restoreMode", "ISOLATED_RESTORE");
        assertThat(auditPayload).containsEntry("isolatedSchema", "dts_restore_custom_01");
    }

    @Test
    @SuppressWarnings("unchecked")
    void restoreRunDefaultsToVerifyOnlyWhenBodyOmittedAndHonorsDryRunForBackwardCompatibility() {
        UUID runId = UUID.randomUUID();
        Map<String, Object> verifyResult = Map.of(
            "verified",
            Boolean.TRUE,
            "restoreMode",
            "VERIFY_ONLY",
            "checksum",
            "sha-1",
            "chainDepth",
            1
        );
        when(backupService.restoreRun(runId, true, "opadmin", null)).thenReturn(verifyResult);

        resource.restoreRun(runId, null);

        verify(backupService).restoreRun(runId, true, "opadmin", null);
        ArgumentCaptor<Map<String, Object>> auditCaptor = ArgumentCaptor.forClass(Map.class);
        verify(auditService).auditAction(
            eq("SECURITY_BACKUP_RUN_RESTORE"),
            eq(AuditStage.SUCCESS),
            eq(runId.toString()),
            auditCaptor.capture()
        );
        assertThat(auditCaptor.getValue()).containsEntry("dryRun", true);
        assertThat(auditCaptor.getValue()).containsEntry("restoreMode", "VERIFY_ONLY");
    }

    @Test
    void restoreRunBackwardCompatibleDryRunFalseDelegatesWithTargetSchema() {
        UUID runId = UUID.randomUUID();
        when(backupService.restoreRun(runId, false, "opadmin", "dts_restore_legacy"))
            .thenReturn(Map.of("verified", Boolean.TRUE, "restoreMode", "ISOLATED_RESTORE", "isolatedSchema", "dts_restore_legacy"));

        resource.restoreRun(runId, Map.of("dryRun", false, "targetSchema", "dts_restore_legacy"));

        verify(backupService).restoreRun(runId, false, "opadmin", "dts_restore_legacy");
    }

    @Test
    void restoreRunRejectsUnsupportedModeAndInvalidTargetSchemaWith400() {
        UUID runId = UUID.randomUUID();

        assertThatThrownBy(() -> resource.restoreRun(runId, Map.of("mode", "OVERWRITE_PROD")))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

        when(backupService.restoreRun(eq(runId), eq(false), any(), eq("public")))
            .thenThrow(new IllegalArgumentException("禁止将隔离恢复目标 Schema 指向生产默认 Schema"));

        assertThatThrownBy(() -> resource.restoreRun(runId, Map.of("mode", "ISOLATED_RESTORE", "targetSchema", "public")))
            .isInstanceOf(ResponseStatusException.class)
            .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
