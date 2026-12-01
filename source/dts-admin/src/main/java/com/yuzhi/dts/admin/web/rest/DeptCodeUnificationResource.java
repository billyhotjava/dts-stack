package com.yuzhi.dts.admin.web.rest;

import com.yuzhi.dts.admin.security.AuthoritiesConstants;
import com.yuzhi.dts.admin.security.SecurityUtils;
import com.yuzhi.dts.admin.service.audit.AuditActionRequest;
import com.yuzhi.dts.admin.service.audit.AuditOperationKind;
import com.yuzhi.dts.admin.service.audit.AuditResultStatus;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.audit.ButtonCodes;
import com.yuzhi.dts.admin.service.dept.DepartmentCodeException;
import com.yuzhi.dts.admin.service.dept.DeptCodeUnificationService;
import com.yuzhi.dts.admin.service.dept.DeptCodeUnificationService.CompleteResult;
import com.yuzhi.dts.admin.service.dept.DeptCodeUnificationService.MigrateRequest;
import com.yuzhi.dts.admin.service.dept.DeptCodeUnificationService.MigrationResult;
import com.yuzhi.dts.admin.service.dept.DeptCodeUnificationService.RollbackResult;
import com.yuzhi.dts.admin.service.dept.DeptCodeUnificationService.UnificationReport;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import com.yuzhi.dts.admin.web.rest.api.ResultStatus;
import com.yuzhi.dts.common.net.IpAddressUtils;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Administrative endpoints for platform-wide department code unification (V225-F5 / F10 S3).
 */
@RestController
@RequestMapping("/api/admin/dept-code-unification")
@PreAuthorize("hasAuthority('" + AuthoritiesConstants.SYS_ADMIN + "')")
public class DeptCodeUnificationResource {

    public record RollbackRequest(String batchId) {}

    private final DeptCodeUnificationService unificationService;
    private final AuditV2Service auditV2Service;

    public DeptCodeUnificationResource(
        DeptCodeUnificationService unificationService,
        AuditV2Service auditV2Service
    ) {
        this.unificationService = unificationService;
        this.auditV2Service = auditV2Service;
    }

    @GetMapping("/report")
    public ResponseEntity<ApiResponse<UnificationReport>> report() {
        return ResponseEntity.ok(ApiResponse.ok(unificationService.report()));
    }

    @PostMapping("/migrate")
    public ResponseEntity<ApiResponse<MigrationResult>> migrate(
        @RequestBody(required = false) MigrateRequest body,
        HttpServletRequest request
    ) {
        String actor = SecurityUtils.getCurrentAuditableLogin();
        MigrateRequest req = body == null ? new MigrateRequest(true, true, null) : body;
        try {
            MigrationResult result = unificationService.migrate(req, actor);
            recordAudit(
                actor,
                "DEPT_CODE_UNIFICATION_MIGRATE",
                req.isDryRun() ? "预演部门编码统一迁移" : "执行部门编码统一迁移",
                AuditOperationKind.UPDATE,
                AuditResultStatus.SUCCESS,
                Map.of(
                    "batchId", result.batchId(),
                    "dryRun", result.dryRun(),
                    "orgsMigrated", result.orgsMigrated(),
                    "usersMigrated", result.usersMigrated(),
                    "conflictsSkipped", result.conflictsSkipped()
                ),
                request
            );
            return ResponseEntity.ok(ApiResponse.ok(result));
        } catch (DepartmentCodeException ex) {
            recordAudit(
                actor,
                "DEPT_CODE_UNIFICATION_MIGRATE",
                "执行部门编码统一迁移失败",
                AuditOperationKind.UPDATE,
                AuditResultStatus.FAILED,
                Map.of("errorCode", ex.getErrorCode(), "error", ex.getMessage()),
                request
            );
            return ResponseEntity.status(ex.getHttpStatus()).body(ApiResponse.error(ex.getErrorCode() + ": " + ex.getMessage()));
        }
    }

