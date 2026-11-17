package com.yuzhi.dts.ingestion.security;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.ingestion.config.IngestionProperties;
import com.yuzhi.dts.ingestion.service.IngestionFactsService;
import com.yuzhi.dts.ingestion.web.rest.ModelInputFactsInternalResource;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = ModelInputFactsAuthorizationTest.Config.class)
class ModelInputFactsAuthorizationTest {
    private static final String PLATFORM_TOKEN = "platform-model-input-test-token-20261117";
    @Autowired private ModelInputFactsInternalResource resource;
    @Autowired private IngestionFactsService facts;

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean IngestionFactsService facts() { return mock(IngestionFactsService.class); }
        @Bean ModelInputFactsInternalResource resource(IngestionFactsService facts) { return new ModelInputFactsInternalResource(facts); }
    }
    @AfterEach void cleanup() { SecurityContextHolder.clearContext(); reset(facts); }

    private void authenticate(String method, String path, String service, String token, boolean forwarded) throws Exception {
        SecurityContextHolder.clearContext();
        var properties = new IngestionProperties();
        properties.setTrustedServiceTokens(Map.of("dts-platform", PLATFORM_TOKEN, "dts-airflow", "airflow-model-input-test-token-20261117"));
        var request = new MockHttpServletRequest(method, path);
        request.addHeader("X-DTS-Service", service);
        request.addHeader("X-DTS-Service-Token", token);
        if (forwarded) {
            request.addHeader("X-DTS-User", "alice");
            request.addHeader("X-DTS-Roles", "ROLE_ADMIN");
        }
        new ServiceDependencyAuthenticationFilter(properties).doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
    }

    @Test void platformSystemCredentialCanReadFactsWithoutReceivingAdministratorAuthority() throws Exception {
        authenticate("GET", "/internal/modeling/input-facts/7", "dts-platform", PLATFORM_TOKEN, false);
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        assertThat(authentication.getName()).isEqualTo("service:dts-platform");
        assertThat(authentication.getAuthorities()).extracting("authority").containsExactly("ROLE_SERVICE_DTS_PLATFORM");
        resource.get(7);
        verify(facts).get(7, null);
    }

    @Test void systemFactsRouteRejectsWrongMethodsCredentialsAndForwardedIdentities() throws Exception {
        for (var request : List.of(
            new String[]{"POST", "/internal/modeling/input-facts/7", "dts-platform", PLATFORM_TOKEN},
            new String[]{"GET", "/internal/modeling/input-facts/0", "dts-platform", PLATFORM_TOKEN},
            new String[]{"GET", "/internal/modeling/input-facts/7", "dts-platform", "wrong-token"},
            new String[]{"GET", "/internal/modeling/input-facts/7", "dts-airflow", "airflow-model-input-test-token-20261117"})) {
            authenticate(request[0], request[1], request[2], request[3], false);
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }
        authenticate("GET", "/internal/modeling/input-facts/7", "dts-platform", PLATFORM_TOKEN, true);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verifyNoInteractions(facts);
    }

    @Test void ordinaryUsersAndForwardedAdministratorsCannotUseTheSystemEndpoint() throws Exception {
        authenticate("GET", "/api/ingestion/tasks/7/facts", "dts-platform", PLATFORM_TOKEN, true);
        assertThatThrownBy(() -> resource.get(7)).isInstanceOf(AccessDeniedException.class);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "alice", "n/a", List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
        assertThatThrownBy(() -> resource.get(7)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(facts);
    }
}
