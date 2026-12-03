package com.yuzhi.dts.admin.config;

import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.security.AuthoritiesConstants;
import com.yuzhi.dts.admin.security.session.AdminSessionRegistry;
import com.yuzhi.dts.admin.service.audit.AuditV2Service;
import com.yuzhi.dts.admin.web.filter.AdminAuditRequestFilter;
import com.yuzhi.dts.admin.web.filter.SessionInactivityFilter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tech.jhipster.config.JHipsterProperties;

@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(
    classes = { AdminKeycloakSecurityPolicyAccessTest.TestSecurity.class, AdminKeycloakSecurityPolicyAccessTest.Beans.class }
)
@TestPropertySource(properties = "spring.security.oauth2.client.provider.oidc.issuer-uri=https://unused.invalid")
class AdminKeycloakSecurityPolicyAccessTest {

    @Autowired
    WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    @DisplayName("GAP-23: /api/keycloak/realm/security-policy allows SYS_ADMIN and AUTH_ADMIN while keeping /api/keycloak/** SYS_ADMIN-only")
    void realmSecurityPolicyAllowsSysAdminAndAuthAdminOnly() throws Exception {
        // Unauthenticated -> 401
        mvc.perform(get("/api/keycloak/realm/security-policy")).andExpect(status().isUnauthorized());
        mvc
            .perform(put("/api/keycloak/realm/security-policy").contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isUnauthorized());

        // SYS_ADMIN -> 200 on GET and PUT
        mvc
            .perform(
                get("/api/keycloak/realm/security-policy")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("sysadmin").claim("preferred_username", "sysadmin"))
                            .authorities(new SimpleGrantedAuthority(AuthoritiesConstants.SYS_ADMIN))
                    )
            )
            .andExpect(status().isOk());
        mvc
            .perform(
                put("/api/keycloak/realm/security-policy")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"useBaseline\":true}")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("sysadmin").claim("preferred_username", "sysadmin"))
                            .authorities(new SimpleGrantedAuthority(AuthoritiesConstants.SYS_ADMIN))
                    )
            )
            .andExpect(status().isOk());

        // AUTH_ADMIN -> 200 on GET and PUT /api/keycloak/realm/security-policy
        mvc
            .perform(
                get("/api/keycloak/realm/security-policy")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("authadmin").claim("preferred_username", "authadmin"))
                            .authorities(new SimpleGrantedAuthority(AuthoritiesConstants.AUTH_ADMIN))
                    )
            )
            .andExpect(status().isOk());
        mvc
            .perform(
                put("/api/keycloak/realm/security-policy")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"useBaseline\":true}")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("authadmin").claim("preferred_username", "authadmin"))
                            .authorities(new SimpleGrantedAuthority(AuthoritiesConstants.AUTH_ADMIN))
                    )
            )
            .andExpect(status().isOk());

        // AUDITOR_ADMIN -> 403 on GET and PUT /api/keycloak/realm/security-policy
        mvc
            .perform(
                get("/api/keycloak/realm/security-policy")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("auditadmin").claim("preferred_username", "auditadmin"))
                            .authorities(new SimpleGrantedAuthority(AuthoritiesConstants.AUDITOR_ADMIN))
                    )
            )
            .andExpect(status().isForbidden());
        mvc
            .perform(
                put("/api/keycloak/realm/security-policy")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"useBaseline\":true}")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("auditadmin").claim("preferred_username", "auditadmin"))
                            .authorities(new SimpleGrantedAuthority(AuthoritiesConstants.AUDITOR_ADMIN))
                    )
            )
            .andExpect(status().isForbidden());

        // Other /api/keycloak/** endpoints remain SYS_ADMIN-only (AUTH_ADMIN -> 403, SYS_ADMIN -> 200)
        mvc
            .perform(
                get("/api/keycloak/users")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("authadmin").claim("preferred_username", "authadmin"))
                            .authorities(new SimpleGrantedAuthority(AuthoritiesConstants.AUTH_ADMIN))
                    )
            )
            .andExpect(status().isForbidden());
        mvc
            .perform(
                get("/api/keycloak/users")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("sysadmin").claim("preferred_username", "sysadmin"))
                            .authorities(new SimpleGrantedAuthority(AuthoritiesConstants.SYS_ADMIN))
                    )
            )
            .andExpect(status().isOk());
    }

    @Configuration
    @EnableWebSecurity
    static class TestSecurity extends SecurityConfiguration {

        TestSecurity() {
            super(new JHipsterProperties());
        }

        @Bean
        @Override
        JwtDecoder jwtDecoder() {
            return mock(JwtDecoder.class);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class Beans {

        @Bean
        AuditV2Service audit() {
            return mock(AuditV2Service.class);
        }

        @Bean
        SimpleMeterRegistry registry() {
            return new SimpleMeterRegistry();
        }

        @Bean
        AdminAuditRequestFilter auditFilter(AuditV2Service audit, SimpleMeterRegistry metrics) {
            return new AdminAuditRequestFilter(audit, metrics);
        }

        @Bean
        SessionInactivityFilter sessionFilter() {
            return new SessionInactivityFilter(new ObjectMapper(), mock(AdminSessionRegistry.class));
        }

        @Bean
        StubKeycloakController stubKeycloakController() {
            return new StubKeycloakController();
        }

        @Bean
        ClientRegistrationRepository clients() {
            ClientRegistration client = ClientRegistration.withRegistrationId("test")
                .clientId("test")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri("https://unused.invalid/authorize")
                .tokenUri("https://unused.invalid/token")
                .build();
            return new InMemoryClientRegistrationRepository(client);
        }
    }

    @RestController
    static class StubKeycloakController {

        @GetMapping("/api/keycloak/realm/security-policy")
        Map<String, Object> getPolicy() {
            return Map.of("status", "ok");
        }

        @PutMapping("/api/keycloak/realm/security-policy")
        Map<String, Object> updatePolicy(@RequestBody(required = false) Map<String, Object> body) {
            return Map.of("status", "updated");
        }

        @GetMapping("/api/keycloak/users")
        Map<String, Object> users() {
            return Map.of("users", java.util.List.of());
        }
    }
}
