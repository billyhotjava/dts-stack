package com.yuzhi.dts.admin.web.rest;

import com.fasterxml.jackson.databind.JsonNode;
import com.yuzhi.dts.admin.security.AuthoritiesConstants;
import com.yuzhi.dts.admin.security.SecurityUtils;
import com.yuzhi.dts.admin.service.audit.AuditActionRequest;
import com.yuzhi.dts.admin.service.audit.AuditResultStatus;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.infra.PlatformComputeClient;
import com.yuzhi.dts.admin.service.infra.PlatformComputeClient.ProxyResult;
import com.yuzhi.dts.admin.web.rest.api.ApiResponse;
import com.yuzhi.dts.common.net.IpAddressUtils;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * SYSADMIN-only management gateway for Hygon compute nodes, notebook profiles, sessions, and Hub settings (ADR-08).
 */
@RestController
@RequestMapping("/api/admin/infra")
public class AdminComputeNodeResource {

    private static final Logger log = LoggerFactory.getLogger(AdminComputeNodeResource.class);
    private static final String SYS_ADMIN_ONLY = "hasAuthority('" + AuthoritiesConstants.SYS_ADMIN + "')";
    private static final String MASKED_SECRET = "******";
    private static final Set<String> SENSITIVE_KEYS = Set.of(
        "password",
        "token",
        "apitoken",
        "authtoken",
        "secret",
        "tlscredentialsjson",
        "clientkey",
        "privatekey",
        "keytab"
    );

    private final PlatformComputeClient computeClient;
    private final AuditV2Service auditV2Service;

    public AdminComputeNodeResource(PlatformComputeClient computeClient, AuditV2Service auditV2Service) {
        this.computeClient = computeClient;
        this.auditV2Service = auditV2Service;
    }

    @GetMapping("/compute-nodes")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> listNodes() {
        return unwrap(computeClient.exchange(HttpMethod.GET, "/nodes", null));
    }

    @GetMapping("/compute-nodes/{id}")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> getNode(@PathVariable UUID id) {
        return unwrap(computeClient.exchange(HttpMethod.GET, "/nodes/" + id, null));
    }

