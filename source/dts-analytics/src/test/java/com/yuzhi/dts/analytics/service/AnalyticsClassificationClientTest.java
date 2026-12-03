package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.config.AnalyticsOutboundPlatformProperties;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;

class AnalyticsClassificationClientTest {
    private static final String FILE_KEY = "screen-export:42:test.pdf";
    private static final String SEAL_ID = "a9424138-e249-482b-85f1-ec52c0914ad8";

    private AnalyticsClassificationClient client;
    private MockRestServiceServer platform;

    @BeforeEach
    void setUp() {
        var customizer = new MockServerRestTemplateCustomizer();
        var properties = new AnalyticsOutboundPlatformProperties();
        properties.setBaseUrl("http://platform.test");
        client = new AnalyticsClassificationClient(new RestTemplateBuilder(customizer), new ObjectMapper(), properties);
        platform = customizer.getServer();
    }

    @Test
    void mapsTheRegisteredFileSealToTheAnalyticsSnapshot() {
        expectSeal("""
            {"sealId":"%s","subjectKey":"%s","effectiveLevel":"SECRET","snapshotVersion":1}
            """.formatted(SEAL_ID, FILE_KEY));

        var seal = sealScreen();

        assertThat(seal.snapshotId()).isEqualTo(SEAL_ID);
        assertThat(seal.subjectKey()).isEqualTo(FILE_KEY);
        assertThat(seal.effectiveLevel()).isEqualTo("SECRET");
        assertThat(seal.snapshotVersion()).isEqualTo(1L);
        platform.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"subjectKey\":\"screen-export:42:test.pdf\",\"effectiveLevel\":\"SECRET\",\"snapshotVersion\":1}",
        "{\"sealId\":\"missing\",\"subjectKey\":\"screen-export:42:test.pdf\",\"effectiveLevel\":\"SECRET\",\"snapshotVersion\":1}",
        "{\"sealId\":\"a9424138-e249-482b-85f1-ec52c0914ad8\",\"subjectKey\":\"other-file\",\"effectiveLevel\":\"SECRET\",\"snapshotVersion\":1}",
        "{\"sealId\":\"a9424138-e249-482b-85f1-ec52c0914ad8\",\"subjectKey\":\"screen-export:42:test.pdf\",\"effectiveLevel\":\"unknown\",\"snapshotVersion\":1}",
        "{\"sealId\":\"a9424138-e249-482b-85f1-ec52c0914ad8\",\"subjectKey\":\"screen-export:42:test.pdf\",\"effectiveLevel\":\"SECRET\"}"
    })
    void rejectsIncompleteOrMismatchedFileSeals(String payload) {
        expectSeal(payload);

        assertThatThrownBy(this::sealScreen)
            .isInstanceOf(AnalyticsClassificationClient.ClassificationContractException.class);
        platform.verify();
    }

    private void expectSeal(String json) {
        platform.expect(requestTo("http://platform.test/api/catalog/classifications/consumers/exports/seal"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withSuccess("{\"code\":0,\"data\":" + json + "}", MediaType.APPLICATION_JSON));
    }

    private AnalyticsClassificationClient.ExportSeal sealScreen() {
        return client.sealExport(
            FILE_KEY,
            List.of(new AnalyticsClassificationClient.SubjectRef("ASSET", "screen:42")),
            "dts-analytics:screen-export:42"
        );
    }
}
