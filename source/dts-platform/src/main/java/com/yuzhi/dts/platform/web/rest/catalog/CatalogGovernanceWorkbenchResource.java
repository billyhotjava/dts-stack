package com.yuzhi.dts.platform.web.rest.catalog;

import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.CurrentUserDeptResolver;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.AssetWorkspace;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.ClassificationFactView;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.GovernanceIssueView;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.LifecycleMetrics;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.PendingLifecycleRequestView;
import com.yuzhi.dts.platform.service.catalog.CatalogGovernanceWorkbenchService.SubjectRequest;
import com.yuzhi.dts.platform.web.rest.ApiResponse;
import com.yuzhi.dts.platform.web.rest.ApiResponses;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/catalog/governance-workbench")
@PreAuthorize("isAuthenticated()")
public class CatalogGovernanceWorkbenchResource {

    private static final String MAINTAIN =
        "hasAnyAuthority(" +
        "'ROLE_ADMIN','ROLE_OP_ADMIN','ROLE_GOV_ADMIN','ROLE_DATA_STEWARD','ROLE_INFRA_ADMIN'," +
        "'ROLE_INST_DATA_OWNER','ROLE_INST_LEADER','ROLE_DEPT_DATA_OWNER','ROLE_DEPT_LEADER'" +
        ")";

    private final CatalogGovernanceWorkbenchService workbenchService;
    private final CurrentUserDeptResolver currentUserDeptResolver;

    public CatalogGovernanceWorkbenchResource(CatalogGovernanceWorkbenchService workbenchService) {
        this(workbenchService, null);
    }

    @Autowired
    public CatalogGovernanceWorkbenchResource(
        CatalogGovernanceWorkbenchService workbenchService,
        @Nullable CurrentUserDeptResolver currentUserDeptResolver
    ) {
        this.workbenchService = workbenchService;
        this.currentUserDeptResolver = currentUserDeptResolver;
    }

    @PostMapping("/classification-facts")
    public ApiResponse<List<ClassificationFactView>> classificationFacts(
        @RequestBody List<SubjectRequest> requests
    ) {
        return ApiResponses.ok(workbenchService.classificationFacts(requests));
    }

    @GetMapping("/assets/{datasetId}")
    public ApiResponse<AssetWorkspace> assetWorkspace(
        @PathVariable UUID datasetId,
        @RequestParam String subjectKey,
        @RequestHeader(value = "X-Active-Dept", required = false) String activeDept
    ) {
        String effectiveDept = resolveEffectiveActiveDept(activeDept);
        return ApiResponses.ok(workbenchService.workspace(datasetId, subjectKey, effectiveDept));
    }

    @GetMapping("/lifecycle-metrics")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<LifecycleMetrics> lifecycleMetrics(
        @RequestParam(required = false) String ownerDept,
        @RequestParam(required = false) String classification,
        @RequestParam(defaultValue = "30") int days
    ) {
        if (isInstitutePrivileged()) {
            String scopedDept = CurrentUserDeptResolver.allowlistedOrNull(ownerDept);
            return ApiResponses.ok(workbenchService.lifecycleMetrics(scopedDept, classification, days));
        }
        String callerDept = resolveCallerDept();
        if (!StringUtils.hasText(callerDept)) {
            int safeDays = Math.max(1, Math.min(days, 366));
            String normalizedLevel = StringUtils.hasText(classification)
                ? classification.trim().toUpperCase(Locale.ROOT)
                : null;
            return ApiResponses.ok(new LifecycleMetrics(List.of(), List.of(), safeDays, null, normalizedLevel));
        }
        return ApiResponses.ok(workbenchService.lifecycleMetrics(callerDept, classification, days));
    }

    @GetMapping("/issues")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<List<GovernanceIssueView>> issues(
        @RequestParam(defaultValue = "100") int limit
    ) {
        return ApiResponses.ok(workbenchService.governanceIssues(limit));
    }

    @GetMapping("/lifecycle-requests/pending")
    @PreAuthorize(MAINTAIN)
    public ApiResponse<List<PendingLifecycleRequestView>> pendingLifecycleRequests(
        @RequestParam(required = false) String ownerDept,
        @RequestParam(defaultValue = "50") int limit
    ) {
        if (isInstitutePrivileged()) {
            String scopedDept = CurrentUserDeptResolver.allowlistedOrNull(ownerDept);
            return ApiResponses.ok(workbenchService.pendingLifecycleRequests(scopedDept, limit));
        }
        String callerDept = resolveCallerDept();
        if (!StringUtils.hasText(callerDept)) {
            return ApiResponses.ok(List.of());
        }
        return ApiResponses.ok(workbenchService.pendingLifecycleRequests(callerDept, limit));
    }

    private boolean isInstitutePrivileged() {
        return (
            SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.INSTITUTE_PRIVILEGED_ROLES) ||
            SecurityUtils.isOpAdminAccount()
        );
    }

    private String resolveCallerDept() {
        if (currentUserDeptResolver != null) {
            return currentUserDeptResolver
                .resolveCurrentUserDept()
                .map(CurrentUserDeptResolver::allowlistedOrNull)
                .orElse(null);
        }
        return CurrentUserDeptResolver
            .extractFromCurrentContext()
            .map(CurrentUserDeptResolver::allowlistedOrNull)
            .orElse(null);
    }

    private String resolveEffectiveActiveDept(@Nullable String requestedActiveDept) {
        if (currentUserDeptResolver != null) {
            return currentUserDeptResolver.resolveEffectiveActiveDept(requestedActiveDept);
        }
        if (isInstitutePrivileged()) {
            String requested = CurrentUserDeptResolver.allowlistedOrNull(requestedActiveDept);
            return requested != null ? requested : resolveCallerDept();
        }
        return resolveCallerDept();
    }
}
