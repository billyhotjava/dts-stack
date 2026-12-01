package com.yuzhi.dts.platform.web.rest;

import com.yuzhi.dts.platform.security.SecurityUtils;
import com.yuzhi.dts.platform.service.workbench.PlatformNotificationQueryService;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/notifications")
@PreAuthorize("isAuthenticated()")
public class PlatformNotificationResource {

    private final PlatformNotificationQueryService notificationService;

    public PlatformNotificationResource(PlatformNotificationQueryService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping
    public ApiResponse<List<Map<String, Object>>> list(
        @RequestParam(required = false) String sourceType,
        @RequestParam(defaultValue = "false") boolean unreadOnly,
        @RequestParam(defaultValue = "50") int limit
    ) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        List<String> authorities = SecurityUtils.getCurrentUserAuthorities();
        return ApiResponses.ok(notificationService.list(user, dept, authorities, sourceType, unreadOnly, limit));
    }

    @GetMapping("/unread-count")
    public ApiResponse<Map<String, Object>> unreadCount() {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        String dept = SecurityUtils.getCurrentUserDept().orElse(null);
        List<String> authorities = SecurityUtils.getCurrentUserAuthorities();
        return ApiResponses.ok(notificationService.unreadCount(user, dept, authorities));
    }

    @PostMapping("/read")
    public ApiResponse<Map<String, Object>> markRead(@RequestBody(required = false) Map<String, Object> body) {
        String user = SecurityUtils.getCurrentUserLogin().orElse("anonymous");
        if (body != null && Boolean.TRUE.equals(body.get("all"))) {
            String dept = SecurityUtils.getCurrentUserDept().orElse(null);
            List<String> authorities = SecurityUtils.getCurrentUserAuthorities();
            int count = notificationService.markAllRead(user, dept, authorities);
            return ApiResponses.ok(Map.of("marked", count));
        }
        String sourceType = body != null && body.get("sourceType") != null ? String.valueOf(body.get("sourceType")) : null;
        String sourceId = body != null && body.get("sourceId") != null ? String.valueOf(body.get("sourceId")) : null;
        int count = notificationService.markRead(user, sourceType, sourceId);
        return ApiResponses.ok(Map.of("marked", count));
    }
}
