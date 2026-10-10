package com.yuzhi.dts.platform.service.admin.gateway.directory;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import com.yuzhi.dts.platform.config.PlatformOutboundAdminProperties;
import com.yuzhi.dts.platform.service.admin.gateway.support.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class AdminDirectoryIdentityTest {
    private AdminDirectoryGateway gateway;
    private MockRestServiceServer server;
    @BeforeEach void setup() {
        var properties = new PlatformOutboundAdminProperties();
        properties.setBaseUrl("http://directory.test"); properties.setApiPath("/api"); properties.setAdminApiPath("/api/admin");
        properties.setServiceToken("test-service-token"); properties.setServiceName("dts-platform");
        var transport = new AdminGatewayTransport(new RestTemplateBuilder(),properties,new AdminGatewayHeaders(properties));
        gateway = new AdminDirectoryGateway(transport,properties);
        server = MockRestServiceServer.bindTo((RestTemplate)ReflectionTestUtils.getField(transport,"restTemplate")).build();
    }
    @Test void absentDepartmentCodesUseIdsAndExistingCodesRemainUnchanged() {
        server.expect(requestTo("http://directory.test/api/admin/platform/orgs")).andRespond(withSuccess(
            "{\"status\":\"SUCCESS\",\"data\":[{\"id\":1152,\"name\":\"信息化\"},{\"id\":1153,\"name\":\"财务部\",\"deptCode\":\"FIN\"}]}", MediaType.APPLICATION_JSON));
        assertThat(gateway.fetchOrgTree()).extracting(AdminDirectoryGateway.OrgNode::getDeptCode).containsExactly("1152","FIN");
        server.verify();
    }
    @Test void exactLookupPropagatesOutagesInsteadOfReturningUnknownPerson() {
        server.expect(requestTo("http://directory.test/api/platform/directory/users/resolve?principalKey=u-1")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThatThrownBy(() -> gateway.resolveUserByPrincipalKey("u-1")).isInstanceOf(AdminGatewayException.class);
        server.verify();
    }
    @Test void aGenuineMissingPersonIsAnEmptyResult() {
        server.expect(requestTo("http://directory.test/api/platform/directory/users/resolve?principalKey=u-1")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertThat(gateway.resolveUserByPrincipalKey("u-1")).isEmpty(); server.verify();
    }
}
