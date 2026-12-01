package com.yuzhi.dts.platform.web.rest.internal;

import com.yuzhi.dts.platform.domain.security.SecurityBackupRun;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.service.security.backup.SecurityBackupService;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Internal backup callback endpoint invoked by bin/dts-backup --callback-url (v2.2.5 S6/T03-T04).
 */
@RestController
@RequestMapping("/api/internal/security/backups")
@PreAuthorize(
    "hasAnyAuthority('" +
    AuthoritiesConstants.SERVICE_INTERNAL +
    "','" +
    AuthoritiesConstants.ADMIN +
    "','" +
    AuthoritiesConstants.OP_ADMIN +
    "')"
)
public class SecurityBackupInternalResource {

    private final SecurityBackupService backupService;

    public SecurityBackupInternalResource(SecurityBackupService backupService) {
        this.backupService = backupService;
    }

    @PostMapping("/plans/{planId}/runs")
    public ApiResponse<SecurityBackupRun> callbackRecordRun(
        @PathVariable UUID planId,
        @RequestBody(required = false) Map<String, Object> body
    ) {
        try {
            return ApiResponses.ok(backupService.recordRun(planId, body));
        } catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage());
        }
    }
}
