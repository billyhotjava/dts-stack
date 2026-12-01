package com.yuzhi.dts.analytics.web.rest;

import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.ApplyRequest;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.ApplyResponse;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.BatchSummary;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.PreviewRequest;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.PreviewResponse;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.RollbackRequest;
import com.yuzhi.dts.analytics.service.ScreenDeptBindingMigrationService.RollbackResponse;
import com.yuzhi.dts.analytics.web.support.MetabaseAuth;
import com.yuzhi.dts.analytics.web.support.RequestContext;
import com.yuzhi.dts.analytics.web.support.RequestContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Admin/governance REST endpoints for legacy published screen department-binding migration (V225-F3 / F5/S4/T03).
 */
@RestController
@RequestMapping({
    "/api/analytics/screens/dept-binding-migration",
    "/api/screens/dept-binding-migration"
})
public class ScreenDeptBindingMigrationResource {

    static final Set<String> MIGRATION_ADMIN_ROLES = Set.of(
        "ROLE_ADMIN",
        "ROLE_OP_ADMIN",
        "ROLE_INST_DATA_OWNER",
        "ROLE_INST_LEADER",
        "ROLE_GOV_ADMIN",
        "ROLE_ANALYTICS_ADMIN"
    );

    private final AnalyticsSessionService sessionService;
    private final ScreenDeptBindingMigrationService migrationService;

    public ScreenDeptBindingMigrationResource(
        AnalyticsSessionService sessionService,
        ScreenDeptBindingMigrationService migrationService
    ) {
        this.sessionService = sessionService;
        this.migrationService = migrationService;
    }

    @PostMapping(path = "/preview", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> preview(
        @RequestBody(required = false) PreviewRequest request,
        HttpServletRequest httpRequest
    ) {
        AuthCheck auth = requireMigrationAdmin(httpRequest);
        if (auth.error() != null) {
            return auth.error();
        }
        PreviewResponse response = migrationService.preview(request);
        return ResponseEntity.ok(response);
    }

    @PostMapping(path = "/apply", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> apply(
        @RequestBody(required = false) ApplyRequest request,
        HttpServletRequest httpRequest
    ) {
        AuthCheck auth = requireMigrationAdmin(httpRequest);
        if (auth.error() != null) {
            return auth.error();
        }
        try {
            ApplyResponse response = migrationService.apply(request, auth.actor().getId(), requestId(httpRequest));
            if (response.abortedDueToConflict()) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(response);
            }
            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping(path = "/rollback", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> rollback(
        @RequestBody(required = false) RollbackRequest request,
        HttpServletRequest httpRequest
    ) {
        AuthCheck auth = requireMigrationAdmin(httpRequest);
        if (auth.error() != null) {
            return auth.error();
        }
        try {
            Optional<RollbackResponse> result = migrationService.rollback(request, auth.actor().getId(), requestId(httpRequest));
            if (result.isEmpty()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Migration batch not found"));
            }
            return ResponseEntity.ok(result.orElseThrow());
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping(path = "/batches/{batchId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> getBatch(@PathVariable("batchId") String batchId, HttpServletRequest httpRequest) {
        AuthCheck auth = requireMigrationAdmin(httpRequest);
        if (auth.error() != null) {
            return auth.error();
        }
        Optional<BatchSummary> summary = migrationService.getBatch(batchId);
        if (summary.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(summary.orElseThrow());
    }

    private AuthCheck requireMigrationAdmin(HttpServletRequest request) {
        Optional<AnalyticsUser> userOpt = MetabaseAuth.currentUser(sessionService, request);
        if (userOpt.isEmpty()) {
            return new AuthCheck(
                null,
                ResponseEntity.status(HttpStatus.UNAUTHORIZED).contentType(MediaType.TEXT_PLAIN).body("Unauthenticated")
            );
        }
        AnalyticsUser actor = userOpt.orElseThrow();
        if (actor.isSuperuser() || hasMigrationAdminRole(request)) {
            return new AuthCheck(actor, null);
        }
        return new AuthCheck(
            null,
            ResponseEntity.status(HttpStatus.FORBIDDEN)
                .contentType(MediaType.TEXT_PLAIN)
                .body("You don't have permissions to do that.")
        );
    }

    private boolean hasMigrationAdminRole(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String rolesHeader = request.getHeader("X-DTS-Roles");
        if (rolesHeader == null || rolesHeader.isBlank()) {
            return false;
        }
        for (String role : rolesHeader.split(",")) {
            String trimmed = role.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String normalized = trimmed.startsWith("ROLE_") ? trimmed : "ROLE_" + trimmed;
            if (MIGRATION_ADMIN_ROLES.contains(normalized)) {
                return true;
            }
        }
        return false;
    }

    private String requestId(HttpServletRequest request) {
        RequestContext ctx = RequestContextHolder.current();
        if (ctx != null && ctx.requestId() != null && !ctx.requestId().isBlank()) {
            return ctx.requestId();
        }
        return request == null ? null : request.getHeader("X-Request-Id");
    }

    private record AuthCheck(AnalyticsUser actor, ResponseEntity<?> error) {}
}
