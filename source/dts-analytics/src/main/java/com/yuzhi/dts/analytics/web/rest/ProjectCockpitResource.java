package com.yuzhi.dts.analytics.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreen;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenVersion;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenVersionRepository;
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
    private final AnalyticsScreenVersionRepository screenVersionRepository;
    private final ScreenPermissionService screenPermissionService;
    private final ScreenOwnershipService screenOwnershipService;
    private final ObjectMapper objectMapper;

    public ProjectCockpitResource(
            AnalyticsSessionService sessionService,
            ProjectCockpitService projectCockpitService,
            ProjectCockpitSettingsService projectCockpitSettingsService) {
        this(sessionService, projectCockpitService, projectCockpitSettingsService, null, null, null, null, null);
    }

    public ProjectCockpitResource(
            AnalyticsSessionService sessionService,
            ProjectCockpitService projectCockpitService,
            ProjectCockpitSettingsService projectCockpitSettingsService,
            @Nullable AnalyticsScreenRepository screenRepository,
            @Nullable ScreenPermissionService screenPermissionService,
            @Nullable ScreenOwnershipService screenOwnershipService) {
        this(
                sessionService,
                projectCockpitService,
                projectCockpitSettingsService,
                screenRepository,
                null,
                screenPermissionService,
                screenOwnershipService,
                null);
    }

    @Autowired
    public ProjectCockpitResource(
            AnalyticsSessionService sessionService,
            ProjectCockpitService projectCockpitService,
            ProjectCockpitSettingsService projectCockpitSettingsService,
            @Nullable AnalyticsScreenRepository screenRepository,
            @Nullable AnalyticsScreenVersionRepository screenVersionRepository,
            @Nullable ScreenPermissionService screenPermissionService,
            @Nullable ScreenOwnershipService screenOwnershipService,
            @Nullable ObjectMapper objectMapper) {
        this.sessionService = sessionService;
        this.projectCockpitService = projectCockpitService;
        this.projectCockpitSettingsService = projectCockpitSettingsService;
        this.screenRepository = screenRepository;
        this.screenVersionRepository = screenVersionRepository;
        this.screenPermissionService = screenPermissionService;
        this.screenOwnershipService = screenOwnershipService;
        this.objectMapper = objectMapper != null ? objectMapper : new ObjectMapper();
    }

    @GetMapping(path = "/summary", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> summary(
            @RequestParam(value = "majorProjectId", required = false) String majorProjectId,
            @RequestParam(value = "dateFrom", required = false) String dateFrom,
            @RequestParam(value = "dateTo", required = false) String dateTo,
            @RequestParam(value = "deptId", required = false) String deptId,
            @RequestParam(value = "riskLevel", required = false) String riskLevel,
            HttpServletRequest request) {
        CockpitScopeAccess access = resolveStandaloneScopeAccess(request, deptId, null);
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
        CockpitScopeAccess access = resolveStandaloneScopeAccess(request, deptId, null);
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
        CockpitScopeAccess access = resolveStandaloneScopeAccess(request, deptId, null);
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
        CockpitScopeAccess access = resolveStandaloneScopeAccess(request, deptId, null);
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
        CockpitScopeAccess access = resolveStandaloneScopeAccess(request, deptId, null);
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
        CockpitScopeAccess access = resolveStandaloneScopeAccess(request, deptId, null);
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
        CockpitScopeAccess access = resolveScreenEndpointScopeAccess(request, "metrics-overview", deptId);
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
        CockpitScopeAccess access = resolveScreenEndpointScopeAccess(request, "metrics-compare", deptId);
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
        CockpitScopeAccess access = resolveScreenEndpointScopeAccess(request, "header", deptId);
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
        CockpitScopeAccess access = resolveScreenEndpointScopeAccess(request, "overview", deptId);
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
        CockpitScopeAccess access = resolveScreenEndpointScopeAccess(request, "execution", deptId);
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
        CockpitScopeAccess access = resolveScreenEndpointScopeAccess(request, "risk", deptId);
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
        CockpitScopeAccess access = resolveScreenEndpointScopeAccess(request, "tree", deptId);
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
        CockpitScopeAccess access = resolveStandaloneScopeAccess(request, deptId, extraDept);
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

    /**
     * Standalone Project Cockpit (/bi/project-cockpit) always computes scope strictly from the
     * caller's own identity/roles/department and never delegates to any screen grant.
     */
    private CockpitScopeAccess resolveStandaloneScopeAccess(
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
        return resolveBaselineUserScope(user, ctx, requestedDeptId, extraDept);
    }

    /**
     * Screen-embedded Project Cockpit endpoints (/api/project-cockpit/screen/{subpath}) only
     * adopt a screen's data scope when {@code screenId} refers to a published screen whose
     * published components actually bind {@code /project-cockpit/screen/{subpath}}.
     */
    private CockpitScopeAccess resolveScreenEndpointScopeAccess(
            HttpServletRequest request,
            String cockpitScreenSubpath,
            String requestedDeptId) {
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
        if (screenIdParam != null) {
            if (screenRepository == null || screenPermissionService == null || screenVersionRepository == null) {
                return new CockpitScopeAccess(
                        ResponseEntity.status(403).contentType(MediaType.TEXT_PLAIN).body("Forbidden"),
                        null,
                        Set.of());
            }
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
                AnalyticsScreenVersion publishedVersion =
                        screenVersionRepository.findFirstByScreenIdAndCurrentPublishedTrue(screen.getId()).orElse(null);
                String componentIdParam = blankToNull(request.getParameter("componentId"));
                if (publishedVersion == null
                        || !publishedVersionDeclaresCockpitEndpoint(
                                objectMapper, publishedVersion, cockpitScreenSubpath, componentIdParam)) {
                    return new CockpitScopeAccess(
                            ResponseEntity.status(403).contentType(MediaType.TEXT_PLAIN)
                                    .body("Screen does not bind project-cockpit endpoint"),
                            null,
                            Set.of());
                }
                if (screenOwnershipService != null) {
                    ScreenOwnershipService.ScreenDataScope scope =
                            screenOwnershipService.resolveScreenDataScope(screen, user, ctx, snap.canRead());
                    if (scope.authContextStale()) {
                        return new CockpitScopeAccess(
                                // 前端凭这个错误码在登录页提示“部门或权限已变更”。
                                ResponseEntity.status(401).contentType(MediaType.APPLICATION_JSON).body(objectMapper
                                        .createObjectNode()
                                        .put("code", "SEC_AUTH_CONTEXT_STALE")
                                        .put("error", "登录态部门或角色已变更，请重新登录")),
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
                        if (!isRequestedDeptAllowed(requestedDeptId, allowed)) {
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

        return resolveBaselineUserScope(user, ctx, requestedDeptId, null);
    }

    private static CockpitScopeAccess resolveBaselineUserScope(
            AnalyticsUser user,
            PlatformContext ctx,
            String requestedDeptId,
            String extraDept) {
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

    static boolean publishedVersionDeclaresCockpitEndpoint(
            ObjectMapper mapper,
            AnalyticsScreenVersion publishedVersion,
            String cockpitScreenSubpath,
            @Nullable String componentId) {
        if (publishedVersion == null || cockpitScreenSubpath == null || cockpitScreenSubpath.isBlank()) {
            return false;
        }
        ObjectMapper effectiveMapper = mapper != null ? mapper : new ObjectMapper();
        String expectedSuffix = "/api/project-cockpit/screen/" + cockpitScreenSubpath.trim().toLowerCase(Locale.ROOT);

        if (jsonComponentArrayMatches(
                effectiveMapper, publishedVersion.getComponentsJson(), expectedSuffix, componentId)) {
            return true;
        }
        String pagesJson = publishedVersion.getPagesJson();
        if (pagesJson != null && !pagesJson.isBlank()) {
            try {
                JsonNode pages = effectiveMapper.readTree(pagesJson);
                if (pages != null && pages.isArray()) {
                    for (JsonNode page : pages) {
                        if (componentNodeArrayMatches(page.path("components"), expectedSuffix, componentId)) {
                            return true;
                        }
                    }
                }
            } catch (Exception ignored) {
                // ignore malformed pagesJson
            }
        }
        String v2SpecJson = publishedVersion.getV2SpecJson();
        if (v2SpecJson != null && !v2SpecJson.isBlank()) {
            try {
                JsonNode spec = effectiveMapper.readTree(v2SpecJson);
                if (spec != null && spec.isObject()) {
                    if (componentNodeArrayMatches(spec.path("components"), expectedSuffix, componentId)) {
                        return true;
                    }
                    JsonNode pages = spec.path("pages");
                    if (pages != null && pages.isArray()) {
                        for (JsonNode page : pages) {
                            if (componentNodeArrayMatches(page.path("components"), expectedSuffix, componentId)) {
                                return true;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
                // ignore malformed v2SpecJson
            }
        }
        return false;
    }

    private static boolean jsonComponentArrayMatches(
            ObjectMapper mapper,
            String json,
            String expectedSuffix,
            @Nullable String componentId) {
        if (json == null || json.isBlank()) {
            return false;
        }
        try {
            return componentNodeArrayMatches(mapper.readTree(json), expectedSuffix, componentId);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean componentNodeArrayMatches(
            JsonNode array,
            String expectedSuffix,
            @Nullable String componentId) {
        if (array == null || !array.isArray()) {
            return false;
        }
        for (JsonNode component : array) {
            if (component == null || !component.isObject()) {
                continue;
            }
            if (componentId != null) {
                String currentId = component.path("id").asText("").trim();
                if (!componentId.equals(currentId)) {
                    continue;
                }
            }
            if (componentBindsCockpitSuffix(component.path("dataSource"), expectedSuffix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean componentBindsCockpitSuffix(JsonNode dataSource, String expectedSuffix) {
        if (dataSource == null || !dataSource.isObject()) {
            return false;
        }
        String sourceType = dataSource.path("sourceType").asText(dataSource.path("type").asText("")).trim().toLowerCase(Locale.ROOT);
        if (!sourceType.isEmpty() && !"api".equals(sourceType)) {
            return false;
        }
        String rawUrl = dataSource.path("apiConfig").path("url").asText("").trim();
        if (rawUrl.isEmpty()) {
            return false;
        }
        int qIdx = rawUrl.indexOf('?');
        if (qIdx >= 0) {
            rawUrl = rawUrl.substring(0, qIdx);
        }
        int hashIdx = rawUrl.indexOf('#');
        if (hashIdx >= 0) {
            rawUrl = rawUrl.substring(0, hashIdx);
        }
        String normalized = rawUrl.trim().toLowerCase(Locale.ROOT);
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.startsWith("/bi/")) {
            normalized = normalized.substring(3);
        } else if (normalized.startsWith("/analytics/")) {
            normalized = normalized.substring(10);
        }
        return expectedSuffix.equals(normalized);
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

    private static String blankToNull(String value) {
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
