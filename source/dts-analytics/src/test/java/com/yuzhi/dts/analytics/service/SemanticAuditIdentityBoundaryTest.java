package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.yuzhi.dts.analytics.domain.AnalyticsUser;
import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditOutboxService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

class SemanticAuditIdentityBoundaryTest {

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    @ParameterizedTest
    @ValueSource(strings = {"wrong-method", "wrong-path", "no-request", "unknown-service", "missing-role", "unauthenticated", "inactive-user"})
    void incompleteAuthenticationNeverBecomesTheSemanticPublishSystemActor(String scenario) {
        var outbox = mock(AnalyticsAuditOutboxService.class);
        var audit = new SemanticAuditService(outbox);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/semantic/publish");
        Object principal = "unknown-service".equals(scenario) ? "dts-unknown" : "dts-platform";
        if ("inactive-user".equals(scenario)) {
            var user = new AnalyticsUser();
            user.setPlatformUsername("disabled-user");
            user.setActive(false);
            principal = user;
        }
        var authorities = List.of(new SimpleGrantedAuthority(
            "missing-role".equals(scenario) ? "ROLE_ANALYTICS_USER" : "ROLE_ANALYTICS_SERVICE"
        ));
        var authentication = "unauthenticated".equals(scenario)
            ? UsernamePasswordAuthenticationToken.unauthenticated(principal, null)
            : UsernamePasswordAuthenticationToken.authenticated(principal, null, authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        if ("wrong-method".equals(scenario)) request.setMethod("GET");
        if ("wrong-path".equals(scenario)) request.setRequestURI("/api/internal/screens");
        audit.record("SEMANTIC_CONTRACT_PUBLISH", "同步语义模型", null,
            "no-request".equals(scenario) ? null : request, "SUCCESS", 42L, Map.of(), null);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captured = ArgumentCaptor.forClass(Map.class);
        verify(outbox).enqueue(eq("semantic"), captured.capture());
        assertThat(captured.getValue()).containsEntry("actor", "anonymous");
    }
}
