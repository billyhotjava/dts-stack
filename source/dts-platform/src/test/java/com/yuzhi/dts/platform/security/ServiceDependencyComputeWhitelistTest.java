package com.yuzhi.dts.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.config.PlatformInboundServiceAuthProperties;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class ServiceDependencyComputeWhitelistTest {

    private static final String ADMIN_TOKEN = "admin-service-token-32-chars-minimum-01";
    private static final String HUB_TOKEN = "jupyterhub-service-token-32-chars-min-02";

    private ServiceDependencyAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        PlatformInboundServiceAuthProperties props = new PlatformInboundServiceAuthProperties();
        props.setEnabled(true);
        props.setTrustedServices(Map.of("dts-admin", ADMIN_TOKEN, "dts-jupyterhub", HUB_TOKEN));
        props.afterPropertiesSet();
        filter = new ServiceDependencyAuthenticationFilter(props);
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void adminServiceAllowedOnInternalComputePaths() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/internal/compute/nodes");
        req.addHeader("X-DTS-Service", "dts-admin");
        req.addHeader("X-DTS-Service-Token", ADMIN_TOKEN);

        filter.doFilter(req, new MockHttpServletResponse(), new MockFilterChain());

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("service:dts-admin");
    }

    @Test
    void jupyterHubAllowedOnlyOnAllocationVerifyPost() throws Exception {
        MockHttpServletRequest allowedReq = new MockHttpServletRequest("POST", "/api/internal/notebooks/allocations/verify");
        allowedReq.addHeader("X-DTS-Service", "dts-jupyterhub");
        allowedReq.addHeader("X-DTS-Service-Token", HUB_TOKEN);

        filter.doFilter(allowedReq, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("service:dts-jupyterhub");

        SecurityContextHolder.clearContext();
        MockHttpServletRequest deniedReq = new MockHttpServletRequest("GET", "/api/internal/compute/nodes");
        deniedReq.addHeader("X-DTS-Service", "dts-jupyterhub");
        deniedReq.addHeader("X-DTS-Service-Token", HUB_TOKEN);

        filter.doFilter(deniedReq, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
}
