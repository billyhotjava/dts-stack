package com.yuzhi.dts.analytics.web.rest;

import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.ProjectCockpitService;
import com.yuzhi.dts.analytics.service.ProjectCockpitSettingsService;
import com.yuzhi.dts.analytics.service.ScreenOwnershipService;
import com.yuzhi.dts.analytics.service.ScreenPermissionService;
import com.yuzhi.dts.analytics.web.support.MetabaseAuth;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/project-cockpit")
@Transactional
public class ProjectCockpitResource {

    private static final Set<String> INSTITUTE_SCOPE_ROLES = Set.of(
            "ROLE_ADMIN",
            "ROLE_OP_ADMIN",
            "ROLE_INST_LEADER",
            "ROLE_INST_DATA_OWNER");

    private final AnalyticsSessionService sessionService;
    private final ProjectCockpitService projectCockpitService;
    private final ProjectCockpitSettingsService projectCockpitSettingsService;
    private final AnalyticsScreenRepository screenRepository;
    private final ScreenPermissionService screenPermissionService;
    private final ScreenOwnershipService screenOwnershipService;

    public ProjectCockpitResource(
            AnalyticsSessionService sessionService,
            ProjectCockpitService projectCockpitService,
            ProjectCockpitSettingsService projectCockpitSettingsService) {
        this(sessionService, projectCockpitService, projectCockpitSettingsService, null, null, null);
    }

    @Autowired
    public ProjectCockpitResource(
            AnalyticsSessionService sessionService,
            ProjectCockpitService projectCockpitService,
            ProjectCockpitSettingsService projectCockpitSettingsService,
            @Nullable AnalyticsScreenRepository screenRepository,
            @Nullable ScreenPermissionService screenPermissionService,
            @Nullable ScreenOwnershipService screenOwnershipService) {
        this.sessionService = sessionService;
        this.projectCockpitService = projectCockpitService;
        this.projectCockpitSettingsService = projectCockpitSettingsService;
        this.screenRepository = screenRepository;
        this.screenPermissionService = screenPermissionService;
        this.screenOwnershipService = screenOwnershipService;
    }

