package com.yuzhi.dts.admin.config;

import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.security.AdminInboundServiceAuthenticator;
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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tech.jhipster.config.JHipsterProperties;

@ExtendWith(SpringExtension.class)
@WebAppConfiguration
@ContextConfiguration(classes = { AdminMetricsSecurityTest.TestSecurity.class, AdminMetricsSecurityTest.Beans.class })
@TestPropertySource(properties = "spring.security.oauth2.client.provider.oidc.issuer-uri=https://unused.invalid")
class AdminMetricsSecurityTest {

    private static final String VALID_TOKEN = "platform-to-admin-metrics-secret-token-0123456789";

    @Autowired
    WebApplicationContext context;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    @DisplayName("GAP-22: /management/metrics/** 保持鉴权，允许合法内部服务令牌只读访问且不放宽其他端点")
    void managementMetricsRequiresValidInternalServiceTokenOrTriadRole() throws Exception {
        // Unauthenticated is rejected (never permitAll)
        mvc.perform(get("/management/metrics")).andExpect(status().isUnauthorized());
        mvc.perform(get("/management/metrics/jvm.memory.used")).andExpect(status().isUnauthorized());

        // Invalid token or untrusted service is rejected
        mvc
            .perform(
                get("/management/metrics/jvm.memory.used")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", "wrong-token-value-0000000000000000000000")
            )
            .andExpect(status().isUnauthorized());
        mvc
            .perform(
                get("/management/metrics/jvm.memory.used")
                    .header("X-DTS-Service", "dts-unknown")
                    .header("X-DTS-Service-Token", VALID_TOKEN)
            )
            .andExpect(status().isUnauthorized());

        // Valid internal service headers can read /management/metrics and /management/metrics/**
        mvc
            .perform(
                get("/management/metrics")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", VALID_TOKEN)
            )
            .andExpect(status().isOk());
        mvc
            .perform(
                get("/management/metrics/jvm.memory.used")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", VALID_TOKEN)
            )
            .andExpect(status().isOk());

        // Internal service headers must NOT unlock non-metrics actuator endpoints, write methods, or admin APIs
        mvc
            .perform(
                get("/management/env")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", VALID_TOKEN)
            )
            .andExpect(status().isUnauthorized());
        mvc
            .perform(
                post("/management/metrics/jvm.memory.used")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", VALID_TOKEN)
            )
            .andExpect(status().isUnauthorized());
        mvc
            .perform(
                get("/api/admin/ops/configs")
                    .header("X-DTS-Service", "dts-platform")
                    .header("X-DTS-Service-Token", VALID_TOKEN)
            )
            .andExpect(status().isUnauthorized());

        // Existing tri-admin JWT continues to access both metrics and other management endpoints
        mvc
            .perform(
                get("/management/metrics/jvm.memory.used")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("sysadmin").claim("preferred_username", "sysadmin"))
                            .authorities(new SimpleGrantedAuthority("ROLE_SYS_ADMIN"))
                    )
            )
            .andExpect(status().isOk());
        mvc
            .perform(
                get("/management/env")
                    .with(
                        jwt()
                            .jwt(j -> j.subject("sysadmin").claim("preferred_username", "sysadmin"))
                            .authorities(new SimpleGrantedAuthority("ROLE_SYS_ADMIN"))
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
        AdminInboundServiceAuthProperties inboundServiceAuthProperties() {
            AdminInboundServiceAuthProperties props = new AdminInboundServiceAuthProperties();
            props.setTrustedServices(Map.of("dts-platform", VALID_TOKEN));
            return props;
        }

        @Bean
        AdminInboundServiceAuthenticator inboundServiceAuthenticator(AdminInboundServiceAuthProperties props) {
            return new AdminInboundServiceAuthenticator(props);
        }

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
        StubManagementController stubManagementController() {
            return new StubManagementController();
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
    static class StubManagementController {

        @GetMapping("/management/metrics")
        Map<String, Object> listMetrics() {
            return Map.of("names", java.util.List.of("jvm.memory.used"));
        }

        @GetMapping("/management/metrics/{name}")
        Map<String, Object> metric(@PathVariable String name) {
            return Map.of("name", name, "measurements", java.util.List.of(Map.of("value", 123.0)));
        }

        @PostMapping("/management/metrics/{name}")
        Map<String, Object> postMetric(@PathVariable String name) {
            return Map.of("name", name);
        }

        @GetMapping("/management/env")
        Map<String, Object> env() {
            return Map.of("activeProfiles", java.util.List.of("test"));
        }

        @GetMapping("/api/admin/ops/configs")
        Map<String, Object> configs() {
            return Map.of("status", "ok");
        }
    }
}
