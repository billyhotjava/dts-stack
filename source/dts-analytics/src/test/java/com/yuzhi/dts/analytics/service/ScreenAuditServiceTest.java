package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenAuditLog;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenAuditLogRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.audit.AdminAuditIngestContract;
import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditOutboxService;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ScreenAuditServiceTest {

    @Test
    void shouldQueuePlatformUsernameAsAuditActorWithEventId() {
        AnalyticsScreenAuditLogRepository auditRepository = mock(AnalyticsScreenAuditLogRepository.class);
        AnalyticsUserRepository userRepository = mock(AnalyticsUserRepository.class);
        AnalyticsAuditOutboxService outbox = mock(AnalyticsAuditOutboxService.class);
        when(userRepository.findById(7L)).thenReturn(Optional.of(user()));
        ScreenAuditService service = new ScreenAuditService(auditRepository, userRepository, new ObjectMapper(), outbox);

        AnalyticsScreenAuditLog auditLog = new AnalyticsScreenAuditLog();
        auditLog.setId(5L);
        auditLog.setScreenId(42L);
        auditLog.setActorId(7L);
        auditLog.setAction("screen.update");

        service.forwardToAdmin(auditLog, "10.20.0.1");

        Map<String, Object> body = captured(outbox);
        assertThat(body)
            .containsEntry("sourceSystem", "analytics")
            .containsEntry("producer", "dts-analytics")
            .containsEntry("actor", "xiezm")
            .containsEntry("buttonCode", "SCREEN_UPDATE");
        assertThat(String.valueOf(body.get("eventId"))).startsWith("analytics-");
        assertThat(AdminAuditIngestContract.violations(body)).isEmpty();
    }

    @Test
    void crossScreenEventIsQueuedWithEventId() {
        AnalyticsUserRepository userRepository = mock(AnalyticsUserRepository.class);
        AnalyticsAuditOutboxService outbox = mock(AnalyticsAuditOutboxService.class);
        when(userRepository.findById(7L)).thenReturn(Optional.of(user()));
        ScreenAuditService service = new ScreenAuditService(
            mock(AnalyticsScreenAuditLogRepository.class), userRepository, new ObjectMapper(), outbox);

        service.logCrossScreenEvent(7L, "screen.compliance.inventory", Map.of("total", 3), "req-1");

        Map<String, Object> body = captured(outbox);
        assertThat(body).containsEntry("actor", "xiezm").containsEntry("requestId", "req-1");
        assertThat(AdminAuditIngestContract.violations(body)).isEmpty();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> captured(AnalyticsAuditOutboxService outbox) {
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(outbox).enqueue(eq("screen"), captor.capture());
        return captor.getValue();
    }

    private AnalyticsUser user() {
        AnalyticsUser user = new AnalyticsUser();
        user.setId(7L);
        user.setPlatformUsername("xiezm");
        user.setEmail("xiezm@platform.local");
        user.setFirstName("测试");
        user.setLastName("xiezm");
        return user;
    }
}
