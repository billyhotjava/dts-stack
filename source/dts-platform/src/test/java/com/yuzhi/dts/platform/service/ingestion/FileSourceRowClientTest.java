package com.yuzhi.dts.platform.service.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.yuzhi.dts.platform.config.DtsIngestionProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class FileSourceRowClientTest {
    private IngestionServiceClient client;
    private MockRestServiceServer server;

    @BeforeEach
    void setup() {
        var properties = new DtsIngestionProperties();
        properties.setBaseUrl("http://ingestion.test");
        properties.setServiceName("dts-platform");
        properties.setServiceToken("test-platform-token");
        client = new IngestionServiceClient(new RestTemplateBuilder(), properties);
        server = MockRestServiceServer.bindTo((RestTemplate) ReflectionTestUtils.getField(client, "restTemplate")).build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "operator", null, List.of(new SimpleGrantedAuthority("ROLE_INST_DATA_OWNER"))));
    }

    @AfterEach
    void cleanup() { SecurityContextHolder.clearContext(); }

    @Test
    void forwardsTheReadonlyLookupWithTheTrustedServiceAndCurrentUserContext() {
        server.expect(requestTo("http://ingestion.test/api/ingestion/files/source-rows/lookup"))
            .andExpect(method(HttpMethod.POST)).andExpect(header("X-DTS-Service-Token", "test-platform-token"))
            .andExpect(header("X-DTS-User", "operator")).andExpect(header("X-DTS-Roles", "ROLE_INST_DATA_OWNER"))
            .andExpect(content().json("{\"fileId\":\"file-id\",\"rowNumber\":7}"))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON)
                .body("{\"fileId\":\"file-id\",\"cells\":[{\"value\":\"password=original business text\"}]}"));
        var response = client.lookupFileSourceRow(Map.of("fileId", "file-id", "rowNumber", 7));
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getData().toString()).contains("password=original business text");
        server.verify();
    }

    @Test
    void aDownstreamConflictIsNotConvertedIntoASuccessfulEmptyRow() {
        server.expect(requestTo("http://ingestion.test/api/ingestion/files/source-rows/lookup"))
            .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                .body("{\"status\":409,\"message\":\"private details\",\"data\":null}"));
        var response = client.lookupFileSourceRow(Map.of("fileId", "file-id", "rowNumber", 7));
        assertThat(response.getStatus()).isEqualTo(409);
        assertThat(response.getData()).isNull();
        assertThat(response.getMessage()).doesNotContain("private details");
        server.verify();
    }

    @Test
    void forwardsScopePreviewToTheExistingIngestionEndpoint() {
        server.expect(requestTo("http://ingestion.test/api/ingestion/file-scope-preview"))
            .andExpect(method(HttpMethod.POST))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"currentRows\":10}"));
        var response = client.previewFileScope(Map.of("scopeCode", "department-a", "periodCode", "2026-11"));
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(((Map<?, ?>) response.getData()).get("currentRows")).isEqualTo(10);
        server.verify();
    }
}
