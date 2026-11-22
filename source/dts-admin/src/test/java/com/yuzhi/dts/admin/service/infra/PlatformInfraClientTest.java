package com.yuzhi.dts.admin.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.yuzhi.dts.admin.config.PlatformIntegrationProperties;
import com.yuzhi.dts.admin.service.infra.dto.HiveConnectionPersistRequest;
import com.yuzhi.dts.admin.service.infra.dto.JdbcConnectionTestRequest;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpClientErrorException;

class PlatformInfraClientTest {

    @Test
    void sendsPairwiseServiceTokenAndPropagates401And403() {
        MockServerRestTemplateCustomizer customizer = new MockServerRestTemplateCustomizer();
        PlatformIntegrationProperties props = new PlatformIntegrationProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://dts-platform:8081");
        props.setApiPath("/api");
        props.setServiceName("dts-admin");
        props.setServiceToken("pairwise-admin-to-platform-token");

        PlatformInfraClient client = new PlatformInfraClient(
            new RestTemplateBuilder().additionalCustomizers(customizer),
            props
        );
        MockRestServiceServer server = customizer.getServer();

        server.expect(requestTo("http://dts-platform:8081/api/infra/jdbc/drivers"))
            .andExpect(header("X-DTS-Service", "dts-admin"))
            .andExpect(header("X-DTS-Service-Token", "pairwise-admin-to-platform-token"))
            .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        assertThatThrownBy(client::fetchJdbcDrivers)
            .isInstanceOf(HttpClientErrorException.Unauthorized.class);

        server.reset();
        server.expect(requestTo("http://dts-platform:8081/api/infra/data-sources/jdbc/test"))
            .andExpect(header("X-DTS-Service", "dts-admin"))
            .andExpect(header("X-DTS-Service-Token", "pairwise-admin-to-platform-token"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> client.testJdbcConnection(new JdbcConnectionTestRequest()))
            .isInstanceOf(HttpClientErrorException.Forbidden.class);

        server.reset();
        server.expect(requestTo("http://dts-platform:8081/api/infra/data-sources/inceptor/publish"))
            .andExpect(header("X-DTS-Service", "dts-admin"))
            .andExpect(header("X-DTS-Service-Token", "pairwise-admin-to-platform-token"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));

        assertThatThrownBy(() -> client.publishInceptor(new HiveConnectionPersistRequest()))
            .isInstanceOf(HttpClientErrorException.Forbidden.class);

        server.reset();
        server.expect(requestTo("http://dts-platform:8081/api/infra/jdbc/drivers"))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThat(client.fetchJdbcDrivers()).isEmpty();
        server.verify();
    }
}
