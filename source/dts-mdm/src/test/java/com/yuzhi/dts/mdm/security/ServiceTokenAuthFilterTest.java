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

    @Test
    void grantsMaintenanceAndMigrationOnlyToTheirAuthorizedServices() throws Exception {
        MdmProperties properties = new MdmProperties();
        properties.setServiceTokens(Map.of("dts-dataservice", "reader", "dts-admin", "admin", "dts-mdm-cli", "cli"));
        ServiceTokenAuthFilter scopedFilter = new ServiceTokenAuthFilter(properties, new ObjectMapper());

        assertThat(call(scopedFilter, "GET", "/api/internal/open-mdm/v1/changes", "dts-dataservice", "reader")).isEqualTo(200);
        assertThat(call(scopedFilter, "POST", "/api/internal/mdm/v1/orgs", "dts-dataservice", "reader")).isEqualTo(403);
        assertThat(call(scopedFilter, "POST", "/api/internal/mdm/v1/orgs", "dts-admin", "admin")).isEqualTo(200);
        assertThat(call(scopedFilter, "POST", "/api/internal/mdm/v1/migration/import", "dts-admin", "admin")).isEqualTo(403);
        assertThat(call(scopedFilter, "POST", "/api/internal/mdm/v1/migration/import", "dts-mdm-cli", "cli")).isEqualTo(200);
    }

    @Test
    void grantsOnlyThePlatformServiceAccessToBusinessDomainsAndRetiresThePreviousPath() throws Exception {
        MdmProperties properties = new MdmProperties();
        properties.setServiceTokens(Map.of("dts-platform", "platform-token", "dts-admin", "admin-token"));
        ServiceTokenAuthFilter scopedFilter = new ServiceTokenAuthFilter(properties, new ObjectMapper());
        String path = ServiceTokenAuthFilter.BUSINESS_DOMAINS_PATH + "/502df440-f35f-4e3f-ad87-a099c831f9aa/objects/ACCOUNT/definition";

        assertThat(call(scopedFilter, "GET", path, "dts-platform", "platform-token")).isEqualTo(200);
        assertThat(call(scopedFilter, "POST", path + "/versions/1/approve", "dts-platform", "platform-token")).isEqualTo(200);
        assertThat(call(scopedFilter, "GET", path, "dts-admin", "admin-token")).isEqualTo(403);
        assertThat(call(scopedFilter, "GET", path, "dts-platform", "admin-token")).isEqualTo(401);
        assertThat(call(scopedFilter, "GET", "/api/internal/mdm/v2/object-definitions/project-archive",
            "dts-platform", "platform-token")).isEqualTo(403);
        assertThat(call(scopedFilter, "POST", "/api/internal/mdm/v1/orgs", "dts-platform", "platform-token")).isEqualTo(403);
    }

    @Test
    void grantsOnlyTheApprovalGatewayAccessToExternalApprovals() throws Exception {
        MdmProperties properties = new MdmProperties();
        properties.setServiceTokens(Map.of("dts-approval-gateway", "gateway-token", "dts-platform", "platform-token"));
        ServiceTokenAuthFilter scopedFilter = new ServiceTokenAuthFilter(properties, new ObjectMapper());
        String decision = ServiceTokenAuthFilter.APPROVALS_PATH + "/502df440-f35f-4e3f-ad87-a099c831f9aa/decision";

        assertThat(call(scopedFilter, "GET", ServiceTokenAuthFilter.APPROVALS_PATH, "dts-approval-gateway", "gateway-token")).isEqualTo(200);
        assertThat(call(scopedFilter, "POST", decision, "dts-approval-gateway", "gateway-token")).isEqualTo(200);
        assertThat(call(scopedFilter, "POST", decision, "dts-platform", "platform-token")).isEqualTo(403);
        String businessPath = ServiceTokenAuthFilter.BUSINESS_DOMAINS_PATH + "/502df440-f35f-4e3f-ad87-a099c831f9aa/approvals";
        assertThat(call(scopedFilter, "GET", businessPath, "dts-approval-gateway", "gateway-token")).isEqualTo(403);
        assertThat(call(scopedFilter, "GET", "/api/internal/mdm/v1/orgs", "dts-approval-gateway", "gateway-token")).isEqualTo(403);
    }

    private int call(ServiceTokenAuthFilter filter, String method, String path, String service, String token) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.addHeader(ServiceTokenAuthFilter.SERVICE_HEADER, service);
        request.addHeader(ServiceTokenAuthFilter.TOKEN_HEADER, token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (req, res) -> {});
        return response.getStatus();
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
