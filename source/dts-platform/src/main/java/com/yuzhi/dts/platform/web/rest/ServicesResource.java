package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.common.audit.AuditStage;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.services.SvcTokenService;
import com.yuzhi.dts.platform.service.services.dto.TokenCreationResultDto;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

/** Internal service tokens only; personal tokens cannot call data APIs any more (Sprint110 F6 D2). */
@RestController
@RequestMapping("/api")
@Transactional
public class ServicesResource {

    private final SvcTokenService tokenService;
    private final AuditService audit;

    public ServicesResource(SvcTokenService tokenService, AuditService audit) {
        this.tokenService = tokenService;
        this.audit = audit;
    }

    public record InternalServiceTokenRequest(String serviceName, Long ttlDays) {}

    @PostMapping("/tokens/internal-service")
    @PreAuthorize("hasAuthority('" + AuthoritiesConstants.OP_ADMIN + "')")
    public ApiResponse<Map<String, Object>> createInternalServiceToken(@RequestBody InternalServiceTokenRequest request) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        String serviceName = request != null ? request.serviceName() : null;
        if (!StringUtils.hasText(serviceName)) {
            return ApiResponses.error("BAD_REQUEST", "serviceName不能为空");
        }
        long ttlDays = request != null && request.ttlDays() != null && request.ttlDays() > 0 ? request.ttlDays() : 90;
        TokenCreationResultDto created = tokenService.createServiceToken(user, serviceName, ttlDays);
        audit.auditAction("SVC_TOKEN_INTERNAL_SERVICE_CREATE", AuditStage.SUCCESS, created.info().id().toString(), null);
        return ApiResponses.ok(Map.of("token", created.plainToken(), "info", created.info()));
    }

    @DeleteMapping("/tokens/internal-service/{id}")
    @PreAuthorize("hasAuthority('" + AuthoritiesConstants.OP_ADMIN + "')")
    public ApiResponse<Boolean> deleteInternalServiceToken(@PathVariable UUID id) {
        tokenService.revokeServiceToken(id);
        audit.auditAction("SVC_TOKEN_INTERNAL_SERVICE_DELETE", AuditStage.SUCCESS, id.toString(), null);
        return ApiResponses.ok(Boolean.TRUE);
    }
}
