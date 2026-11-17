package com.yuzhi.dts.dataservice.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ManagementAuthFilterTest {

    private final ManagementAuthFilter filter = new ManagementAuthFilter(new ObjectMapper());

    @Test
    void missingUserIs401() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(new MockHttpServletRequest("GET", "/api/apps"), response, chain);
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("UNAUTHENTICATED");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void instituteAdministratorsPassWithoutTheBuiltInOpAdminRole() throws Exception {
        for (String roles : new String[] { "ROLE_INST_DATA_OWNER", "ROLE_USER, ROLE_INST_LEADER", "ROLE_ADMIN", "inst_data_owner" }) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/apps");
            request.addHeader("X-DTS-User", "xiezm");
            request.addHeader("X-DTS-Roles", roles);
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, new MockHttpServletResponse(), chain);
            assertThat(chain.getRequest()).as(roles).isNotNull();
        }
    }

    @Test
    void userWithoutInstituteAdminRoleIs403() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/apps");
        request.addHeader("X-DTS-User", "alice");
        request.addHeader("X-DTS-Roles", "ROLE_USER,ROLE_DEPT_DATA_OWNER,ROLE_DEPT_LEADER,ROLE_EMPLOYEE");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("所级管理员");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void opAdminPassesWithDecodedDisplayName() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/apps");
        request.addHeader("X-DTS-User", "opadmin");
        request.addHeader("X-DTS-Roles", "ROLE_USER, ROLE_OP_ADMIN");
        request.addHeader(
            "X-DTS-Display-Name",
            "=?UTF-8?B?" + Base64.getEncoder().encodeToString("运维管理员".getBytes(StandardCharsets.UTF_8)) + "?="
        );
        request.addHeader("X-Forwarded-For", "192.168.0.10");
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
        Operator operator = (Operator) request.getAttribute(Operator.REQUEST_ATTRIBUTE);
        assertThat(operator.username()).isEqualTo("opadmin");
        assertThat(operator.displayName()).isEqualTo("运维管理员");
        assertThat(operator.clientIp()).isEqualTo("192.168.0.10");
    }

    @Test
    void controlCharactersInIdentityAreRejected() {
        assertThat(ManagementAuthFilter.identity("a\nb")).isNull();
        assertThat(ManagementAuthFilter.identity("x".repeat(129))).isNull();
    }

    @Test
    void openApiPathsAreNotHandled() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openapi/mdm/v1/ping");
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
    }
}
