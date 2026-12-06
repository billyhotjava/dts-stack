package com.yuzhi.dts.analytics.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.analytics.service.AnalyticsSessionService;
import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditForwarderService;
import com.yuzhi.dts.analytics.service.audit.AnalyticsAuditForwarderService.AnalyticsAuditEvent;
import com.yuzhi.dts.analytics.web.filter.AnalyticsAuditLoggingFilter;
import com.yuzhi.dts.analytics.web.filter.DtsRequestContextFilter;
import com.yuzhi.dts.analytics.web.filter.PlatformSessionBridgeFilter;
import com.yuzhi.dts.analytics.web.filter.RequestIdFilter;
import com.yuzhi.dts.analytics.web.filter.RequestLoggingFilter;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

@SpringJUnitConfig(AnalyticsSecurityAuditFilterOrderTest.TestConfig.class)
@WebAppConfiguration
class AnalyticsSecurityAuditFilterOrderTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private FilterRegistrationBean<AnalyticsAuditLoggingFilter> auditFilterRegistration;

    @Autowired
    private AnalyticsAuditLoggingFilter auditFilter;

    @Autowired
    private AnalyticsAuditForwarderService forwarder;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
            .webAppContextSetup(context)
            .addFilters(auditFilter)
            .apply(springSecurity())
            .build();
    }

    @Test
    void auditFilterRegistrationRunsAheadOfSpringSecurityFilterChainAndAudits401() throws Exception {
        assertThat(auditFilterRegistration.getOrder()).isLessThan(-100);
        assertThat(auditFilterRegistration.getOrder()).isGreaterThan(Ordered.HIGHEST_PRECEDENCE);

        mockMvc
            .perform(get("/api/screen/42").header("X-Forwarded-For", "10.10.6.1"))
            .andExpect(status().isUnauthorized());

        ArgumentCaptor<AnalyticsAuditEvent> captor = ArgumentCaptor.forClass(AnalyticsAuditEvent.class);
        verify(forwarder).record(captor.capture());
        AnalyticsAuditEvent event = captor.getValue();
        assertThat(event.actor()).isEqualTo("unauthenticated");
        assertThat(event.result()).isEqualTo("FAILED");
        assertThat(event.httpStatus()).isEqualTo(401);
        assertThat(event.clientIp()).isEqualTo("10.10.6.1");
        assertThat(event.targetIp()).isNotBlank();
        assertThat(event.affectedFeature()).isEqualTo("查看大屏");
        assertThat(event.errorReason()).contains("UNAUTHENTICATED");
    }

    @Configuration
    @EnableWebMvc
    @Import({ FilterConfiguration.class, SecurityConfiguration.class })
    static class TestConfig {

        @Bean
        AnalyticsSessionService analyticsSessionService() {
            AnalyticsSessionService service = mock(AnalyticsSessionService.class);
            when(service.resolveUser(org.mockito.ArgumentMatchers.any())).thenReturn(Optional.empty());
            return service;
        }

        @Bean
        AnalyticsAuditForwarderService analyticsAuditForwarderService() {
            return mock(AnalyticsAuditForwarderService.class);
        }

        @Bean
        AnalyticsAuditLoggingFilter analyticsAuditLoggingFilter(
            AnalyticsSessionService sessionService,
            AnalyticsAuditForwarderService forwarder
        ) {
            return new AnalyticsAuditLoggingFilter(sessionService, forwarder);
        }

        @Bean
        RequestIdFilter requestIdFilter() {
            return mock(RequestIdFilter.class);
        }

        @Bean
        DtsRequestContextFilter dtsRequestContextFilter() {
            return mock(DtsRequestContextFilter.class);
        }

        @Bean
        RequestLoggingFilter requestLoggingFilter() {
            return mock(RequestLoggingFilter.class);
        }

        @Bean
        PlatformSessionBridgeFilter platformSessionBridgeFilter() {
            return mock(PlatformSessionBridgeFilter.class);
        }

        @Bean
        ProbeController probeController() {
            return new ProbeController();
        }
    }

    @RestController
    static class ProbeController {
        @GetMapping("/api/screen/42")
        String screen() {
            return "ok";
        }
    }
}
