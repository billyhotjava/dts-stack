package com.yuzhi.dts.platform.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.hamcrest.Matchers.startsWith;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.AirflowProperties;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;

class AirflowClientDagPagingTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private MockRestServiceServer server;
    private AirflowClient client;

    @BeforeEach
    void setUp() {
        AirflowProperties properties = new AirflowProperties();
        properties.setBaseUrl("http://airflow:8080");
        MockServerRestTemplateCustomizer customizer = new MockServerRestTemplateCustomizer();
        client = new AirflowClient(new RestTemplateBuilder(customizer), properties, mapper);
        server = customizer.getServer();
    }

    private void expectPage(int offset, int limit, int from, int to, int total) throws Exception {
        List<Map<String, Object>> dags = IntStream.range(from, to).mapToObj(i -> Map.<String, Object>of("dag_id", "dag_" + i)).toList();
        server
            .expect(requestTo(startsWith("http://airflow:8080/api/v1/dags")))
            .andExpect(method(HttpMethod.GET))
            .andExpect(queryParam("limit", String.valueOf(limit)))
            .andExpect(queryParam("offset", String.valueOf(offset)))
            .andRespond(
                withSuccess(mapper.writeValueAsString(Map.of("dags", dags, "total_entries", total)), MediaType.APPLICATION_JSON)
            );
    }

    @Test
    void listAllDagsPagesPastTheServerPageLimitWithoutGapsOrDuplicates() throws Exception {
        expectPage(0, 100, 0, 100, 230);
        expectPage(100, 100, 100, 200, 230);
        expectPage(200, 100, 200, 230, 230);

        Map<String, Object> result = client.listAllDags().orElseThrow();

        server.verify();
        List<?> dags = (List<?>) result.get("dags");
        assertThat(dags).hasSize(230);
        assertThat(dags.stream().map(dag -> ((Map<?, ?>) dag).get("dag_id")).distinct()).hasSize(230);
        assertThat(result.get("total_entries")).isEqualTo(230);
    }

    @Test
    void listDagsNeverRequestsMoreThanTheServerPageLimit() throws Exception {
        expectPage(0, 100, 0, 100, 150);
        expectPage(100, 50, 100, 150, 150);

        assertThat((List<?>) client.listDags(150).orElseThrow().get("dags")).hasSize(150);
        server.verify();
    }

    @Test
    void stopsWhenTheServerReturnsFewerEntriesThanReported() throws Exception {
        expectPage(0, 100, 0, 11, 11);

        assertThat((List<?>) client.listAllDags().orElseThrow().get("dags")).hasSize(11);
        server.verify();
    }

    @Test
    void aFailedPageYieldsNoPartialList() throws Exception {
        expectPage(0, 100, 0, 100, 150);
        server.expect(requestTo(startsWith("http://airflow:8080/api/v1/dags"))).andRespond(withServerError());

        assertThat(client.listAllDags()).isEmpty();
        server.verify();
    }
}
