package com.yuzhi.dts.ingestion.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.IngestionAdminAuditProperties;
import com.yuzhi.dts.ingestion.domain.IngestionHttpAuditOutboxEvent;
import com.yuzhi.dts.ingestion.repository.IngestionHttpAuditOutboxRepository;
import com.yuzhi.dts.ingestion.service.audit.IngestionHttpAuditForwarderService.IngestionHttpAuditEvent;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class IngestionHttpAuditForwarderServiceTest {

    @Test
    void enqueuesSixElementOutboxPayloadWhenConfigured() throws Exception {
        IngestionAdminAuditProperties props = new IngestionAdminAuditProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://dts-admin:8081");
        props.setServiceToken("ingestion-to-admin-token-0123456789abcdef");

        IngestionHttpAuditOutboxRepository repo = mock(IngestionHttpAuditOutboxRepository.class);
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        ObjectMapper mapper = new ObjectMapper();
        IngestionHttpAuditForwarderService service = new IngestionHttpAuditForwarderService(props, repo, mapper);

        IngestionHttpAuditEvent event = new IngestionHttpAuditEvent(
            "unauthenticated",
            "未认证请求",
            List.of(),
            "ingestion.tasks",
            "INGESTION_TASKS_CREATE",
            "新增接入任务",
            "CREATE",
            "ingestion.tasks",
            null,
            "FAILED",
            "POST",
            "/api/ingestion/tasks",
            "10.10.4.5",
            "10.88.4.5",
            "数据接入 / 新增接入任务",
            "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)",
            401,
            "JUnit",
            12L
        );

        assertThat(service.enqueue(event)).isTrue();
        ArgumentCaptor<IngestionHttpAuditOutboxEvent> captor = ArgumentCaptor.forClass(IngestionHttpAuditOutboxEvent.class);
        verify(repo).save(captor.capture());

        @SuppressWarnings("unchecked")
        Map<String, Object> json = mapper.readValue(captor.getValue().getPayloadJson(), Map.class);
        assertThat(json)
            .containsEntry("producer", "dts-ingestion")
            .containsEntry("sourceSystem", "ingestion")
            .containsEntry("actor", "unauthenticated")
            .containsEntry("clientIp", "10.10.4.5")
            .containsEntry("targetIp", "10.88.4.5")
            .containsEntry("affectedFeature", "数据接入 / 新增接入任务")
            .containsEntry("errorReason", "UNAUTHENTICATED: 未认证的访问请求 (HTTP 401)")
            .containsEntry("httpStatus", 401)
            .containsEntry("result", "FAILED");
        assertThat(json.get("occurredAt")).isNotNull();
        assertThat(Instant.parse(String.valueOf(json.get("occurredAt")))).isNotNull();
    }

    @Test
    void noOpsCleanlyWhenServiceTokenIsBlank() {
        IngestionAdminAuditProperties props = new IngestionAdminAuditProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://dts-admin:8081");
        props.setServiceToken("   ");
        IngestionHttpAuditOutboxRepository repo = mock(IngestionHttpAuditOutboxRepository.class);
        IngestionHttpAuditForwarderService service = new IngestionHttpAuditForwarderService(props, repo, new ObjectMapper());

        boolean queued = service.enqueue(
            new IngestionHttpAuditEvent(
                "opadmin", "opadmin", List.of(), "ingestion.tasks", "INGESTION_TASKS_READ", "查看接入任务",
                "READ", "ingestion.tasks", null, "SUCCESS", "GET", "/api/ingestion/tasks",
                "10.10.4.1", "10.88.4.1", "数据接入 / 查看接入任务", null, 200, "JUnit", 5L
            )
        );
        assertThat(queued).isFalse();
        verify(repo, never()).save(any());
    }
}
