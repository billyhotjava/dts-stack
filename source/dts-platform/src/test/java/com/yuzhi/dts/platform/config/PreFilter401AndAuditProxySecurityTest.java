package com.yuzhi.dts.platform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.security.AuthoritiesConstants;
import com.yuzhi.dts.platform.security.ServiceDependencyAuthenticationFilter;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityFilter;
import com.yuzhi.dts.platform.security.modeling.ModelingIdentityService;
import com.yuzhi.dts.platform.security.session.PortalOpaqueTokenIntrospector;
import com.yuzhi.dts.platform.security.session.PortalSessionActivityService;
import com.yuzhi.dts.platform.security.session.PortalSessionBearerTokenResolver;
import com.yuzhi.dts.platform.security.session.PortalSessionCookieService;
import com.yuzhi.dts.platform.security.session.PortalSessionInactivityFilter;
import com.yuzhi.dts.platform.service.admin.gateway.audit.AdminAuditGateway;
import com.yuzhi.dts.platform.service.audit.AuditFlowManager;
import com.yuzhi.dts.platform.service.audit.AuditForwarderService;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.modeling.ModelSpecAccessService;
import com.yuzhi.dts.platform.service.modeling.ModelingPermissionAudit;
import com.yuzhi.dts.platform.web.filter.AuditLoggingFilter;
import com.yuzhi.dts.platform.web.rest.SecurityAuditEntryProxyResource;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tech.jhipster.config.JHipsterProperties;

@SpringJUnitConfig(PreFilter401AndAuditProxySecurityTest.TestConfig.class)
@WebAppConfiguration
@TestPropertySource(properties = "dts.platform.session.browser-cookie-signing-secret=test-signing-secret-0123456789abcdef")
class PreFilter401AndAuditProxySecurityTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private AuditForwarderService forwarder;

    @Autowired
    private AdminAuditGateway adminAuditGateway;

    @Autowired
    private PortalOpaqueTokenIntrospector introspector;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        reset(forwarder, adminAuditGateway, introspector);
        when(introspector.introspect("expired-token"))
            .thenThrow(new OAuth2AuthenticationException(new OAuth2Error("invalid_token"), "expired"));
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void expiredPortalSessionCookieTriggersPreFilter401AuditOnceWithSixElements() throws Exception {
        mockMvc
            .perform(
                get("/api/security/audit-logs")
                    .cookie(new Cookie("portal_session", "expired-token"))
                    .header("X-Forwarded-For", "10.10.5.10")
            )
            .andExpect(status().isUnauthorized());

        ArgumentCaptor<AuditForwarderService.PendingAuditEvent> captor = ArgumentCaptor.forClass(
            AuditForwarderService.PendingAuditEvent.class
        );
        verify(forwarder).record(captor.capture());
        AuditForwarderService.PendingAuditEvent event = captor.getValue();
        assertThat(event.actor).isEqualTo("unauthenticated");
        assertThat(event.result).isEqualTo("FAILED");
        assertThat(event.clientIp).isEqualTo("10.10.5.10");
        assertThat(event.metadata)
            .containsEntry("httpStatus", 401)
            .containsEntry("errorCode", "UNAUTHENTICATED");
        assertThat(event.metadata.get("targetIp")).isNotNull();
        assertThat(String.valueOf(event.metadata.get("errorReason"))).contains("UNAUTHENTICATED");
        assertThat(String.valueOf(event.metadata.get("affectedFeature"))).isNotBlank();
    }

    @Test
    void auditProxyPermitsTriadAndOpsPrivilegedWhileRejectingPlainUser() throws Exception {
        when(adminAuditGateway.listOpsErrorLogs(anyMap())).thenReturn(Map.of("content", List.of(), "totalElements", 0));
        when(adminAuditGateway.list(anyMap(), eq("Bearer triad-token")))
            .thenReturn(Map.of("content", List.of(Map.of("id", 1)), "totalElements", 1));

        mockMvc
            .perform(get("/api/security/audit-logs").with(user("plain").roles("USER")))
            .andExpect(status().isForbidden());

        mockMvc
            .perform(get("/api/security/audit-logs").with(user("opadmin").authorities(() -> AuthoritiesConstants.OP_ADMIN)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.faultSummaryOnly").value(true));

        mockMvc
            .perform(
                get("/api/security/audit-logs")
                    .header("Authorization", "Bearer triad-token")
                    .with(user("auditadmin").authorities(() -> AuthoritiesConstants.AUDITOR_ADMIN))
            )
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.totalElements").value(1));
    }

    @Configuration
    @EnableWebSecurity
    @EnableMethodSecurity(securedEnabled = true)
    @EnableWebMvc
    @Import(SecurityConfiguration.class)
    static class TestConfig {

        @Bean
        JHipsterProperties jHipsterProperties() {
            return new JHipsterProperties();
        }

        @Bean
        org.springframework.security.oauth2.client.registration.ClientRegistrationRepository clientRegistrationRepository() {
            return mock(org.springframework.security.oauth2.client.registration.ClientRegistrationRepository.class);
        }

        @Bean
        AuditForwarderService auditForwarderService() {
            return mock(AuditForwarderService.class);
        }

        @Bean
        AuditFlowManager auditFlowManager() {
            return mock(AuditFlowManager.class);
        }

        @Bean
        AuditLoggingFilter auditLoggingFilter(AuditForwarderService forwarder, AuditFlowManager flowManager) {
            var provider = new StaticListableBeanFactory(Map.of("audit", forwarder)).getBeanProvider(AuditForwarderService.class);
            return new AuditLoggingFilter(provider, flowManager, false);
        }

        @Bean
        PortalOpaqueTokenIntrospector portalOpaqueTokenIntrospector() {
            return mock(PortalOpaqueTokenIntrospector.class);
        }

        @Bean
        PortalSessionBearerTokenResolver portalSessionBearerTokenResolver() {
            var cookies = new PortalSessionCookieService("browser_id", "portal_session", "/", false, "Lax", "test-secret");
            return new PortalSessionBearerTokenResolver(cookies);
        }

        @Bean
        PortalSessionInactivityFilter portalSessionInactivityFilter() {
            var activity = mock(PortalSessionActivityService.class);
            when(activity.touch(any(), any(Instant.class))).thenReturn(PortalSessionActivityService.ValidationResult.ACTIVE);
            var cookies = new PortalSessionCookieService("browser_id", "portal_session", "/", false, "Lax", "test-secret");
            return new PortalSessionInactivityFilter(new ObjectMapper(), activity, cookies);
        }

        @Bean
        PlatformInboundServiceAuthProperties platformInboundServiceAuthProperties() {
            return new PlatformInboundServiceAuthProperties();
        }

        @Bean
        ModelingIdentityService modelingIdentityService() {
            return mock(ModelingIdentityService.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        ModelingPermissionAudit modelingPermissionAudit() {
            return mock(ModelingPermissionAudit.class);
        }

        @Bean
        ModelSpecAccessService modelSpecAccessService() {
            return mock(ModelSpecAccessService.class);
        }

        @Bean
        AdminAuditGateway adminAuditGateway() {
            return mock(AdminAuditGateway.class);
        }

        @Bean
        AuditService auditService() {
            return mock(AuditService.class);
        }

        @Bean
        SecurityAuditEntryProxyResource securityAuditEntryProxyResource(
            AdminAuditGateway adminAuditGateway,
            AuditService auditService
        ) {
            return new SecurityAuditEntryProxyResource(adminAuditGateway, auditService, null);
        }
    }
}
