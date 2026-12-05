package com.yuzhi.dts.platform.service.openmetadata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.yuzhi.dts.platform.config.OpenMetadataProperties;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpServerErrorException;

class OpenMetadataClientTest {

    private OpenMetadataClient client;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        var props = new OpenMetadataProperties();
        props.setEnabled(true);
        props.setBaseUrl("http://openmetadata.test");
        props.setAuthToken("test-token");
        var customizer = new MockServerRestTemplateCustomizer();
        client = new OpenMetadataClient(new RestTemplateBuilder(customizer), props);
        server = customizer.getServer();
    }

    @Test
    void latestProfileUsesAnEncodedFqnAndRequestsColumnProfiles() {
        server.expect(requestTo("http://openmetadata.test/api/v1/tables/svc.db.public.%22a%2Fb%22/tableProfile/latest?includeColumnProfile=true"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer test-token"))
            .andRespond(withSuccess("{\"columns\":[]}", MediaType.APPLICATION_JSON));

        assertThat(client.getLatestTableProfile("svc.db.public.\"a/b\"")).hasValueSatisfying(body -> assertThat(body).containsKey("columns"));
        server.verify();
    }

    @Test
    void missingProfileIsEmptyWhileServerFailureIsReportedToSync() {
        String url = "http://openmetadata.test/api/v1/tables/svc.db.public.orders/tableProfile/latest?includeColumnProfile=true";
        server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertThat(client.getLatestTableProfile("svc.db.public.orders")).isEmpty();
        assertThatThrownBy(() -> client.getLatestTableProfile("svc.db.public.orders"))
            .isInstanceOf(HttpServerErrorException.BadGateway.class);
        server.verify();
    }

    @Test
    void tableDetailRetainsIdentityAndOnlySafeProfileStats() {
        server.expect(requestTo("http://openmetadata.test/api/v1/tables/name/svc.db.public.orders?fields=profile"))
            .andRespond(withSuccess("""
                {"id":"orders","profile":{"rowCount":0,"max":"private-value"},"sampleData":{"rows":[["private-value"]]}}
                """, MediaType.APPLICATION_JSON));

        assertThat(client.getTableByFqn("svc.db.public.orders", "profile")).hasValueSatisfying(body -> assertThat(body)
            .containsEntry("id", "orders")
            .containsEntry("profile", Map.of("rowCount", 0))
            .doesNotContainKey("sampleData"));
        server.verify();
    }

    @Test
    void tablePageUsesVersion1115FieldsAndPreservesTheCursorAndReferences() {
        var props = new OpenMetadataProperties();
        props.setTableFields("columns,owner,tags, domain,owner,usageSummary,profile");
        server.expect(requestTo("http://openmetadata.test/api/v1/tables?limit=20&fields=columns,owners,tags,domains,usageSummary,profile&after=a%2Bb%3D"))
            .andRespond(withSuccess("""
                {"data":[{"name":"orders","owners":[{"name":"team"}],"domains":[{"name":"trade"}]}],
                 "paging":{"after":"next-cursor","total":100}}
                """, MediaType.APPLICATION_JSON));

        var page = client.listTablesPage(20, props.getTableFields(), "a+b=");

        assertThat(page.get("paging")).isEqualTo(Map.of("after", "next-cursor", "total", 100));
        assertThat(page.get("data")).isEqualTo(List.of(Map.of(
            "name", "orders", "owners", List.of(Map.of("name", "team")), "domains", List.of(Map.of("name", "trade")),
            "owner", Map.of("name", "team"), "domain", Map.of("name", "trade")
        )));
        server.verify();
    }
}
