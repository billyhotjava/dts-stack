package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import com.yuzhi.dts.platform.config.DtsIngestionProperties;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

class OdsIngestionObservationClientTest {
    private final UUID id=UUID.randomUUID();
    private OdsIngestionEvidenceClient client;
    private MockRestServiceServer server;
    @BeforeEach void prepare() {
        var properties=new DtsIngestionProperties();
        properties.setBaseUrl("http://ingestion.test");properties.setServiceToken("test-token");
        client=new OdsIngestionEvidenceClient(properties,new RestTemplateBuilder());
        server=MockRestServiceServer.bindTo((RestTemplate)ReflectionTestUtils.getField(client,"http")).build();
    }
    private List<OdsIngestionEvidenceClient.ObservationScope> scopes() {
        return List.of(new OdsIngestionEvidenceClient.ObservationScope(id,id,"dev",null));
    }
    @Test void readsOneServiceAuthenticatedBatchWithAnExplicitNoDataResult() {
        server.expect(requestTo("http://ingestion.test/api/ingestion/internal/ods-maintenance/observations"))
            .andExpect(method(HttpMethod.POST)).andExpect(header("X-DTS-Service","dts-platform"))
            .andExpect(header("X-DTS-Service-Token","test-token"))
            .andExpect(headerDoesNotExist("X-DTS-User"))
            .andRespond(withSuccess("[{\"scopeId\":\""+id+"\",\"task\":null,\"latest\":null,\"physical\":null}]",MediaType.APPLICATION_JSON));
        assertThat(client.observations(scopes())).contains(id.toString());server.verify();
    }
    @Test void partialResponseCannotBecomeNoData() {
        server.expect(anything()).andRespond(withSuccess("[]",MediaType.APPLICATION_JSON));
        assertThatThrownBy(()->client.observations(scopes())).isInstanceOf(RestClientException.class);
    }
    @Test void serviceFailurePropagatesToTheReadOrAdmissionBoundary() {
        server.expect(anything()).andRespond(withServerError());
        assertThatThrownBy(()->client.observations(scopes())).isInstanceOf(RestClientException.class);
    }
    @Test void noModelsNeedNoRemoteRequestAndOversizedWindowsAreRejected() {
        assertThat(client.observations(List.of())).isEqualTo("[]");
        assertThatThrownBy(()->client.observations(Collections.nCopies(501,scopes().getFirst())))
            .isInstanceOf(IllegalArgumentException.class);
        server.verify();
    }
}
