package com.yuzhi.dts.mdm.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.mdm.config.MdmProperties;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ServiceTokenAuthFilterTest {

    private ServiceTokenAuthFilter filter;

    @BeforeEach
    void setUp() {
        MdmProperties properties = new MdmProperties();
        properties.setServiceTokens(Map.of("dts-dataservice", "secret-ds-token", "dts-admin", ""));
        filter = new ServiceTokenAuthFilter(properties, new ObjectMapper());
    }

    @Test
    void allowsValidPairwiseServiceTokenOnInternalPath() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/internal/open-mdm/v1/depts");
        req.addHeader(ServiceTokenAuthFilter.SERVICE_HEADER, "DTS-DATASERVICE");
        req.addHeader(ServiceTokenAuthFilter.TOKEN_HEADER, "secret-ds-token");
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean(false);

        filter.doFilter(req, res, (r, s) -> passed.set(true));

        assertThat(passed).isTrue();
        assertThat(req.getAttribute(ServiceTokenAuthFilter.CALLER_SERVICE_ATTR)).isEqualTo("dts-dataservice");
    }

    @Test
    void rejectsMissingWrongOrUnconfiguredTokensWith401() throws Exception {
        assertDenied(new MockHttpServletRequest("GET", "/api/internal/open-mdm/v1/depts"));

        MockHttpServletRequest wrongToken = new MockHttpServletRequest("GET", "/api/internal/open-mdm/v1/users");
        wrongToken.addHeader(ServiceTokenAuthFilter.SERVICE_HEADER, "dts-dataservice");
        wrongToken.addHeader(ServiceTokenAuthFilter.TOKEN_HEADER, "wrong");
        assertDenied(wrongToken);

        MockHttpServletRequest unconfigured = new MockHttpServletRequest("GET", "/api/internal/mdm/v1/orgs");
        unconfigured.addHeader(ServiceTokenAuthFilter.SERVICE_HEADER, "dts-admin");
        unconfigured.addHeader(ServiceTokenAuthFilter.TOKEN_HEADER, "any");
        assertDenied(unconfigured);
    }

    @Test
    void leavesManagementHealthPublic() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/management/health");
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean(false);

        filter.doFilter(req, res, (r, s) -> passed.set(true));

        assertThat(passed).isTrue();
        assertThat(res.getStatus()).isEqualTo(200);
    }

    private void assertDenied(MockHttpServletRequest req) throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean(false);
        filter.doFilter(req, res, (r, s) -> passed.set(true));
        assertThat(passed).isFalse();
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getContentAsString()).contains("\"code\":\"UNAUTHORIZED\"");
    }
}
