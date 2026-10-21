package com.yuzhi.dts.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.yuzhi.dts.platform.config.PlatformInboundServiceAuthProperties;
import com.yuzhi.dts.platform.service.services.SvcTokenAuthService;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.*;
import org.springframework.security.core.context.SecurityContextHolder;

class SourceReadPolicyServiceAuthenticationTest {
    @AfterEach
    void clearContext() { SecurityContextHolder.clearContext(); }

    @ParameterizedTest
    @CsvSource({
        "dts-analytics,analytics-fixture,POST,/api/internal/v1/asset-permission/policy,true",
        "dts-analytics,wrong-fixture,POST,/api/internal/v1/asset-permission/policy,false",
        "dts-ingestion,ingestion-fixture,POST,/api/internal/v1/asset-permission/policy,false",
        "dts-analytics,analytics-fixture,GET,/api/internal/v1/asset-permission/policy,false",
        "dts-analytics,analytics-fixture,POST,/api/internal/v1/asset-permission/other,false",
        "dts-analytics,analytics-fixture,POST,/api/topic-bindings/status,false"
    })
    void onlyTheExactReadPolicyRouteIsAllowedForTheAuthenticatedAnalyticsService(
            String service, String token, String method, String path, boolean expected) throws Exception {
        var properties = new PlatformInboundServiceAuthProperties();
        properties.setTrustedServices(Map.of("dts-analytics", "analytics-fixture", "dts-ingestion", "ingestion-fixture"));
        var filter = new ServiceDependencyAuthenticationFilter(properties, mock(SvcTokenAuthService.class));
        var request = new MockHttpServletRequest(method, path);
        request.addHeader("X-DTS-Service", service);
        request.addHeader("X-DTS-Service-Token", token);
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication() != null).isEqualTo(expected);
    }
}
