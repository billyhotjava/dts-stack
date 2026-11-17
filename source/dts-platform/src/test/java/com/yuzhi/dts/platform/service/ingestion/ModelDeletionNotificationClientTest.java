package com.yuzhi.dts.platform.service.ingestion;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import com.yuzhi.dts.platform.config.DtsIngestionProperties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class ModelDeletionNotificationClientTest {
    @Test void sendsOnlyServiceIdentityAndLetsTheCommittedLedgerOwnRetries() {
        var properties=new DtsIngestionProperties();properties.setBaseUrl("http://ingestion.test");properties.setServiceToken("t".repeat(40));
        var client=new IngestionServiceClient(new RestTemplateBuilder(),properties);
        var server=MockRestServiceServer.createServer((RestTemplate)ReflectionTestUtils.getField(client,"restTemplate"));
        String url="http://ingestion.test/api/ingestion/internal/model-deletions";
        server.expect(requestTo(url)).andExpect(method(HttpMethod.POST)).andExpect(header("X-DTS-Service","dts-platform"))
            .andExpect(request->assertThat(request.getHeaders()).doesNotContainKey("X-DTS-User")).andRespond(withStatus(HttpStatus.ACCEPTED));
        server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        client.notifyModelDeleted(UUID.randomUUID());
        assertThatThrownBy(()->client.notifyModelDeleted(UUID.randomUUID())).isInstanceOf(org.springframework.web.client.HttpServerErrorException.class);
        server.verify();
    }
}
