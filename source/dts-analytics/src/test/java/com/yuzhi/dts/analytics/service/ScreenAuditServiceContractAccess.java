package com.yuzhi.dts.analytics.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenAuditLog;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenAuditLogRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import java.util.Map;

/** Test-only bridge exposing the package-private screen audit payload builder to the contract test. */
public final class ScreenAuditServiceContractAccess {

    private ScreenAuditServiceContractAccess() {}

    public static Map<String, Object> buildForwardPayload(
        AnalyticsScreenAuditLogRepository logs,
        AnalyticsUserRepository users,
        AnalyticsScreenAuditLog log,
        String clientIp
    ) {
        return new ScreenAuditService(logs, users, new ObjectMapper(), null).buildForwardPayload(log, clientIp);
    }
}
