package com.yuzhi.dts.ingestion.service.infra;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties;
import com.yuzhi.dts.ingestion.repository.IngestionSchemaSnapshotRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class PlatformModelExistenceClientTest {
    @Test void onlyAnExplicitSuccessfulEmptyListMeansThatAModelIsGone() {
        var settings=mock(IngestionSettingsService.class);
        when(settings.getSettings(IngestionSettingsService.SERVICE_PLATFORM)).thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of("baseUrl","http://platform.test","apiPath","/api")));
        var properties=new IngestionOutboundPlatformProperties();
        properties.setBaseUrl("http://platform.test");properties.setApiPath("/api");properties.setServiceToken("t".repeat(40));properties.setServiceName("dts-ingestion");
        var client=new PlatformInfraClient(new RestTemplateBuilder(),settings,new ObjectMapper(),properties,mock(IngestionSchemaSnapshotRepository.class));
        var server=MockRestServiceServer.createServer((RestTemplate)ReflectionTestUtils.getField(client,"restTemplate"));
        String url="http://platform.test/api/internal/modeling/model-specs/existence";
        UUID model=UUID.randomUUID();
        server.expect(requestTo(url)).andExpect(method(HttpMethod.POST)).andExpect(header("X-DTS-Service","dts-ingestion"))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        server.expect(requestTo(url)).andRespond(withSuccess("{\"status\":200}",MediaType.APPLICATION_JSON));
        server.expect(requestTo(url)).andRespond(withSuccess("{\"status\":200,\"data\":[]}",MediaType.APPLICATION_JSON));
        assertThatThrownBy(()->client.existingModelIds(List.of(model))).isInstanceOf(org.springframework.web.client.HttpServerErrorException.class);
        assertThatThrownBy(()->client.existingModelIds(List.of(model))).hasMessage("MODEL_EXISTENCE_RESPONSE_INVALID");
        assertThat(client.existingModelIds(List.of(model))).isEmpty();
        server.verify();
    }
}
