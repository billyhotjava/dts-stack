package com.yuzhi.dts.analytics.service;

import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.audit.AdminAuditIngestContract;
import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditOutboxService;
import com.yuzhi.dts.analytics.web.support.RequestContext;
import com.yuzhi.dts.analytics.web.support.RequestContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Forwards semantic-layer activity to the central audit ingest endpoint
 * (/api/audit-events) on dts-admin. Unlike ScreenAuditService, semantic
 * audit does not need a local mirror table — the central audit_entry is
 * the single source of truth for query / VDS / promote actions.
 *
 * <p>Events are written to the durable analytics audit outbox
 * ({@link AnalyticsAuditOutboxService}) and redelivered until dts-admin
 * acknowledges them, so an admin outage or rejection never loses
 * security-relevant events silently (S10DC-178).
 */
@Service
public class SemanticAuditService {

    private static final Logger LOG = LoggerFactory.getLogger(SemanticAuditService.class);
    static final String OUTBOX_SOURCE = "semantic";
    private static final String MODULE_KEY = "semantic";
    private static final String MODULE_NAME = "自助BI与语义层";

    private final AnalyticsAuditOutboxService auditOutbox;

    public SemanticAuditService(AnalyticsAuditOutboxService auditOutbox) {
        this.auditOutbox = auditOutbox;
    }

    /** Records a successful semantic action. */
    public void logSuccess(
        String actionCode,
        String summary,
        AnalyticsUser actor,
        HttpServletRequest request,
        Object resourceId,
        Map<String, Object> attributes
    ) {
        record(actionCode, summary, actor, request, "SUCCESS", resourceId, attributes, null);
    }

    /** Records a failed semantic action with the failure reason. */
    public void logFailure(
        String actionCode,
        String summary,
        AnalyticsUser actor,
        HttpServletRequest request,
        Object resourceId,
        Map<String, Object> attributes,
        String reason
    ) {
        record(actionCode, summary, actor, request, "FAIL", resourceId, attributes, reason);
    }

    public void record(
        String actionCode,
        String summary,
        AnalyticsUser actor,
        HttpServletRequest request,
        String result,
        Object resourceId,
        Map<String, Object> attributes,
        String reason
    ) {
        if (!StringUtils.hasText(actionCode)) {
            return;
        }
        try {
            Map<String, Object> body = buildPayload(actionCode, summary, actor, request, result, resourceId, attributes, reason);
            auditOutbox.enqueue(OUTBOX_SOURCE, body);
        } catch (Exception ex) {
            LOG.warn("Failed to build semantic audit payload action={}: {}", actionCode, ex.getMessage());
        }
    }

    Map<String, Object> buildPayload(
        String actionCode,
        String summary,
        AnalyticsUser actor,
        HttpServletRequest request,
        String result,
        Object resourceId,
        Map<String, Object> attributes,
        String reason
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", AdminAuditIngestContract.newEventId());
        body.put("producer", AdminAuditIngestContract.PRODUCER);
        body.put("sourceSystem", AdminAuditIngestContract.SOURCE_SYSTEM);
        body.put("occurredAt", Instant.now().toString());
        AnalyticsUser auditUser = authenticatedUser(actor);
        boolean systemPublish = auditUser == null && isAuthenticatedPlatformPublish(actionCode, request);
        body.put("actor", systemPublish ? "_system:semantic-publish" : resolveActor(auditUser));
        body.put("actorName", systemPublish ? "平台语义同步任务" : resolveActorName(auditUser));
        body.put("module", MODULE_KEY);
        body.put("moduleKey", MODULE_KEY);
        body.put("moduleName", MODULE_NAME);
        body.put("buttonCode", actionCode);
        body.put("operationCode", actionCode);
        body.put("operationName", StringUtils.hasText(summary) ? summary : actionCode);
        body.put("summary", StringUtils.hasText(summary) ? summary : actionCode);
        body.put("result", normalizeResult(result));
        body.put("resourceType", "SEMANTIC");
        body.put("targetTable", "SEMANTIC");
        if (resourceId != null) {
            String idText = resourceId.toString();
            body.put("resourceId", idText);
            body.put("targetIds", List.of(idText));
        }

        RequestContext ctx = RequestContextHolder.current();
        if (ctx != null && StringUtils.hasText(ctx.clientIp())) {
            body.put("clientIp", ctx.clientIp());
        } else if (request != null) {
            String ip = clientIpFromRequest(request);
            if (StringUtils.hasText(ip)) {
                body.put("clientIp", ip);
            }
        }
        if (request != null) {
            body.put("requestUri", request.getRequestURI());
            body.put("httpMethod", request.getMethod());
            String userAgent = request.getHeader("User-Agent");
            if (StringUtils.hasText(userAgent)) {
                body.put("clientAgent", userAgent);
            }
        }

        Map<String, Object> attrs = new LinkedHashMap<>();
        if (attributes != null && !attributes.isEmpty()) {
            attributes.forEach((k, v) -> {
                if (k != null && v != null) {
                    attrs.put(k, v);
                }
            });
        }
        if (StringUtils.hasText(reason)) {
            attrs.put("reason", reason);
        }
        if (!attrs.isEmpty()) {
            body.put("attributes", attrs);
        }
        return body;
    }

