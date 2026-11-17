package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class ModelDeletionAirflowClientTest {
    @Test void missingDagIsIdempotentButUnconfirmedPauseAndOutageCannotAuthorizeDeletion() {
        var settings=mock(IngestionSettingsService.class);
        when(settings.getSettings(IngestionSettingsService.SERVICE_AIRFLOW)).thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of()));
        var properties=new AirflowProperties();properties.setEnabled(true);properties.setBaseUrl("http://airflow");properties.setApiPath("/api/v1");
        var client=new AirflowClient(new RestTemplateBuilder(),properties,settings);
        var server=MockRestServiceServer.createServer((RestTemplate)ReflectionTestUtils.getField(client,"restTemplate"));
        String url="http://airflow/api/v1/dags/task7";
        server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(url)).andRespond(withSuccess("{\"is_paused\":false}",MediaType.APPLICATION_JSON));
        server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(client.pauseForModelDeletion("task7")).isFalse();
        assertThatThrownBy(()->client.pauseForModelDeletion("task7")).hasMessage("AIRFLOW_PAUSE_NOT_CONFIRMED");
        assertThatThrownBy(()->client.pauseForModelDeletion("task7")).hasMessage("AIRFLOW_MODEL_DELETE_PAUSE_FAILED: HTTP 503");
        server.verify();
    }
}
