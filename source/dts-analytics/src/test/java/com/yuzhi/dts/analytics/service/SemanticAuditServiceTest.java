package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.audit.AdminAuditIngestContract;
import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditOutboxService;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SemanticAuditServiceTest {

    @Test
    void shouldQueuePlatformUsernameAsAuditActorWithEventId() {
        AnalyticsAuditOutboxService outbox = mock(AnalyticsAuditOutboxService.class);
        SemanticAuditService service = new SemanticAuditService(outbox);

        service.record("SEMANTIC_WORKBENCH_VIEW", "查看语义工作台", user(), null, "SUCCESS", null, Map.of(), null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(outbox).enqueue(eq("semantic"), captor.capture());
        Map<String, Object> body = captor.getValue();
        assertThat(body)
            .containsEntry("sourceSystem", "analytics")
            .containsEntry("actor", "xiezm")
            .containsEntry("buttonCode", "SEMANTIC_WORKBENCH_VIEW");
        assertThat(String.valueOf(body.get("eventId"))).startsWith("analytics-");
        assertThat(AdminAuditIngestContract.violations(body)).isEmpty();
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
