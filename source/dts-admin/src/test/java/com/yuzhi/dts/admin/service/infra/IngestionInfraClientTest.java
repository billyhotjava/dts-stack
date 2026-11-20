package com.yuzhi.dts.admin.service.infra;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.yuzhi.dts.admin.config.IngestionIntegrationProperties;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;

@SpringJUnitConfig
class IngestionInfraClientTest {
    @Test
    @WithMockUser(username = "operator", roles = "SYS_ADMIN")
    void sendsVerifiedIdentityAndPropagatesRejectedSave() {
        var binding = new org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer();
        var client = new IngestionInfraClient(new RestTemplateBuilder().additionalCustomizers(binding),
            new IngestionIntegrationProperties(), "test-only-token");
        MockRestServiceServer server = binding.getServer();
        server.expect(requestTo("http://dts-ingestion:8083/api/infra/settings/addax"))
            .andExpect(header("X-DTS-Service", "dts-admin"))
            .andExpect(header("X-DTS-Service-Token", "test-only-token"))
            .andExpect(header("X-DTS-User", "operator"))
            .andExpect(header("X-DTS-Roles", "ROLE_SYS_ADMIN"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> client.updateServiceSettings("addax", Map.of("enabled", true)))
            .isInstanceOf(HttpClientErrorException.Forbidden.class);
        server.verify();
    }
}
