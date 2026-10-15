package com.yuzhi.dts.analytics.service;

import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;

/** Test-only bridge exposing the package-private semantic audit payload builder to the contract test. */
public final class SemanticAuditServiceContractAccess {

    private SemanticAuditServiceContractAccess() {}

    public static Map<String, Object> buildPayload(
        String actionCode,
        String summary,
        AnalyticsUser actor,
        HttpServletRequest request,
        String result,
        Object resourceId,
        Map<String, Object> attributes,
        String reason
    ) {
        return new SemanticAuditService(null)
            .buildPayload(actionCode, summary, actor, request, result, resourceId, attributes, reason);
    }
}
