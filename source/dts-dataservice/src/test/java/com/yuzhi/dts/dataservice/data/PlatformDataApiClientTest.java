package com.yuzhi.dts.dataservice.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Sprint110 F6 T04: the dts-platform side of data API forwarding. */
class PlatformDataApiClientTest {

    private static final String BASE = "http://dts-platform:8081/api/internal/data-api/v1/";
    private MockRestServiceServer server;
    private PlatformDataApiClient client;
    private DataserviceProperties properties;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://dts-platform:8081");
        server = MockRestServiceServer.bindTo(builder).build();
        properties = new DataserviceProperties();
        properties.getPlatform().setServiceToken("test-only-pairwise");
        client = new PlatformDataApiClient(builder.build(), properties, new ObjectMapper());
    }

    @Test
    void queryCarriesServiceCredentialAppAndOptionalLevel() {
        server
            .expect(requestTo(BASE + "contract.summary/query"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-DTS-Service", "dts-dataservice"))
            .andExpect(header("X-DTS-Service-Token", "test-only-pairwise"))
            .andExpect(header("X-DTS-App-Code", "oa"))
            .andExpect(header("X-DTS-App-Max-Level", "INTERNAL"))
            .andExpect(content().json("{\"limit\":5}"))
            .andRespond(withSuccess("{\"code\":\"contract.summary\",\"rows\":[]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo(BASE + "contract.summary/batch"))
            .andExpect(headerDoesNotExist("X-DTS-App-Max-Level"))
            .andExpect(content().json("[]"))
            .andRespond(withSuccess("{\"count\":0}", MediaType.APPLICATION_JSON));

        var single = client.query("contract.summary", false, "oa", "INTERNAL", "{\"limit\":5}".getBytes(StandardCharsets.UTF_8));
        var batch = client.query("contract.summary", true, "oa", null, null);

        assertThat(single.payload()).containsEntry("code", "contract.summary");
        assertThat(batch.payload()).containsEntry("count", 0);
        server.verify();
    }

    @Test
    void platformRejectionsAreReturnedWithTheirStatus() {
        server
            .expect(requestTo(BASE + "a/query"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body("{\"code\":\"LEVEL_NOT_ALLOWED\"}"));
        server.expect(requestTo(BASE + "b/query")).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThat(client.query("a", false, "oa", null, null).rejection()).isEqualTo(new PlatformDataApiClient.Rejection(403, "LEVEL_NOT_ALLOWED"));
        assertThat(client.query("b", false, "oa", null, null).rejection().status()).isEqualTo(404);
    }

    @Test
    void wrongCredentialServerErrorsAndMissingTokenMeanUnavailable() {
        server.expect(requestTo(BASE + "a/query")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo(BASE + "a/query")).andRespond(withStatus(HttpStatus.FORBIDDEN));
        server.expect(requestTo(BASE + "catalog")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertUnavailable(() -> client.query("a", false, "oa", null, null), "HTTP_401");
        assertUnavailable(() -> client.query("a", false, "oa", null, null), "HTTP_403");
        assertUnavailable(() -> client.catalog(), "HTTP_502");

        properties.getPlatform().setServiceToken("");
        assertUnavailable(() -> client.catalog(), "SERVICE_TOKEN_NOT_CONFIGURED");
    }

    @Test
    void catalogIsRead() {
        server
            .expect(requestTo(BASE + "catalog"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                withSuccess("[{\"code\":\"salary\",\"name\":\"工资\",\"classification\":\"SECRET\",\"description\":null}]", MediaType.APPLICATION_JSON)
            );

        assertThat(client.catalog()).containsExactly(new PlatformDataApiClient.CatalogEntry("salary", "工资", "SECRET", null, null, null));
    }

    @Test
    void metadataDictAndWriteForwardExpectedInternalUrlsAndHeaders() {
        server
            .expect(requestTo("http://dts-platform:8081/api/internal/metadata/v1/assets?keyword=hr&domain=org&dept=d1&maxLevel=INTERNAL&page=0&size=20"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-Service", "dts-dataservice"))
            .andExpect(header("X-DTS-Service-Token", "test-only-pairwise"))
            .andExpect(header("X-DTS-App-Code", "oa"))
            .andExpect(header("X-DTS-App-Max-Level", "INTERNAL"))
            .andRespond(withSuccess("{\"items\":[{\"id\":\"a1\"}],\"total\":1}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-platform:8081/api/internal/metadata/v1/assets/a1/columns?maxLevel=INTERNAL"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-App-Code", "oa"))
            .andRespond(withSuccess("{\"assetId\":\"a1\",\"items\":[{\"name\":\"col1\"}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-platform:8081/api/internal/dict/v1/codes"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-App-Code", "oa"))
            .andRespond(withSuccess("{\"items\":[{\"code\":\"gender\"}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo("http://dts-platform:8081/api/internal/dict/v1/codes/gender/items?includeDisabled=true"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-App-Code", "oa"))
            .andRespond(withSuccess("{\"code\":\"gender\",\"items\":[{\"value\":\"1\"}]}", MediaType.APPLICATION_JSON));
        server
            .expect(requestTo(BASE + "contract.summary/write"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("X-DTS-App-Code", "oa"))
            .andExpect(header("X-DTS-App-Max-Level", "INTERNAL"))
            .andExpect(content().json("{\"mode\":\"INSERT\",\"row\":{\"id\":1}}"))
            .andRespond(withSuccess("{\"code\":\"contract.summary\",\"affectedRows\":1}", MediaType.APPLICATION_JSON));

        assertThat(client.metadataAssets("hr", "org", "d1", "INTERNAL", 0, 20, "oa").payload()).containsEntry("total", 1);
        assertThat(client.metadataColumns("a1", "INTERNAL", "oa").payload()).containsEntry("assetId", "a1");
        assertThat(client.dictCodes(null, "oa").payload()).containsKey("items");
        assertThat(client.dictItems("gender", true, "oa").payload()).containsEntry("code", "gender");
        assertThat(
            client.write("contract.summary", "oa", "INTERNAL", "{\"mode\":\"INSERT\",\"row\":{\"id\":1}}".getBytes(StandardCharsets.UTF_8)).payload()
        ).containsEntry("affectedRows", 1);
        server.verify();
    }

    private static void assertUnavailable(Runnable call, String code) {
        assertThatThrownBy(call::run)
            .isInstanceOf(PlatformDataApiClient.PlatformUnavailable.class)
            .extracting(e -> ((PlatformDataApiClient.PlatformUnavailable) e).code())
            .isEqualTo(code);
    }
}
