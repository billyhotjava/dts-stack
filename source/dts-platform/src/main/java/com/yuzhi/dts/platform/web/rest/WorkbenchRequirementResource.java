package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.domain.workbench.WorkbenchRequirementFeedback;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.workbench.WorkbenchRequirementService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workbench/requirements")
@PreAuthorize("isAuthenticated()")
public class WorkbenchRequirementResource {

    private static final String HANDLER_EXPRESSION =
        "hasAnyAuthority(T(com.yuzhi.dts.platform.security.AuthoritiesConstants).CATALOG_MAINTAINERS)";

    private final WorkbenchRequirementService service;

    public WorkbenchRequirementResource(WorkbenchRequirementService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<WorkbenchRequirementFeedback>> list(
        @RequestParam(defaultValue = "false") boolean mineOnly,
        @RequestParam(required = false) String status,
        @RequestParam(required = false) String category,
        @RequestParam(required = false) String keyword,
        @RequestParam(defaultValue = "100") int limit
    ) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        boolean canViewAll = isHandler();
        return ApiResponses.ok(service.list(user, canViewAll, mineOnly, status, category, keyword, limit));
    }

    @PostMapping
    public ApiResponse<WorkbenchRequirementFeedback> create(@RequestBody Map<String, Object> body) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        return ApiResponses.ok(
            service.create(
                str(body.get("title")),
                str(body.get("category")),
                str(body.get("description")),
                user,
                dept
            )
        );
    }

    @PutMapping("/{id}")
    public ApiResponse<WorkbenchRequirementFeedback> update(
        @PathVariable UUID id,
        @RequestBody Map<String, Object> body
    ) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        return ApiResponses.ok(
            service.updateOwn(
                id,
                str(body.get("title")),
                str(body.get("category")),
                str(body.get("description")),
                user,
                isHandler()
            )
        );
    }

    @PostMapping("/{id}/status")
    @PreAuthorize(HANDLER_EXPRESSION)
    public ApiResponse<WorkbenchRequirementFeedback> updateStatus(
        @PathVariable UUID id,
        @RequestBody Map<String, Object> body
    ) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("system");
        return ApiResponses.ok(
            service.updateStatus(id, str(body.get("status")), str(body.get("replyComment")), user)
        );
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Boolean> delete(@PathVariable UUID id) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        service.delete(id, user, isHandler());
        return ApiResponses.ok(Boolean.TRUE);
    }

    private boolean isHandler() {
        return SecurityUtils.hasCurrentUserAnyOfAuthorities(AuthoritiesConstants.CATALOG_MAINTAINERS) ||
            SecurityUtils.isOpAdminAccount();
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