    private static AnalyticsUser authenticatedUser(AnalyticsUser actor) {
        if (actor != null) {
            return actor;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.isAuthenticated() &&
            authentication.getPrincipal() instanceof AnalyticsUser user && user.isActive()) {
            return user;
        }
        return null;
    }

    private static boolean isAuthenticatedPlatformPublish(String actionCode, HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        // The authentication filter verifies the pairwise token. Headers alone never establish an actor.
        return "SEMANTIC_CONTRACT_PUBLISH".equals(actionCode) &&
            request != null && "POST".equalsIgnoreCase(request.getMethod()) &&
            "/api/semantic/publish".equals(request.getRequestURI()) &&
            authentication != null && authentication.isAuthenticated() &&
            "dts-platform".equals(authentication.getPrincipal()) &&
            authentication.getAuthorities().stream().anyMatch(authority -> "ROLE_ANALYTICS_SERVICE".equals(authority.getAuthority()));
    }

    private static String resolveActor(AnalyticsUser actor) {
        if (actor == null) {
            return "anonymous";
        }
        if (StringUtils.hasText(actor.getPlatformUsername())) {
            return actor.getPlatformUsername().trim();
        }
        if (StringUtils.hasText(actor.getEmail())) {
            return actor.getEmail().trim();
        }
        return "user:" + actor.getId();
    }

    private static String resolveActorName(AnalyticsUser actor) {
        if (actor == null) {
            return "anonymous";
        }
        String first = actor.getFirstName();
        String last = actor.getLastName();
        if (StringUtils.hasText(first) || StringUtils.hasText(last)) {
            String name = (StringUtils.hasText(last) ? last : "") + (StringUtils.hasText(first) ? first : "");
            if (StringUtils.hasText(name)) {
                return name;
            }
        }
        return resolveActor(actor);
    }

    private static String normalizeResult(String result) {
        if (!StringUtils.hasText(result)) {
            return "SUCCESS";
        }
        String upper = result.trim().toUpperCase();
        if ("FAIL".equals(upper) || "FAILED".equals(upper) || "ERROR".equals(upper) || "DENY".equals(upper)) {
            return "FAIL";
        }
        if ("PENDING".equals(upper) || "BEGIN".equals(upper)) {
            return "PENDING";
        }
        return "SUCCESS";
    }

    private static String clientIpFromRequest(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(forwarded)) {
            int comma = forwarded.indexOf(',');
            return comma > 0 ? forwarded.substring(0, comma).trim() : forwarded.trim();
        }
        String real = request.getHeader("X-Real-IP");
        if (StringUtils.hasText(real)) {
            return real.trim();
        }
        return request.getRemoteAddr();
    }
}
