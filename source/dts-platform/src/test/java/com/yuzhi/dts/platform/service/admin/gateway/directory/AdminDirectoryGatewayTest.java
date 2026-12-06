package com.yuzhi.dts.platform.service.admin.gateway.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayHeaders;
import com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayTransport;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelImportDepartmentNames;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class AdminDirectoryGatewayTest {

    private AdminDirectoryGateway gateway;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        PlatformOutboundAdminProperties properties = new PlatformOutboundAdminProperties();
        properties.setBaseUrl("http://dts-admin.test:8081");
        properties.setApiPath("/api");
        properties.setAdminApiPath("/api/admin");
        properties.setServiceToken("svc-token");
        properties.setServiceName("dts-platform");

        AdminGatewayTransport transport = new AdminGatewayTransport(
            new RestTemplateBuilder(),
            properties,
            new AdminGatewayHeaders(properties)
        );
        gateway = new AdminDirectoryGateway(transport, properties);
        RestTemplate restTemplate = (RestTemplate) ReflectionTestUtils.getField(transport, "restTemplate");
        server = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
    }

    @Test
    void fetchOrgTreeShouldFallbackToSyncWhenAdminReturnsEmptyTree() {
        server
            .expect(requestTo("http://dts-admin.test:8081/api/admin/platform/orgs"))
            .andExpect(method(GET))
            .andRespond(
                withSuccess(
                    """
                    {"status":"SUCCESS","data":[]}
                    """,
                    MediaType.APPLICATION_JSON
                )
            );
        server
            .expect(requestTo("http://dts-admin.test:8081/api/admin/platform/orgs/sync"))
            .andExpect(method(POST))
            .andRespond(
                withSuccess(
                    """
                    {
                      "status":"SUCCESS",
                      "data":[{"id":1,"name":"研究所","deptCode":"1000","isRoot":true}]
                    }
                    """,
                    MediaType.APPLICATION_JSON
                )
            );

        assertThat(gateway.fetchOrgTree())
            .extracting(AdminDirectoryGateway.OrgNode::getName)
            .containsExactly("研究所");
    }

    @Test
    void importDepartmentNamesNeverSyncAnEmptyOrganizationTree() {
        server.expect(requestTo("http://dts-admin.test:8081/api/admin/platform/orgs"))
            .andExpect(method(GET))
            .andRespond(withSuccess("{\"status\":\"SUCCESS\",\"data\":[]}", MediaType.APPLICATION_JSON));

        assertThat(new ModelImportDepartmentNames(gateway).label("1203")).isEqualTo("部门 1203");
        server.verify();
    }

    @Test
    void importDepartmentNamesNeverSyncWhenTheOrganizationReadFails() {
        server.expect(requestTo("http://dts-admin.test:8081/api/admin/platform/orgs"))
            .andExpect(method(GET))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(new ModelImportDepartmentNames(gateway).label("1203")).isEqualTo("部门 1203");
        server.verify();
    }

    @Test
    void importDepartmentNamesKeepOrganizationIdsWhenDepartmentCodesAreMissing() {
        server.expect(requestTo("http://dts-admin.test:8081/api/admin/platform/orgs"))
            .andExpect(method(GET))
            .andRespond(withSuccess(
                "{\"status\":\"SUCCESS\",\"data\":[{\"id\":1203,\"name\":\"信息部\"}]}",
                MediaType.APPLICATION_JSON
            ));

        assertThat(new ModelImportDepartmentNames(gateway).label("1203")).isEqualTo("信息部");
        server.verify();
    }

    @Test
    void searchUsersShouldUsePlatformDirectoryEndpointFirst() {
        server
            .expect(requestTo("http://dts-admin.test:8081/api/platform/directory/users?keyword=alice"))
            .andExpect(method(GET))
            .andRespond(
                withSuccess(
                    """
                    {
                      "status":"SUCCESS",
                      "data":[{"id":"u1","username":"alice","displayName":"Alice","deptCode":"1001"}]
                    }
                    """,
                    MediaType.APPLICATION_JSON
                )
            );

        assertThat(gateway.searchUsers("alice"))
            .containsExactly(new AdminDirectoryGateway.UserSummary("u1", "alice", "Alice", "1001", null));
    }

    @Test
    void findUserByPrincipalKeyShouldPreferTheAuthoritativePlatformDirectory() {
        server
            .expect(requestTo("http://dts-admin.test:8081/api/platform/directory/users/resolve?principalKey=u-100"))
            .andExpect(method(GET))
            .andRespond(
                withSuccess(
                    """
                    {"status":"SUCCESS","data":
                      {"id":"u-100","username":"alice","displayName":"Alice","deptCode":"authoritative-1001"}
                    }
                    """,
                    MediaType.APPLICATION_JSON
                )
            );

        assertThat(gateway.findUserByPrincipalKey("u-100"))
            .contains(new AdminDirectoryGateway.UserSummary("u-100", "alice", "Alice", "authoritative-1001", null));
    }

    @Test
    void findUserByPrincipalKeyFailsClosedWhenTheAuthoritativeDirectoryIsUnavailable() {
        server
            .expect(requestTo("http://dts-admin.test:8081/api/platform/directory/users/resolve?principalKey=u-100"))
            .andExpect(method(GET))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThat(gateway.findUserByPrincipalKey("u-100")).isEmpty();
        server.verify();
    }

    @Test
    void listRolesShouldFallbackToLegacyEndpointWhenPlatformDirectoryIsUnavailable() {
        server
            .expect(requestTo("http://dts-admin.test:8081/api/platform/directory/roles"))
            .andExpect(method(GET))
            .andRespond(withStatus(HttpStatus.NOT_FOUND));
        server
            .expect(requestTo("http://dts-admin.test:8081/api/keycloak/platform/roles"))
            .andExpect(method(GET))
            .andRespond(
                withSuccess(
                    """
                    [
                      {"id":"r1","name":"data_admin","description":"管理员"}
                    ]
                    """,
                    MediaType.APPLICATION_JSON
                )
            );

        assertThat(gateway.listRoles())
            .containsExactly(
                new AdminDirectoryGateway.RoleSummary(
                    "r1",
                    "ROLE_DATA_ADMIN",
                    "管理员",
                    null,
                    java.util.List.of(),
                    "legacy"
                )
            );
    }

    @Test
    void availableUserCandidateReadPreservesAnEmptyResultWithoutLegacyFallback() throws Exception {
        server.expect(requestTo("http://dts-admin.test:8081/api/platform/directory/users?keyword=alice&availableOnly=true"))
            .andExpect(method(GET)).andRespond(withSuccess("{\"status\":\"SUCCESS\",\"data\":[]}", MediaType.APPLICATION_JSON));

        org.springframework.test.web.servlet.setup.MockMvcBuilders
            .standaloneSetup(new com.yuzhi.dts.platform.web.rest.DirectoryResource(gateway)).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/directory/users").param("keyword", "alice"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data").isEmpty());
        server.verify();
    }

    @Test
    void availableOrganizationCandidateReadPreservesAnEmptyResultWithoutStartingSync() throws Exception {
        server.expect(requestTo("http://dts-admin.test:8081/api/admin/platform/orgs?availableOnly=true"))
            .andExpect(method(GET)).andRespond(withSuccess("{\"status\":\"SUCCESS\",\"data\":[]}", MediaType.APPLICATION_JSON));

        org.springframework.test.web.servlet.setup.MockMvcBuilders
            .standaloneSetup(new com.yuzhi.dts.platform.web.rest.DirectoryResource(gateway)).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/directory/orgs"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data").isEmpty());
        server.verify();
    }

    @Test
    void candidateOrganizationTreeRetainsDisabledAncestorAndRealParentIdentity() throws Exception {
        server.expect(requestTo("http://dts-admin.test:8081/api/admin/platform/orgs?availableOnly=true"))
            .andExpect(method(GET)).andRespond(withSuccess("""
                {"status":"SUCCESS","data":[{"id":1,"deptCode":"OLD","name":"旧部门","shortName":"旧部","disabled":true,
                  "children":[{"id":2,"parentId":1,"deptCode":"CURRENT","name":"当前部门","shortName":"当前部"}]}]}
                """, MediaType.APPLICATION_JSON));

        org.springframework.test.web.servlet.setup.MockMvcBuilders
            .standaloneSetup(new com.yuzhi.dts.platform.web.rest.DirectoryResource(gateway)).build()
            .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/directory/orgs"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].disabled").value(true))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].shortName").value("旧部"))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].children[0].parentId").value(1))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].children[0].shortName").value("当前部"));
        server.verify();
    }

    @Test
    void availableDirectoryFailuresPropagateWithoutFallbackOrSync() {
        server.expect(requestTo("http://dts-admin.test:8081/api/platform/directory/users?keyword=alice&availableOnly=true"))
            .andExpect(method(GET)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
            .standaloneSetup(new com.yuzhi.dts.platform.web.rest.DirectoryResource(gateway)).build();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> mvc.perform(
            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/directory/users").param("keyword", "alice")))
            .hasCauseInstanceOf(com.yuzhi.dts.platform.service.admin.gateway.support.AdminGatewayException.class);
        server.verify();
    }
}
