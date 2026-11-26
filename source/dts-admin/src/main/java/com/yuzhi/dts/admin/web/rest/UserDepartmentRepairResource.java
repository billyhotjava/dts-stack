package com.yuzhi.dts.admin.web.rest;

import com.yuzhi.dts.admin.security.AuthoritiesConstants;
import com.yuzhi.dts.admin.security.SecurityUtils;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.AuditContext;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.Mode;
import com.yuzhi.dts.admin.service.user.UserDepartmentRepairService.RunView;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import com.yuzhi.dts.common.net.IpAddressUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 部门管理中的“人员部门检查与修复”：系统管理员直接执行，不走审批；修复只对齐已审批的部门，不改变归属。
 */
@RestController
@RequestMapping("/api/admin/orgs/user-departments")
@PreAuthorize("hasAuthority('" + AuthoritiesConstants.SYS_ADMIN + "')")
public class UserDepartmentRepairResource {

    private final UserDepartmentRepairService repairService;

    public UserDepartmentRepairResource(UserDepartmentRepairService repairService) {
        this.repairService = repairService;
    }

    @GetMapping("/run")
    public ResponseEntity<ApiResponse<RunView>> latest() {
        return ResponseEntity.ok(ApiResponse.ok(repairService.latest().orElse(null)));
    }

    @PostMapping("/check")
    public ResponseEntity<ApiResponse<RunView>> check(HttpServletRequest request) {
        return start(request, null);
    }

    public record RepairRequest(@NotBlank String checkRunId) {}

    @PostMapping("/repair")
    public ResponseEntity<ApiResponse<RunView>> repair(@Valid @RequestBody RepairRequest body, HttpServletRequest request) {
        return start(request, body.checkRunId());
    }

    private ResponseEntity<ApiResponse<RunView>> start(HttpServletRequest request, String checkRunId) {
        AuditContext audit = new AuditContext(
            SecurityUtils.getCurrentAuditableLogin(),
            SecurityUtils.getCurrentUserAuthorities(),
            IpAddressUtils.resolveClientIp(request::getHeader, request.getRemoteAddr()),
            request.getHeader("User-Agent"),
            request.getRequestURI(),
            request.getMethod()
        );
        try {
            RunView run = checkRunId == null ? repairService.start(Mode.CHECK, audit) : repairService.startRepair(checkRunId, audit);
            return ResponseEntity.accepted().body(ApiResponse.ok(run));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResponse.error(ex.getMessage()));
        }
    }
}