    @PostMapping("/rollback")
    public ResponseEntity<ApiResponse<RollbackResult>> rollback(
        @RequestBody(required = false) RollbackRequest body,
        HttpServletRequest request
    ) {
        String actor = SecurityUtils.getCurrentAuditableLogin();
        String batchId = body == null ? null : body.batchId();
        try {
            RollbackResult result = unificationService.rollback(batchId, actor);
            recordAudit(
                actor,
                "DEPT_CODE_UNIFICATION_ROLLBACK",
                "按行回退部门编码迁移批次: " + result.batchId(),
                AuditOperationKind.UPDATE,
                AuditResultStatus.SUCCESS,
                Map.of(
                    "batchId", result.batchId(),
                    "rolledBackCount", result.rolledBackCount(),
                    "skippedModifiedCount", result.skippedModifiedCount(),
                    "conflictCount", result.conflictCount()
                ),
                request
            );
            return ResponseEntity.ok(ApiResponse.ok(result));
        } catch (DepartmentCodeException ex) {
            recordAudit(
                actor,
                "DEPT_CODE_UNIFICATION_ROLLBACK",
                "按行回退部门编码迁移失败",
                AuditOperationKind.UPDATE,
                AuditResultStatus.FAILED,
                Map.of("batchId", String.valueOf(batchId), "errorCode", ex.getErrorCode(), "error", ex.getMessage()),
                request
            );
            return ResponseEntity.status(ex.getHttpStatus()).body(ApiResponse.error(ex.getErrorCode() + ": " + ex.getMessage()));
        }
    }

    @PostMapping("/complete")
    public ResponseEntity<ApiResponse<Object>> complete(HttpServletRequest request) {
        String actor = SecurityUtils.getCurrentAuditableLogin();
        try {
            CompleteResult result = unificationService.complete(actor);
            recordAudit(
                actor,
                "DEPT_CODE_UNIFICATION_COMPLETE",
                "确认全平台部门编码统一完成 (COMPLETE)",
                AuditOperationKind.UPDATE,
                AuditResultStatus.SUCCESS,
                Map.of("unificationMode", result.unificationMode(), "remainingConflicts", 0),
                request
            );
            return ResponseEntity.ok(ApiResponse.ok(result));
        } catch (DepartmentCodeException ex) {
            UnificationReport current = unificationService.report();
            int remaining = current.summary().blockingConflicts() + current.summary().convertibleLegacyUserDepts();
            Map<String, Object> conflictPayload = new LinkedHashMap<>();
            conflictPayload.put("errorCode", ex.getErrorCode());
            conflictPayload.put("remainingConflicts", remaining);
            conflictPayload.put("summary", current.summary());
            recordAudit(
                actor,
                "DEPT_CODE_UNIFICATION_COMPLETE",
                "部门编码统一完成校验未通过（存在未解决冲突）",
                AuditOperationKind.UPDATE,
                AuditResultStatus.FAILED,
                Map.of("errorCode", ex.getErrorCode(), "remainingConflicts", remaining),
                request
            );
            return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(new ApiResponse<>(ResultStatus.ERROR, ex.getErrorCode() + ": " + ex.getMessage(), conflictPayload));
        }
    }

    private void recordAudit(
        String actor,
        String opCode,
        String summary,
        AuditOperationKind kind,
        AuditResultStatus status,
        Map<String, Object> detail,
        HttpServletRequest request
    ) {
        if (auditV2Service == null) {
            return;
        }
        try {
            AuditActionRequest.Builder builder = AuditActionRequest
                .builder(actor, ButtonCodes.ORG_USER_DEPT_REPAIR)
                .operationOverride(opCode, summary, kind)
                .moduleOverride("system-admin", "系统管理")
                .summary(summary)
                .result(status)
                .detail("unification", detail)
                .allowEmptyTargets();
            if (request != null) {
                builder
                    .client(IpAddressUtils.resolveClientIp(request::getHeader, request.getRemoteAddr()), request.getHeader("User-Agent"))
                    .request(request.getRequestURI(), request.getMethod());
            }
            auditV2Service.record(builder.build());
        } catch (RuntimeException ignored) {}
    }
}
