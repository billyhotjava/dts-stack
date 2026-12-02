package com.yuzhi.dts.dataservice.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.access.AccessCache.AppAccess;
import com.yuzhi.dts.dataservice.access.AccessModels.TokenAccess;
import com.yuzhi.dts.dataservice.audit.AuditActions;
import com.yuzhi.dts.dataservice.audit.AuditEventWriter;
import com.yuzhi.dts.dataservice.audit.AuditEventWriter.AuditEvent;
import jakarta.servlet.FilterChain;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class OpenApiAccessFilterTest {

    private static final Instant NOW = Instant.parse("2026-11-16T02:00:00Z");
    private static final String TOKEN = "dtsmdm_test-token";
    private static final UUID APP_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final ObjectMapper mapper = new ObjectMapper();
    private AccessCache cache;
    private AppRateLimiter limiter;
    private CallCounter counter;
    private AuditEventWriter audit;
    private OpenApiAccessFilter filter;

    @BeforeEach
    void setUp() {
        cache = mock(AccessCache.class);
        limiter = new AppRateLimiter();
        counter = mock(CallCounter.class);
        audit = mock(AuditEventWriter.class);
        filter = new OpenApiAccessFilter(cache, limiter, counter, audit, mapper, Clock.fixed(NOW, ZoneOffset.UTC));
        when(cache.resolve(anyString())).thenReturn(Optional.empty());
    }

    @Test
    void pingNeedsNoToken() throws Exception {
        MockHttpServletRequest request = get("/openapi/mdm/v1/ping", null, "1.2.3.4");
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
        verify(audit, never()).record(any());
    }

    @Test
    void unknownPathIs404WithoutAuth() throws Exception {
        MockHttpServletResponse response = run(get("/openapi/mdm/v1/secrets", null, "10.1.2.3"));
        assertError(response, 404, "NOT_FOUND");
    }

    @Test
    void missingOrUnknownTokenIs401AndAudited() throws Exception {
        assertError(run(get("/openapi/mdm/v1/depts", null, "10.1.2.3")), 401, "TOKEN_INVALID");
        assertError(run(get("/openapi/mdm/v1/depts", "Bearer nope", "10.1.2.3")), 401, "TOKEN_INVALID");
        ArgumentCaptor<AuditEvent> events = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, org.mockito.Mockito.times(2)).record(events.capture());
        AuditEvent event = events.getValue();
        assertThat(event.action()).isEqualTo(AuditActions.OPEN_MDM_QUERY);
        assertThat(event.actor()).isEqualTo(AuditActions.OPEN_API_ACTOR);
        assertThat(event.success()).isFalse();
        assertThat(event.details()).containsEntry("errorCode", "TOKEN_INVALID");
        assertThat(event.targetIp()).isNotBlank();
        assertThat(event.affectedFeature()).isEqualTo("外部应用 / mdm.depts");
        assertThat(event.errorReason()).isEqualTo("TOKEN_INVALID: 无效令牌或令牌已过期");
        assertThat(event.toString()).doesNotContain("nope");
        verify(counter, never()).record(any(), anyString(), anyBoolean());
    }

    @Test
    void revokedExpiredOrDisabledTokensAre401() throws Exception {
        for (AppAccess access : List.of(
            access(true, NOW.plusSeconds(60), "ACTIVE", null, Set.of(ApiCodes.MDM_DEPTS)),
            access(false, NOW.minusSeconds(1), "ACTIVE", null, Set.of(ApiCodes.MDM_DEPTS)),
            access(false, NOW.plusSeconds(60), "DISABLED", null, Set.of(ApiCodes.MDM_DEPTS))
        )) {
            when(cache.resolve(TokenCodec.sha256Hex(TOKEN))).thenReturn(Optional.of(access));
            assertError(run(get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.1.2.3")), 401, "TOKEN_INVALID");
        }
    }

    @Test
    void ipOutsideAllowlistIs403() throws Exception {
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of(ApiCodes.MDM_DEPTS)));
        assertError(run(get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.9.9.9")), 403, "IP_NOT_ALLOWED");
        verify(counter).record(APP_ID, ApiCodes.MDM_DEPTS, true);
    }

    @Test
    void forwardedHeaderDecidesClientIp() throws Exception {
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of(ApiCodes.MDM_DEPTS)));
        MockHttpServletRequest request = get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "172.20.0.5");
        request.addHeader("X-Forwarded-For", "10.1.2.3");
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void ungrantedApiIs403() throws Exception {
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of(ApiCodes.MDM_DEPTS)));
        assertError(run(get("/openapi/mdm/v1/users", "Bearer " + TOKEN, "10.1.2.3")), 403, "API_NOT_AUTHORIZED");
    }

    @Test
    void optionalCapReturns429OnlyWhenSet() throws Exception {
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of(ApiCodes.MDM_DEPTS)));
        for (int i = 0; i < 50; i++) {
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.1.2.3"), new MockHttpServletResponse(), chain);
            assertThat(chain.getRequest()).isNotNull();
        }
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", 1, Set.of(ApiCodes.MDM_DEPTS)));
        filter.doFilter(get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.1.2.3"), new MockHttpServletResponse(), new MockFilterChain());
        assertError(run(get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.1.2.3")), 429, "RATE_LIMITED");
    }

    @Test
    void successPassesThroughAndIsCountedAndAudited() throws Exception {
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of(ApiCodes.MDM_DEPTS, ApiCodes.MDM_USERS)));
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletRequest request = get("/openapi/mdm/v1/users", "Bearer " + TOKEN, "10.1.2.3");
        request.setLocalAddr("10.88.0.12");
        request.setQueryString("status=1");
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
        verify(counter).record(APP_ID, ApiCodes.MDM_USERS, false);
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).record(event.capture());
        assertThat(event.getValue().success()).isTrue();
        assertThat(event.getValue().targetId()).isEqualTo("oa");
        assertThat(event.getValue().clientIp()).isEqualTo("10.1.2.3");
        assertThat(event.getValue().targetIp()).isEqualTo("10.88.0.12");
        assertThat(event.getValue().affectedFeature()).isEqualTo("外部应用 / mdm.users");
        assertThat(event.getValue().errorReason()).isNull();
        assertThat(event.getValue().requestUri()).isEqualTo("/openapi/mdm/v1/users?status=1");
    }

    @Test
    void storeOutageIs503WithoutInternals() throws Exception {
        when(cache.resolve(anyString())).thenThrow(new DataAccessResourceFailureException("pg down at 10.0.0.9"));
        MockHttpServletResponse response = run(get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.1.2.3"));
        assertError(response, 503, "SERVICE_UNAVAILABLE");
        assertThat(response.getContentAsString()).doesNotContain("pg down").doesNotContain("Exception");
    }

    @Test
    void nonGetIs405() throws Exception {
        MockHttpServletRequest request = get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.1.2.3");
        request.setMethod("POST");
        assertError(run(request), 405, "METHOD_NOT_ALLOWED");
    }

    @Test
    void dataApiNeedsItsOwnGrantAndPost() throws Exception {
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of(ApiCodes.MDM_USERS)));
        MockHttpServletRequest call = get("/openapi/data/v1/contract.summary", "Bearer " + TOKEN, "10.1.2.3");
        call.setMethod("POST");
        assertError(run(call), 403, "API_NOT_AUTHORIZED");

        MockHttpServletResponse wrongMethod = run(get("/openapi/data/v1/contract.summary", "Bearer " + TOKEN, "10.1.2.3"));
        assertError(wrongMethod, 405, "METHOD_NOT_ALLOWED");
        assertThat(wrongMethod.getHeader("Allow")).isEqualTo("POST");
        assertError(run(get("/openapi/data/v1/bad%20code", null, "10.1.2.3")), 404, "NOT_FOUND");
    }

    @Test
    void grantedDataApiAndBatchPassWithTheAppAttachedAndAreAuditedAsDataQueries() throws Exception {
        AppAccess access = access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of("data.contract.summary"));
        allow(access);
        for (String path : List.of("/openapi/data/v1/contract.summary", "/openapi/data/v1/contract.summary/batch")) {
            MockHttpServletRequest request = get(path, "Bearer " + TOKEN, "10.1.2.3");
            request.setMethod("POST");
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, new MockHttpServletResponse(), chain);
            assertThat(chain.getRequest()).isNotNull();
            assertThat(request.getAttribute(OpenApiAccessFilter.ACCESS_ATTRIBUTE)).isSameAs(access);
        }
        verify(counter, org.mockito.Mockito.times(2)).record(APP_ID, "data.contract.summary", false);
        ArgumentCaptor<AuditEvent> events = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, org.mockito.Mockito.times(2)).record(events.capture());
        assertThat(events.getAllValues()).allSatisfy(e -> assertThat(e.action()).isEqualTo(AuditActions.OPEN_DATA_QUERY));
    }

    @Test
    void metadataAndDictRoutesEnforceGrantsAndGetMethod() throws Exception {
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of(ApiCodes.METADATA_ASSETS, ApiCodes.DICT_ITEMS)));
        for (String path : List.of("/openapi/metadata/v1/assets", "/openapi/dict/v1/codes/gender/items")) {
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(get(path, "Bearer " + TOKEN, "10.1.2.3"), new MockHttpServletResponse(), chain);
            assertThat(chain.getRequest()).isNotNull();
        }
        assertError(run(get("/openapi/metadata/v1/assets/asset-1/columns", "Bearer " + TOKEN, "10.1.2.3")), 403, "API_NOT_AUTHORIZED");
        assertError(run(get("/openapi/dict/v1/codes", "Bearer " + TOKEN, "10.1.2.3")), 403, "API_NOT_AUTHORIZED");
        assertError(run(get("/openapi/metadata/v1/assets/bad%20id/columns", "Bearer " + TOKEN, "10.1.2.3")), 404, "NOT_FOUND");
    }

    @Test
    void dataWriteRouteRequiresExplicitWriteGrant() throws Exception {
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of("data.contract.summary")));
        MockHttpServletRequest writeReq = get("/openapi/data/v1/contract.summary/write", "Bearer " + TOKEN, "10.1.2.3");
        writeReq.setMethod("POST");
        assertError(run(writeReq), 403, "FORBIDDEN");

        TokenAccess token = new TokenAccess(UUID.randomUUID(), APP_ID, "oa", "办公系统", "ACTIVE", null, null, NOW.plusSeconds(60), false);
        allow(new AppAccess(token, List.of(Cidr.parse("10.1.2.0/24")), Set.of("data.contract.summary"), List.of(), Set.of("data.contract.summary")));
        MockHttpServletRequest allowedWrite = get("/openapi/data/v1/contract.summary/write", "Bearer " + TOKEN, "10.1.2.3");
        allowedWrite.setMethod("POST");
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(allowedWrite, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void unknownRoute404EmitsStructuredAuditWithSixElements() throws Exception {
        MockHttpServletRequest request = get("/openapi/mdm/v1/secrets", null, "10.1.2.3");
        request.setLocalAddr("10.88.0.12");
        MockHttpServletResponse response = run(request);
        assertError(response, 404, "NOT_FOUND");

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).record(captor.capture());
        AuditEvent event = captor.getValue();
        assertThat(event.success()).isFalse();
        assertThat(event.clientIp()).isEqualTo("10.1.2.3");
        assertThat(event.targetIp()).isEqualTo("10.88.0.12");
        assertThat(event.affectedFeature()).contains("/openapi/mdm/v1/secrets");
        assertThat(event.errorReason()).contains("UNKNOWN_ROUTE");
        assertThat(event.details()).containsEntry("httpStatus", 404).containsEntry("errorCode", "UNKNOWN_ROUTE");
    }

    @Test
    void methodMismatch405EmitsStructuredAudit() throws Exception {
        MockHttpServletRequest request = get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.1.2.4");
        request.setMethod("POST");
        request.setLocalAddr("10.88.0.13");
        MockHttpServletResponse response = run(request);
        assertError(response, 405, "METHOD_NOT_ALLOWED");

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).record(captor.capture());
        AuditEvent event = captor.getValue();
        assertThat(event.success()).isFalse();
        assertThat(event.clientIp()).isEqualTo("10.1.2.4");
        assertThat(event.targetIp()).isEqualTo("10.88.0.13");
        assertThat(event.affectedFeature()).isEqualTo("外部应用 / mdm.depts");
        assertThat(event.errorReason()).contains("METHOD_NOT_ALLOWED");
        assertThat(event.details()).containsEntry("httpStatus", 405).containsEntry("errorCode", "METHOD_NOT_ALLOWED");
    }

    @Test
    void tokenStoreOutage503EmitsStructuredAuditWithoutLeakingInternals() throws Exception {
        when(cache.resolve(anyString())).thenThrow(new DataAccessResourceFailureException("pg down at 10.0.0.9"));
        MockHttpServletRequest request = get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.1.2.5");
        request.setLocalAddr("10.88.0.14");
        MockHttpServletResponse response = run(request);
        assertError(response, 503, "SERVICE_UNAVAILABLE");

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).record(captor.capture());
        AuditEvent event = captor.getValue();
        assertThat(event.success()).isFalse();
        assertThat(event.clientIp()).isEqualTo("10.1.2.5");
        assertThat(event.targetIp()).isEqualTo("10.88.0.14");
        assertThat(event.affectedFeature()).isEqualTo("外部应用 / mdm.depts");
        assertThat(event.errorReason()).contains("SERVICE_UNAVAILABLE").doesNotContain("pg down");
        assertThat(event.details()).containsEntry("httpStatus", 503).containsEntry("errorCode", "SERVICE_UNAVAILABLE");
    }

    @Test
    void uncaughtExceptionFromChain500EmitsStructuredAuditAndRethrows() {
        allow(access(false, NOW.plusSeconds(60), "ACTIVE", null, Set.of(ApiCodes.MDM_DEPTS)));
        MockHttpServletRequest request = get("/openapi/mdm/v1/depts", "Bearer " + TOKEN, "10.1.2.6");
        request.setLocalAddr("10.88.0.15");
        RuntimeException boom = new IllegalStateException("internal jdbc detail");

        assertThatThrownBy(() ->
            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
                throw boom;
            })
        ).isSameAs(boom);

        verify(counter).record(APP_ID, ApiCodes.MDM_DEPTS, true);
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).record(captor.capture());
        AuditEvent event = captor.getValue();
        assertThat(event.success()).isFalse();
        assertThat(event.clientIp()).isEqualTo("10.1.2.6");
        assertThat(event.targetIp()).isEqualTo("10.88.0.15");
        assertThat(event.affectedFeature()).isEqualTo("外部应用 / mdm.depts");
        assertThat(event.errorReason()).contains("UNHANDLED_EXCEPTION").doesNotContain("internal jdbc detail");
        assertThat(event.details())
            .containsEntry("httpStatus", 500)
            .containsEntry("errorCode", "UNHANDLED_EXCEPTION");
    }

    private void allow(AppAccess access) {
        when(cache.resolve(TokenCodec.sha256Hex(TOKEN))).thenReturn(Optional.of(access));
    }

    private static AppAccess access(boolean revoked, Instant expiresAt, String status, Integer qps, Set<String> grants) {
        TokenAccess token = new TokenAccess(UUID.randomUUID(), APP_ID, "oa", "办公系统", status, qps, null, expiresAt, revoked);
        return new AppAccess(token, List.of(Cidr.parse("10.1.2.0/24")), grants, List.of());
    }

    private MockHttpServletResponse run(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = (req, res) -> {
            throw new AssertionError("chain must not run");
        };
        filter.doFilter(request, response, chain);
        return response;
    }

    private void assertError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        JsonNode body = mapper.readTree(response.getContentAsByteArray());
        assertThat(body.get("status").asInt()).isEqualTo(-1);
        assertThat(body.get("code").asText()).isEqualTo(code);
        assertThat(body.get("data").isNull()).isTrue();
        assertThat(body.get("message").asText()).isNotBlank();
    }

    private static MockHttpServletRequest get(String path, String authorization, String remoteAddr) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRemoteAddr(remoteAddr);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        return request;
    }
}
