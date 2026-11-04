package com.yuzhi.dts.ingestion.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.service.IngestionTaskService;
import com.yuzhi.dts.ingestion.service.etl.AirflowClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

class IngestionIntegrationFailureMessageTest {

    @Test
    void airflowAccessFailureKeepsItsCauseButPersistsOnlyTheSafeMessage() {
        AirflowProperties properties = new AirflowProperties();
        properties.setEnabled(true);
        properties.setBaseUrl("http://airflow.example");
        properties.setApiPath("/api/v1");
        IngestionSettingsService settings = mock(IngestionSettingsService.class);
        when(settings.getSettings(IngestionSettingsService.SERVICE_AIRFLOW))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of()));
        AirflowClient client = new AirflowClient(new RestTemplateBuilder(), properties, settings);
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(client, "restTemplate");
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        server.expect(requestTo("http://airflow.example/api/v1/dags/orders"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN).body("password=fixture-external-secret"));

        Throwable failure = catchThrowable(() -> client.waitForDag("orders", Duration.ZERO, Duration.ZERO));

        assertThat(failure).isInstanceOf(IllegalStateException.class)
            .hasCauseInstanceOf(HttpStatusCodeException.class);
        assertThat(executionFailureMessage(failure)).isEqualTo(failure.getMessage())
            .startsWith("AIRFLOW_ACCESS_DENIED:").doesNotContain("fixture-external-secret", "password");
        server.verify();
    }

    @Test
    void unreadableSettingsKeepTheirCauseButPersistOnlyTheSafeMessage() throws Exception {
        InfraSettingsCryptoService crypto = InfraServiceSettingsRepositoryTest.crypto((byte) 1);
        byte[] iv = crypto.randomIv();
        byte[] encrypted = crypto.encryptStrict("{\"password\":fixture_secret_value}".getBytes(StandardCharsets.UTF_8), iv);
        InfraServiceSettingsRepository repository = InfraServiceSettingsRepositoryTest.row(
            encrypted, iv, "v1", "{\"password\":\"******\"}", crypto);

        Throwable failure = catchThrowable(() -> repository.findByService("airflow"));

        assertThat(failure).isInstanceOf(IllegalStateException.class)
            .hasCauseInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        assertThat(executionFailureMessage(failure)).isEqualTo(failure.getMessage())
            .startsWith("INFRA_SETTINGS_UNREADABLE:").doesNotContain("fixture_secret_value", "password", "******");
    }

    private String executionFailureMessage(Throwable failure) {
        IngestionTaskService service = mock(IngestionTaskService.class, CALLS_REAL_METHODS);
        return ReflectionTestUtils.invokeMethod(service, "extractFailureMessage", failure);
    }
}