    @PostMapping("/compute-nodes")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> createNode(
        @RequestBody Map<String, Object> body,
        HttpServletRequest httpRequest
    ) {
        ProxyResult result = computeClient.exchange(HttpMethod.POST, "/nodes", body);
        recordComputeAudit(
            "ADMIN_COMPUTE_NODE_CREATE",
            "新增计算节点",
            extractNodeId(result),
            asText(body != null ? body.get("nodeCode") : null),
            body,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @PutMapping("/compute-nodes/{id}")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> updateNode(
        @PathVariable UUID id,
        @RequestBody Map<String, Object> body,
        HttpServletRequest httpRequest
    ) {
        ProxyResult result = computeClient.exchange(HttpMethod.PUT, "/nodes/" + id, body);
        recordComputeAudit(
            "ADMIN_COMPUTE_NODE_UPDATE",
            "更新计算节点",
            id.toString(),
            asText(body != null ? body.get("nodeCode") : null),
            body,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @PutMapping("/compute-nodes/{id}/maintenance")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> setMaintenance(
        @PathVariable UUID id,
        @RequestBody Map<String, Object> body,
        HttpServletRequest httpRequest
    ) {
        ProxyResult result = computeClient.exchange(HttpMethod.PUT, "/nodes/" + id + "/maintenance", body);
        boolean maintenance = body != null && Boolean.TRUE.equals(body.get("maintenance"));
        recordComputeAudit(
            "ADMIN_COMPUTE_NODE_MAINTENANCE",
            maintenance ? "计算节点进入维护模式" : "计算节点退出维护模式",
            id.toString(),
            id.toString(),
            body,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @PostMapping("/compute-nodes/{id}/retire")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> retireNode(@PathVariable UUID id, HttpServletRequest httpRequest) {
        ProxyResult result = computeClient.exchange(HttpMethod.POST, "/nodes/" + id + "/retire", null);
        recordComputeAudit(
            "ADMIN_COMPUTE_NODE_RETIRE",
            "退役计算节点",
            id.toString(),
            id.toString(),
            null,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @PostMapping("/compute-nodes/{id}/probe")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> probeNode(@PathVariable UUID id, HttpServletRequest httpRequest) {
        ProxyResult result = computeClient.exchange(HttpMethod.POST, "/nodes/" + id + "/probe", null);
        recordComputeAudit(
            "ADMIN_COMPUTE_NODE_PROBE",
            "探活计算节点",
            id.toString(),
            id.toString(),
            null,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @GetMapping("/notebook-profiles")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> listProfiles() {
        return unwrap(computeClient.exchange(HttpMethod.GET, "/profiles", null));
    }

    @PostMapping("/notebook-profiles")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> createProfile(
        @RequestBody Map<String, Object> body,
        HttpServletRequest httpRequest
    ) {
        ProxyResult result = computeClient.exchange(HttpMethod.POST, "/profiles", body);
        recordComputeAudit(
            "ADMIN_NOTEBOOK_PROFILE_CREATE",
            "新增工作台规格",
            extractNodeId(result),
            asText(body != null ? body.get("profileCode") : null),
            body,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @PutMapping("/notebook-profiles/{id}")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> updateProfile(
        @PathVariable UUID id,
        @RequestBody Map<String, Object> body,
        HttpServletRequest httpRequest
    ) {
        ProxyResult result = computeClient.exchange(HttpMethod.PUT, "/profiles/" + id, body);
        recordComputeAudit(
            "ADMIN_NOTEBOOK_PROFILE_UPDATE",
            "更新工作台规格",
            id.toString(),
            asText(body != null ? body.get("profileCode") : null),
            body,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @GetMapping("/notebook-sessions")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> listSessions() {
        return unwrap(computeClient.exchange(HttpMethod.GET, "/sessions", null));
    }

    @PostMapping("/notebook-sessions/{id}/force-stop")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> forceStopSession(
        @PathVariable UUID id,
        HttpServletRequest httpRequest
    ) {
        ProxyResult result = computeClient.exchange(HttpMethod.POST, "/sessions/" + id + "/force-stop", null);
        recordComputeAudit(
            "ADMIN_NOTEBOOK_SESSION_FORCE_STOP",
            "强制停止工作台会话",
            id.toString(),
            id.toString(),
            null,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @GetMapping("/notebook-orphans")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> listOrphans() {
        return unwrap(computeClient.exchange(HttpMethod.GET, "/orphans", null));
    }

    @PostMapping("/notebook-reconcile")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> reconcile(HttpServletRequest httpRequest) {
        ProxyResult result = computeClient.exchange(HttpMethod.POST, "/reconcile", null);
        recordComputeAudit(
            "ADMIN_NOTEBOOK_RECONCILE",
            "手动触发卡位与会话对账",
            "reconcile",
            "reconcile",
            null,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @GetMapping("/notebook-hub")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> getHubConfig() {
        return unwrap(computeClient.exchange(HttpMethod.GET, "/hub", null));
    }

    @PutMapping("/notebook-hub")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> updateHubConfig(
        @RequestBody Map<String, Object> body,
        HttpServletRequest httpRequest
    ) {
        ProxyResult result = computeClient.exchange(HttpMethod.PUT, "/hub", body);
        recordComputeAudit(
            "ADMIN_NOTEBOOK_HUB_UPDATE",
            "更新 JupyterHub 接入设置",
            "default",
            "notebook-hub",
            body,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    @PostMapping("/notebook-hub/test")
    @PreAuthorize(SYS_ADMIN_ONLY)
    public ResponseEntity<ApiResponse<Object>> testHubConfig(
        @RequestBody(required = false) Map<String, Object> body,
        HttpServletRequest httpRequest
    ) {
        ProxyResult result = computeClient.exchange(HttpMethod.POST, "/hub/test", body);
        recordComputeAudit(
            "ADMIN_NOTEBOOK_HUB_TEST",
            "测试 JupyterHub 连通性",
            "default",
            "notebook-hub",
            body,
            result.isSuccess() ? AuditResultStatus.SUCCESS : AuditResultStatus.FAILED,
            httpRequest
        );
        return unwrap(result);
    }

    private ResponseEntity<ApiResponse<Object>> unwrap(ProxyResult result) {
        if (result == null) {
            return ResponseEntity.status(502).body(ApiResponse.error("平台服务无响应"));
        }
        JsonNode body = result.body();
        if (result.isSuccess()) {
            Object data = body != null && body.has("data") ? body.get("data") : body;
            return ResponseEntity.ok(ApiResponse.ok(data));
        }
        String message = StringUtils.hasText(result.errorMessage()) ? result.errorMessage() : "操作失败";
        return ResponseEntity.status(result.httpStatus()).body(ApiResponse.error(message));
    }

    private void recordComputeAudit(
        String buttonCode,
        String summary,
        String targetId,
        String targetLabel,
        Map<String, Object> payload,
        AuditResultStatus result,
        HttpServletRequest request
    ) {
        try {
            String actor = SecurityUtils.getCurrentAuditableLogin();
            AuditActionRequest.Builder builder = AuditActionRequest
                .builder(actor, buttonCode)
                .actorName(actor)
                .actorRoles(SecurityUtils.getCurrentUserAuthorities())
                .summary(summary)
                .result(result)
                .metadata("resourceType", "infra.compute_node");
            if (StringUtils.hasText(targetId)) {
                builder.target("infra.compute_node", targetId, StringUtils.hasText(targetLabel) ? targetLabel : targetId);
            } else {
                builder.allowEmptyTargets();
            }
            if (request != null) {
                String clientIp = IpAddressUtils.resolveClientIp(request::getHeader, request.getRemoteAddr());
                builder.client(clientIp, request.getHeader("User-Agent"));
                builder.request(request.getRequestURI(), request.getMethod());
            }
            Map<String, Object> masked = maskSensitiveMap(payload);
            if (!masked.isEmpty()) {
                builder.changeSnapshot(Map.of(), masked, "infra.compute_node");
            }
            auditV2Service.record(builder.build());
        } catch (Exception ex) {
            log.error("event=admin_compute_audit_failed action={} reason={}", buttonCode, ex.getClass().getSimpleName());
        }
    }

    static Map<String, Object> maskSensitiveMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> masked = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if (!StringUtils.hasText(key)) {
                continue;
            }
            String lower = key.trim().toLowerCase(Locale.ROOT);
            if (
                SENSITIVE_KEYS.contains(lower) ||
                lower.contains("password") ||
                lower.contains("secret") ||
                lower.contains("token") ||
                lower.contains("tls") ||
                lower.contains("privatekey")
            ) {
                masked.put(key, MASKED_SECRET);
            } else if (val instanceof Map<?, ?> nestedMap) {
                Map<String, Object> nested = new LinkedHashMap<>();
                nestedMap.forEach((k, v) -> {
                    if (k != null) {
                        nested.put(String.valueOf(k), v);
                    }
                });
                masked.put(key, maskSensitiveMap(nested));
            } else {
                masked.put(key, val);
            }
        }
        return masked;
    }

    private String extractNodeId(ProxyResult result) {
        if (result != null && result.body() != null) {
            JsonNode data = result.body().path("data");
            if (data.hasNonNull("id")) {
                return data.path("id").asText();
            }
        }
        return null;
    }

    private String asText(Object val) {
        if (val == null) {
            return null;
        }
        String s = val.toString().trim();
        return s.isEmpty() ? null : s;
    }
}
