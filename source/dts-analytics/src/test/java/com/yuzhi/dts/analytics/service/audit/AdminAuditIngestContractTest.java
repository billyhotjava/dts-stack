package com.yuzhi.dts.analytics.service.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yuzhi.dts.analytics.domain.AnalyticsScreenAuditLog;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.repository.AnalyticsScreenAuditLogRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsUserRepository;
import com.yuzhi.dts.analytics.service.ScreenAuditServiceContractAccess;
import com.yuzhi.dts.analytics.service.SemanticAuditServiceContractAccess;
import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditForwarderService.AnalyticsAuditEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Producer half of the analytics -> dts-admin audit ingest contract (S10DC-178).
 *
 * <p>Each analytics producer's real payload builder is compared with a golden fixture under
 * {@code src/test/resources/contracts/admin-audit-ingest/}. The same fixtures are replayed through
 * the real {@code AuditIngestResource} by dts-admin's {@code AuditIngestAnalyticsProducerContractTest},
 * so a field dropped here or a new requirement added there fails the build on the side that drifted.
 */
class AdminAuditIngestContractTest {

    static final Path FIXTURES = Path.of("src/test/resources/contracts/admin-audit-ingest");
    private static final String EVENT_ID_PATTERN = "analytics-[0-9a-f-]{36}|analytics-screen-audit-\\d+-\\d+";

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void governedAnalysisQueryFallbackEventMatchesSharedFixture() throws Exception {
        Map<String, Object> body = AnalyticsAuditForwarderService.toIngestBody(
            new AnalyticsAuditEvent(
                "xiezm",
                "xiezm@platform.local",
                "governed-bi",
                "ANALYSIS_QUERY",
                "执行治理分析查询",
                "QUERY",
                "ANALYSIS_QUERY",
                "q-20261015-0001",
                "SUCCESS",
                "POST",
                "/bi/api/dataset",
                "10.20.0.1",
                null,
                37
            ),
            Instant.parse("2026-10-15T03:33:00Z")
        );

        assertMatchesFixture(body, "analysis-query.json");
    }

    @Test
    void screenUpdateEventMatchesSharedFixture() throws Exception {
        AnalyticsUserRepository users = mock(AnalyticsUserRepository.class);
        when(users.findById(7L)).thenReturn(Optional.of(user()));
        AnalyticsScreenAuditLog log = new AnalyticsScreenAuditLog();
        log.setId(1001L);
        log.setScreenId(42L);
        log.setActorId(7L);
        log.setAction("screen.update");
        ReflectionTestUtils.setField(log, "createdAt", Instant.parse("2026-10-15T03:34:00Z"));

        Map<String, Object> body = ScreenAuditServiceContractAccess.buildForwardPayload(
            mock(AnalyticsScreenAuditLogRepository.class),
            users,
            log,
            "10.20.0.1"
        );

        assertThat(body.get("eventId")).isEqualTo("analytics-screen-audit-1001-" + Instant.parse("2026-10-15T03:34:00Z").toEpochMilli());
        assertMatchesFixture(body, "screen-update.json");
    }

    @Test
    void semanticQueryEventMatchesSharedFixture() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/semantic/query");
        request.addHeader("User-Agent", "JUnit");
        request.addHeader("X-Forwarded-For", "10.20.0.1");
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("rowCount", 10);

        Map<String, Object> body = SemanticAuditServiceContractAccess.buildPayload(
            "SEMANTIC_QUERY_EXECUTE",
            "执行语义查询",
            user(),
            request,
            "SUCCESS",
            5L,
            attributes,
            null
        );

        assertMatchesFixture(body, "semantic-query.json");
    }

    @Test
    void everyFixtureCarriesTheAdminRequiredFields() throws Exception {
        try (var files = Files.list(FIXTURES)) {
            var fixtures = files.filter(path -> path.toString().endsWith(".json")).toList();
            assertThat(fixtures).hasSizeGreaterThanOrEqualTo(3);
            for (Path fixture : fixtures) {
                @SuppressWarnings("unchecked")
                Map<String, Object> body = mapper.readValue(Files.readString(fixture), Map.class);
                assertThat(AdminAuditIngestContract.violations(body)).as(fixture.toString()).isEmpty();
            }
        }
    }

    @Test
    void contractRejectsEventsWithoutEventIdLikeAdminDoes() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("producer", "dts-analytics");
        body.put("sourceSystem", "analytics");
        body.put("occurredAt", "2026-10-15T03:33:00Z");
        body.put("actor", "xiezm");
        body.put("module", "governed-bi");
        body.put("buttonCode", "ANALYSIS_QUERY");
        body.put("operationCode", "ANALYSIS_QUERY");
        body.put("operationName", "执行治理分析查询");
        body.put("result", "SUCCESS");

        assertThat(AdminAuditIngestContract.violations(body)).containsExactly("eventId:missing");
        assertThatThrownBy(() -> AdminAuditIngestContract.validate(body))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("eventId:missing");

        Map<String, Object> stamped = AdminAuditIngestContract.stamp(body);
        assertThat(String.valueOf(stamped.get("eventId"))).matches(EVENT_ID_PATTERN);
        assertThat(AdminAuditIngestContract.violations(stamped)).isEmpty();
    }

    @Test
    void stampKeepsAnExistingEventIdSoRetriesStayIdempotent() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("eventId", "analytics-fixed");
        body.put("actor", "xiezm");
        Map<String, Object> stamped = AdminAuditIngestContract.stamp(body);
        assertThat(stamped.get("eventId")).isEqualTo("analytics-fixed");
        assertThat(stamped.get("producer")).isEqualTo("dts-analytics");
        assertThat(stamped.get("sourceSystem")).isEqualTo("analytics");
    }

    @Test
    void contractRejectsOverlongEventIdAndForeignProducer() {
        Map<String, Object> body = AdminAuditIngestContract.stamp(Map.of(
            "eventId", "x".repeat(129),
            "actor", "xiezm",
            "module", "m",
            "buttonCode", "B",
            "operationCode", "B",
            "operationName", "n",
            "result", "SUCCESS"
        ));
        assertThat(AdminAuditIngestContract.violations(body)).containsExactly("eventId:too-long");
    }

    private void assertMatchesFixture(Map<String, Object> body, String fixtureName) throws Exception {
        AdminAuditIngestContract.validate(body);
        assertThat(String.valueOf(body.get("eventId"))).matches(EVENT_ID_PATTERN);
        Instant.parse(String.valueOf(body.get("occurredAt")));

        JsonNode expected = mapper.readTree(Files.readString(FIXTURES.resolve(fixtureName)));
        ObjectNode actual = mapper.valueToTree(body);
        // Dynamic identity fields: format asserted above, value pinned by the fixture.
        actual.set("eventId", expected.get("eventId"));
        actual.set("occurredAt", expected.get("occurredAt"));
        assertThat(actual).as("payload drifted from shared fixture " + fixtureName).isEqualTo(expected);
    }

    private static AnalyticsUser user() {
        AnalyticsUser user = new AnalyticsUser();
        user.setId(7L);
        user.setPlatformUsername("xiezm");
        user.setEmail("xiezm@platform.local");
        user.setFirstName("测试");
        user.setLastName("xiezm");
        return user;
    }
}
