package com.yuzhi.dts.analytics.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditForwarderService.AnalyticsAuditEvent;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AnalyticsAuditForwarderServiceTest {

    @Test
    void recordShouldQueueContractCompliantEventWithStableActionCode() {
        AnalyticsAuditOutboxService outbox = mock(AnalyticsAuditOutboxService.class);
        AnalyticsAuditForwarderService service = new AnalyticsAuditForwarderService(outbox);

        service.record(event("SCREEN_VIEW", "查看大屏"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(outbox).enqueue(eq("fallback"), captor.capture());
        Map<String, Object> body = captor.getValue();
        assertThat(AdminAuditIngestContract.violations(body)).isEmpty();
        assertThat(String.valueOf(body.get("eventId"))).startsWith("analytics-");
        assertThat(body)
            .containsEntry("producer", "dts-analytics")
            .containsEntry("sourceSystem", "analytics")
            .containsEntry("buttonCode", "SCREEN_VIEW")
            .containsEntry("operationCode", "SCREEN_VIEW")
            .containsEntry("operationName", "查看大屏")
            .containsEntry("summary", "查看大屏")
            .containsEntry("clientAgent", "JUnit");
    }

    @Test
    void everyEventGetsItsOwnEventId() {
        AnalyticsAuditOutboxService outbox = mock(AnalyticsAuditOutboxService.class);
        AnalyticsAuditForwarderService service = new AnalyticsAuditForwarderService(outbox);

        service.record(event("ANALYSIS_QUERY", "执行治理分析查询"));
        service.record(event("ANALYSIS_QUERY", "执行治理分析查询"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(outbox, org.mockito.Mockito.times(2)).enqueue(eq("fallback"), captor.capture());
        assertThat(captor.getAllValues().get(0).get("eventId"))
            .isNotEqualTo(captor.getAllValues().get(1).get("eventId"));
    }

    @Test
    void missingActionCodeFallsBackToOperationTypeCode() {
        AnalyticsAuditOutboxService outbox = mock(AnalyticsAuditOutboxService.class);
        new AnalyticsAuditForwarderService(outbox).record(event(null, "查看大屏"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(outbox).enqueue(eq("fallback"), captor.capture());
        assertThat(captor.getValue()).containsEntry("buttonCode", "ANALYTICS_READ");
        assertThat(AdminAuditIngestContract.violations(captor.getValue())).isEmpty();
    }

    @Test
    void anonymousEventsAreNotQueued() {
        AnalyticsAuditOutboxService outbox = mock(AnalyticsAuditOutboxService.class);
        new AnalyticsAuditForwarderService(outbox).record(
            new AnalyticsAuditEvent(" ", null, "m", "A", "a", "READ", "r", null, "SUCCESS", "GET", "/api/x", null, null, 1)
        );
        verify(outbox, never()).enqueue(any(), anyMap());
    }

    @Test
    void sixElementFieldsAreIncludedWhenProvided() {
        AnalyticsAuditOutboxService outbox = mock(AnalyticsAuditOutboxService.class);
        AnalyticsAuditForwarderService service = new AnalyticsAuditForwarderService(outbox);

        service.record(
            new AnalyticsAuditEvent(
                "unauthenticated",
                "未认证请求",
                "analytics.screen",
                "SCREEN_VIEW",
                "查看大屏",
                "READ",
                "SCREEN",
                "42",
                "FAILED",
                "GET",
                "/api/screen/42",
                "10.10.3.10",
                "JUnit",
                9,
                "10.88.3.10",
                "查看大屏",
                "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)",
                401
            )
        );

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(outbox).enqueue(eq("fallback"), captor.capture());
        assertThat(captor.getValue())
            .containsEntry("actor", "unauthenticated")
            .containsEntry("result", "FAILED")
            .containsEntry("targetIp", "10.88.3.10")
            .containsEntry("affectedFeature", "查看大屏")
            .containsEntry("errorReason", "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)")
            .containsEntry("httpStatus", 401);
        assertThat(AdminAuditIngestContract.violations(captor.getValue())).isEmpty();
    }

    private static AnalyticsAuditEvent event(String actionCode, String action) {
        return new AnalyticsAuditEvent(
            "xiezm",
            "测试xiezm",
            "analytics.screen",
            actionCode,
            action,
            "READ",
            "analytics.screen",
            "42",
            "SUCCESS",
            "GET",
            "/api/screen/42",
            "10.20.0.1",
            "JUnit",
            12
        );
    }
}
