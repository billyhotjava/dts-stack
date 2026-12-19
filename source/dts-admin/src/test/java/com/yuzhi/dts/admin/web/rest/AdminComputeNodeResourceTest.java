package com.yuzhi.dts.admin.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.service.audit.AuditActionRequest;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.service.infra.PlatformComputeClient;
import com.yuzhi.dts.admin.service.infra.PlatformComputeClient.ProxyResult;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;

class AdminComputeNodeResourceTest {

    @Test
    void maskSensitiveMapRedactsTlsAndApiTokens() {
        Map<String, Object> masked = AdminComputeNodeResource.maskSensitiveMap(
            Map.of(
                "nodeCode",
                "hygon-train-01",
                "tlsCredentialsJson",
                "{\"clientKey\":\"SECRET\"}",
                "agentToken",
                "agent-secret-token-xyz",
                "apiToken",
                "plain-token-123"
            )
        );
        assertThat(masked.get("nodeCode")).isEqualTo("hygon-train-01");
        assertThat(masked.get("tlsCredentialsJson")).isEqualTo("******");
        assertThat(masked.get("agentToken")).isEqualTo("******");
        assertThat(masked.get("apiToken")).isEqualTo("******");
    }

    @Test
    void createNodeProxiesToPlatformAndRecordsSanitizedAudit() throws Exception {
        PlatformComputeClient client = mock(PlatformComputeClient.class);
        AuditV2Service auditService = mock(AuditV2Service.class);
        ObjectMapper mapper = new ObjectMapper();
        UUID nodeId = UUID.randomUUID();
        when(client.exchange(eq(HttpMethod.POST), eq("/nodes"), any()))
            .thenReturn(new ProxyResult(200, mapper.readTree("{\"status\":200,\"data\":{\"id\":\"" + nodeId + "\"}}"), null));

        AdminComputeNodeResource resource = new AdminComputeNodeResource(client, auditService);
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/admin/infra/compute-nodes");
        var resp = resource.createNode(
            Map.of("nodeCode", "hygon-train-01", "tlsCredentialsJson", "RAW-PEM-KEY"),
            req
        );

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        ArgumentCaptor<AuditActionRequest> captor = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(auditService).record(captor.capture());
        assertThat(captor.getValue().buttonCode()).isEqualTo("ADMIN_COMPUTE_NODE_CREATE");
    }
}
