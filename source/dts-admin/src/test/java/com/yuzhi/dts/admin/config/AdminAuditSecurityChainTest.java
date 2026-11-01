package com.yuzhi.dts.admin.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.security.session.AdminSessionRegistry;
import com.yuzhi.dts.admin.service.audit.*;
import com.yuzhi.dts.admin.service.ops.OpsConfigService;
import com.yuzhi.dts.admin.web.filter.*;
import com.yuzhi.dts.admin.web.rest.OpsResource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tech.jhipster.config.JHipsterProperties;

@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = {AdminAuditSecurityChainTest.TestSecurity.class, AdminAuditSecurityChainTest.Beans.class})
@TestPropertySource(properties = "spring.security.oauth2.client.provider.oidc.issuer-uri=https://unused.invalid")
class AdminAuditSecurityChainTest {
    @Autowired WebApplicationContext context;
    @Autowired AuditV2Service audit;
    private MockMvc mvc;

    @BeforeEach void prepare() {
        reset(audit);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void methodSecurityDenialIsAuditedUnderTheAuthenticatedActor() throws Exception {
        mvc.perform(get("/api/admin/ops/configs").with(jwt().jwt(j -> j.subject("authadmin").claim("preferred_username", "authadmin"))
            .authorities(new SimpleGrantedAuthority("ROLE_AUTH_ADMIN")))).andExpect(status().isForbidden());
        var captured = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(audit).record(captured.capture());
        assertThat(captured.getValue().actorId()).isEqualTo("authadmin");
        assertThat(captured.getValue().result()).isEqualTo(AuditResultStatus.FAILED);
        assertThat(captured.getValue().metadata()).containsEntry("httpStatus", 403);
    }

    @Test
    void authorizedSysadminReadStillSucceedsAndIsAudited() throws Exception {
        mvc.perform(get("/api/admin/ops/configs").header("X-Audit-Silent", "true")
            .with(jwt().jwt(j -> j.subject("sysadmin").claim("preferred_username", "sysadmin"))
                .authorities(new SimpleGrantedAuthority("ROLE_SYS_ADMIN")))).andExpect(status().isOk());
        var captured = ArgumentCaptor.forClass(AuditActionRequest.class);
        verify(audit).record(captured.capture());
        assertThat(captured.getValue().actorId()).isEqualTo("sysadmin");
        assertThat(captured.getValue().result()).isEqualTo(AuditResultStatus.SUCCESS);
    }

    @Configuration
    @EnableWebSecurity
    static class TestSecurity extends SecurityConfiguration {
        TestSecurity() { super(new JHipsterProperties()); }
        @Bean @Override JwtDecoder jwtDecoder() { return mock(JwtDecoder.class); }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class Beans {
        @Bean AuditV2Service audit() { return mock(AuditV2Service.class); }
        @Bean SimpleMeterRegistry registry() { return new SimpleMeterRegistry(); }
        @Bean AdminAuditRequestFilter auditFilter(AuditV2Service audit, SimpleMeterRegistry metrics) {
            return new AdminAuditRequestFilter(audit, metrics);
        }
        @Bean SessionInactivityFilter sessionFilter() {
            return new SessionInactivityFilter(new ObjectMapper(), mock(AdminSessionRegistry.class));
        }
        @Bean OpsResource ops() {
            var service = mock(OpsConfigService.class);
            when(service.getConfigsByCategory()).thenReturn(Map.of("SYSTEM", List.of()));
            return new OpsResource(service);
        }
        @Bean ClientRegistrationRepository clients() {
            var client = ClientRegistration.withRegistrationId("test").clientId("test")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://unused.invalid/authorize").tokenUri("https://unused.invalid/token")
                .build();
            return new InMemoryClientRegistrationRepository(client);
        }
    }
}