    @GetMapping(path = "/summary", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> summary(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.summary(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/trends", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> trends(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.trends(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/execution", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> execution(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.execution(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/risk-attribution", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> riskAttribution(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.riskAttribution(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/major-project-tree", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> majorProjectTree(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.majorProjectTree(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/data-support", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> dataSupport(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.dataSupport(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/screen/metrics-overview", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> screenMetricsOverview(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.screenMetricsOverview(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/screen/metrics-compare", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> screenMetricsCompare(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.screenMetricsCompare(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/screen/header", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> screenHeader(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.screenHeader(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/screen/overview", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> screenOverview(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.screenOverview(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/screen/execution", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> screenExecution(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.screenExecution(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/screen/risk", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> screenRisk(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.screenRisk(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/screen/tree", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> screenTree(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, null);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.screenTree(filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access)));
    }

    @GetMapping(path = "/drill/{target}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> drillDetail(
            @PathVariable("target") String target,
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            @RequestParam(value = "dept", required = false) String extraDept,
            @RequestParam(value = "reason", required = false) String extraReason,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveViewerScopeAccess(request, deptId, extraDept);
        if (access.errorResponse() != null) return access.errorResponse();
        return ResponseEntity.ok(projectCockpitService.drillDetail(
                target,
                filters(majorProjectId, dateFrom, dateTo, deptId, riskLevel, access),
                extraDept,
                extraReason));
    }

    @GetMapping(path = "/settings", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> settings(HttpServletRequest request) {
        Optional<AnalyticsUser> user = currentUser(request);
        if (user.isEmpty()) {
            return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthorized");
        }
        return ResponseEntity.ok(buildSettingsPayload(user.get()));
    }

    @PutMapping(path = "/settings", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateSettings(@RequestBody ProjectCockpitPeriodPayload payload, HttpServletRequest request) {
        Optional<AnalyticsUser> user = currentUser(request);
        if (user.isEmpty()) {
            return ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthorized");
        }
        if (!user.get().isSuperuser()) {
            return ResponseEntity.status(403).contentType(MediaType.TEXT_PLAIN).body("You don't have permissions to do that.");
        }
        try {
            projectCockpitSettingsService.savePublishedPeriod(
                    parseDate(payload.periodStart()),
                    parseDate(payload.periodEnd()),
                    user.get().getEmail());
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException exception) {
            return ResponseEntity.badRequest().contentType(MediaType.TEXT_PLAIN).body(exception.getMessage());
        }
    }

    private CockpitScopeAccess resolveViewerScopeAccess(
            HttpServletRequest request,
            String requestedDeptId,
            String extraDept) {
        Optional<AnalyticsUser> userOpt = currentUser(request);
        if (userOpt.isEmpty()) {
            return new CockpitScopeAccess(
                    ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Unauthorized"),
                    null,
                    Set.of());
        }
        AnalyticsUser user = userOpt.orElseThrow();
        PlatformContext ctx = PlatformContext.from(request);

        String screenIdParam = request == null ? null : blankToNull(request.getParameter("screenId"));
        if (screenIdParam != null && screenRepository != null && screenPermissionService != null) {
            try {
                long screenId = Long.parseLong(screenIdParam);
                AnalyticsScreen screen = screenRepository.findById(screenId).orElse(null);
                if (screen == null || screen.isArchived()) {
                    return new CockpitScopeAccess(ResponseEntity.notFound().build(), null, Set.of());
                }
                ScreenPermissionService.PermissionSnapshot snap = screenPermissionService.snapshot(screen, user, ctx);
                if (!snap.canRead()) {
                    return new CockpitScopeAccess(
                            ResponseEntity.status(403).contentType(MediaType.TEXT_PLAIN).body("Forbidden"),
                            null,
                            Set.of());
                }
                if (screenOwnershipService != null) {
                    ScreenOwnershipService.ScreenDataScope scope =
                            screenOwnershipService.resolveScreenDataScope(screen, user, ctx, snap.canRead());
                    if (scope.authContextStale()) {
                        return new CockpitScopeAccess(
                                ResponseEntity.status(401).contentType(MediaType.TEXT_PLAIN).body("Auth context stale"),
                                null,
                                Set.of());
                    }
                    if (!scope.screenReadAllowed() || "NONE".equalsIgnoreCase(scope.scope())) {
                        return new CockpitScopeAccess(
                                ResponseEntity.status(403).contentType(MediaType.TEXT_PLAIN).body("Forbidden"),
                                null,
                                Set.of());
                    }
                    Set<String> allowed = scope.matchingTokensForColumn(false);
                    if ("DEPTS".equalsIgnoreCase(scope.scope())) {
                        if (!isRequestedDeptAllowed(requestedDeptId, allowed) || !isRequestedDeptAllowed(extraDept, allowed)) {
                            return new CockpitScopeAccess(
                                    ResponseEntity.status(403).contentType(MediaType.TEXT_PLAIN).body("Forbidden"),
                                    null,
                                    Set.of());
                        }
                    }
                    return new CockpitScopeAccess(null, scope.scope(), allowed);
                }
            } catch (NumberFormatException ignored) {
                return new CockpitScopeAccess(
                        ResponseEntity.badRequest().contentType(MediaType.TEXT_PLAIN).body("Invalid screenId"),
                        null,
                        Set.of());
            }
        }

        if (user.isSuperuser() || hasInstituteRole(ctx.rolesList())) {
            return new CockpitScopeAccess(null, "ALL", Set.of());
        }
        String dept = blankToNull(ctx.dept());
        if (dept != null) {
            Set<String> allowed = Set.of(dept);
            if (!isRequestedDeptAllowed(requestedDeptId, allowed) || !isRequestedDeptAllowed(extraDept, allowed)) {
                return new CockpitScopeAccess(
                        ResponseEntity.status(403).contentType(MediaType.TEXT_PLAIN).body("Forbidden"),
                        null,
                        Set.of());
            }
            return new CockpitScopeAccess(null, "DEPTS", allowed);
        }
        if (ctx.rolesList().isEmpty()) {
            // Local session without ForwardAuth headers (e.g. integration tests)
            return new CockpitScopeAccess(null, "ALL", Set.of());
        }
        return new CockpitScopeAccess(
                ResponseEntity.status(403).contentType(MediaType.TEXT_PLAIN).body("Missing department scope"),
                null,
                Set.of());
    }

    private static boolean hasInstituteRole(List<String> roles) {
        if (roles == null) {
            return false;
        }
        for (String role : roles) {
            if (role == null || role.isBlank()) {
                continue;
            }
            String normalized = role.trim().toUpperCase(Locale.ROOT);
            if (!normalized.startsWith("ROLE_")) {
                normalized = "ROLE_" + normalized;
            }
            if (INSTITUTE_SCOPE_ROLES.contains(normalized)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isRequestedDeptAllowed(String requested, Set<String> allowed) {
        if (requested == null || requested.isBlank()) {
            return true;
        }
        String trimmed = requested.trim();
        for (String candidate : allowed) {
            if (candidate != null && candidate.trim().equalsIgnoreCase(trimmed)) {
                return true;
            }
        }
        return false;
    }

    private ProjectCockpitService.Filters filters(
            String majorProjectId,
            String dateFrom,
            String dateTo,
            String deptId,
            String riskLevel,
            CockpitScopeAccess access) {
        Optional<ProjectCockpitSettingsService.PublishedPeriod> publishedPeriod = projectCockpitSettingsService.getPublishedPeriod();
        return new ProjectCockpitService.Filters(
                blankToNull(majorProjectId),
                parseDate(dateFrom, publishedPeriod.map(ProjectCockpitSettingsService.PublishedPeriod::periodStart).orElse(null)),
                parseDate(dateTo, publishedPeriod.map(ProjectCockpitSettingsService.PublishedPeriod::periodEnd).orElse(null)),
                blankToNull(deptId),
                blankToNull(riskLevel),
                access == null ? null : access.scopeMode(),
                access == null ? Set.of() : access.allowedDepts());
    }

    private record CockpitScopeAccess(ResponseEntity<?> errorResponse, String scopeMode, Set<String> allowedDepts) {}

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return LocalDate.parse(value);
    }

    private LocalDate parseDate(String value, LocalDate fallback) {
        LocalDate parsed = parseDate(value);
        return parsed == null ? fallback : parsed;
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private Optional<AnalyticsUser> currentUser(HttpServletRequest request) {
        return MetabaseAuth.currentUser(sessionService, request);
    }

    private Map<String, Object> buildSettingsPayload(AnalyticsUser user) {
        Map<String, Object> payload = new LinkedHashMap<>();
        Optional<ProjectCockpitSettingsService.PublishedPeriod> publishedPeriod = projectCockpitSettingsService.getPublishedPeriod();
        payload.put("periodStart", publishedPeriod.map(ProjectCockpitSettingsService.PublishedPeriod::periodStart).map(LocalDate::toString).orElse(""));
        payload.put("periodEnd", publishedPeriod.map(ProjectCockpitSettingsService.PublishedPeriod::periodEnd).map(LocalDate::toString).orElse(""));
        payload.put("updatedBy", publishedPeriod.map(ProjectCockpitSettingsService.PublishedPeriod::updatedBy).orElse(""));
        payload.put("updatedAt", publishedPeriod.map(ProjectCockpitSettingsService.PublishedPeriod::updatedAt).map(Object::toString).orElse(""));
        payload.put("canPublish", user.isSuperuser());
        return payload;
    }

    public record ProjectCockpitPeriodPayload(String periodStart, String periodEnd) {}
}
