package com.yuzhi.dts.ingestion.service.infra;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties;
import com.yuzhi.dts.ingestion.repository.IngestionSchemaSnapshotRepository;
import com.yuzhi.dts.ingestion.service.etl.ExecutionFailureClassifier;
import java.util.Map;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

/** S10DC-237: the platform's reason for refusing a saved binding reaches the task as a plain, coded message. */
class PlatformInfraClientModelTargetTest {
    private static final String URL = "http://platform.test/api/internal/modeling/ingestion-targets/validate";
    private final IngestionSettingsService settings = org.mockito.Mockito.mock(IngestionSettingsService.class);
    private PlatformInfraClient client;
    private MockRestServiceServer server;
    private final ObjectNode target = new ObjectMapper().createObjectNode().put("modelId", "m-1");

    @BeforeEach
    void setUp() {
        when(settings.getSettings(IngestionSettingsService.SERVICE_PLATFORM)).thenReturn(
            new IngestionSettingsService.SettingsSnapshot(Map.of("baseUrl", "http://platform.test", "apiPath", "/api")));
        var props = new IngestionOutboundPlatformProperties();
        props.setBaseUrl("http://platform.test");
        props.setApiPath("/api");
        props.setServiceToken("t".repeat(40));
        props.setServiceName("dts-ingestion");
        client = new PlatformInfraClient(new RestTemplateBuilder(), settings, new ObjectMapper(), props,
            org.mockito.Mockito.mock(IngestionSchemaSnapshotRepository.class));
        server = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(client, "restTemplate")).build();
    }

    @Test
    void aDeletedModelComesBackWithThePlatformsCodeAndWordsAndIsNotRetried() {
        server.expect(requestTo(URL)).andExpect(method(POST)).andRespond(withStatus(HttpStatus.NOT_FOUND)
            .contentType(MediaType.APPLICATION_JSON)
            .body("{\"status\":1,\"message\":\"绑定的模型已删除，请改绑当前可用的模型表，或改为新建目标表\",\"code\":\"MODEL_INGESTION_TARGET_NOT_FOUND\"}"));

        assertThatThrownBy(() -> client.validateModelIngestionTarget(target))
            .isInstanceOfSatisfying(PlatformInfraClient.ModelTargetRejectedException.class, ex -> {
                Assertions.assertThat(ex.code()).isEqualTo("MODEL_INGESTION_TARGET_NOT_FOUND");
                Assertions.assertThat(ex.getMessage()).isEqualTo("MODEL_INGESTION_TARGET_NOT_FOUND：绑定的模型已删除，请改绑当前可用的模型表，或改为新建目标表");
                Assertions.assertThat(ExecutionFailureClassifier.classify(ex.getMessage()))
                    .isEqualTo(ExecutionFailureClassifier.CATEGORY_MODEL_TARGET);
            });
        server.verify();
    }

    @Test
    void anUnreadableRefusalStillNamesAModelTargetProblem() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY).body("<html>oops</html>"));

        assertThatThrownBy(() -> client.validateModelIngestionTarget(target))
            .isInstanceOfSatisfying(PlatformInfraClient.ModelTargetRejectedException.class,
                ex -> Assertions.assertThat(ex.code()).isEqualTo("MODEL_INGESTION_TARGET_REJECTED"));
    }

    @Test
    void aPlatformOutageIsReportedAsTheCheckBeingUnavailableSoItIsRetried() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.validateModelIngestionTarget(target))
            .isNotInstanceOf(PlatformInfraClient.ModelTargetRejectedException.class)
            .satisfies(ex -> Assertions.assertThat(ExecutionFailureClassifier.classify(ex.getMessage()))
                .isNotEqualTo(ExecutionFailureClassifier.CATEGORY_MODEL_TARGET))
            .hasMessageStartingWith("MODEL_INGESTION_TARGET_VALIDATOR_UNAVAILABLE");
    }

    @Test
    void resolveCurrentModelIngestionTargetReturnsLatestTargetAndTreatsOutageAsRetryable() {
        String resolveUrl = "http://platform.test/api/internal/modeling/ingestion-targets/resolve-current";
        server.expect(requestTo(resolveUrl)).andExpect(method(POST)).andRespond(withStatus(HttpStatus.OK)
            .contentType(MediaType.APPLICATION_JSON)
            .body("{\"status\":200,\"data\":{\"modelId\":\"m-1\",\"modelRevision\":2}}"));

        var updated = client.resolveCurrentModelIngestionTarget(target);
        Assertions.assertThat(updated.path("modelRevision").asInt()).isEqualTo(2);
        server.verify();

        server.reset();
        server.expect(requestTo(resolveUrl)).andExpect(method(POST)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThatThrownBy(() -> client.resolveCurrentModelIngestionTarget(target))
            .isNotInstanceOf(PlatformInfraClient.ModelTargetRejectedException.class)
            .hasMessageStartingWith("MODEL_INGESTION_TARGET_VALIDATOR_UNAVAILABLE");
        server.verify();
    }
}
