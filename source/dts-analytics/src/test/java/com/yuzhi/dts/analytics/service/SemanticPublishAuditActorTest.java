package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.audit.AdminAuditIngestContract;
import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditOutboxService;
import com.yuzhi.dts.analytics.web.filter.AnalyticsAuthenticationFilter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

/** S10DC-144: exercise real service authentication before constructing an audit event. */
class SemanticPublishAuditActorTest {

    private static final String TOKEN = "test-only-platform-semantic-publish-token";
    private static final String ACTION = "SEMANTIC_CONTRACT_PUBLISH";

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void authenticatedBackgroundPublishMatchesTheSharedConsumerContract() throws Exception {
        Map<String, Object> body = publish(TOKEN, "dts-platform", ACTION, null, false);
        Map<String, Object> fixture = new ObjectMapper().readValue(
            Files.readString(Path.of("src/test/resources/contracts/admin-audit-ingest/system/semantic-publish.json")),
            new TypeReference<>() {}
        );
        for (String key : new String[] {"producer", "sourceSystem", "actor", "actorName", "buttonCode", "operationCode", "result"}) {
            assertThat(body.get(key)).as(key).isEqualTo(fixture.get(key));
        }
        assertThat(AdminAuditIngestContract.violations(body)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"wrong-token,dts-platform", "test-only-platform-semantic-publish-token,dts-unknown"})
    void untrustedServiceHeadersCannotAcquireTheSystemActor(String token, String service) throws Exception {
        assertThat(publish(token, service, ACTION, null, false)).containsEntry("actor", "anonymous");
    }

    @Test
    void aTrustedServiceCannotClaimThisActorForAnUnrelatedAction() throws Exception {
        assertThat(publish(TOKEN, "dts-platform", "SEMANTIC_QUERY_EXECUTE", null, false))
            .containsEntry("actor", "anonymous");
    }

    @Test
    void aLoggedInUserWithAServiceRoleStillHasTheirRealIdentity() throws Exception {
        AnalyticsUser user = new AnalyticsUser();
        user.setId(7L);
        user.setActive(true);
        user.setPlatformUsername("xiezm");
        user.setEmail("xiezm@platform.local");
        assertThat(publish("wrong-token", "dts-platform", ACTION, user, true))
            .containsEntry("actor", "xiezm");
    }

    @Test
    void failedBackgroundPublishesUseTheSameAuthenticatedIdentity() throws Exception {
        assertThat(publish(TOKEN, "dts-platform", ACTION, null, true))
            .containsEntry("actor", "_system:semantic-publish")
            .containsEntry("result", "FAIL");
    }

    private Map<String, Object> publish(String token, String declaredService, String action, AnalyticsUser user, boolean failure)
        throws Exception {
        AnalyticsSessionService sessions = mock(AnalyticsSessionService.class);
        when(sessions.resolveUser(any())).thenReturn(Optional.ofNullable(user));
        AnalyticsAuditOutboxService outbox = mock(AnalyticsAuditOutboxService.class);
        SemanticAuditService audit = new SemanticAuditService(outbox);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/semantic/publish");
        request.addHeader("X-DTS-Service", declaredService);
        request.addHeader("X-DTS-Service-Token", token);
        request.addHeader("X-DTS-Roles", "ANALYTICS_SERVICE");
        new AnalyticsAuthenticationFilter(sessions, TOKEN).doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            if (failure) {
                audit.logFailure(action, "同步语义模型", null, request, 42L, Map.of(), "publish failed");
            } else {
                audit.logSuccess(action, "同步语义模型", null, request, 42L, Map.of());
            }
        });
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(outbox).enqueue(eq("semantic"), payload.capture());
        return payload.getValue();
    }
}
