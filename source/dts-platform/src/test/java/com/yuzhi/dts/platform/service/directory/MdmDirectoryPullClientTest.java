package com.yuzhi.dts.platform.service.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.service.admin.gateway.directory.AdminDirectoryGateway;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

class MdmDirectoryPullClientTest {

    @Test
    void defaultsToAdminGatewayWhenBaseUrlBlank() {
        AdminDirectoryGateway gateway = mock(AdminDirectoryGateway.class);
        RestTemplate rest = mock(RestTemplate.class);
        when(gateway.modelingDepartments()).thenReturn(List.of(new AdminDirectoryGateway.ModelingDepartment("D01", "研发部")));

        MdmDirectoryPullClient client = new MdmDirectoryPullClient(gateway, new ObjectMapper(), rest, "", "");
        assertThat(client.isStandaloneMdmEnabled()).isFalse();
        assertThat(client.fetchCanonicalDepartments()).hasSize(1);
        verify(rest, never()).exchange(any(String.class), any(HttpMethod.class), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void pullsActiveDepartmentsFromStandaloneMdmWhenConfigured() {
        AdminDirectoryGateway gateway = mock(AdminDirectoryGateway.class);
        RestTemplate rest = mock(RestTemplate.class);
        String body = """
            {
              "items": [
                {"deptCode": "D01", "deptName": "研发部", "status": 1},
                {"deptCode": "D99", "deptName": "停用部", "status": 0}
              ]
            }
            """;
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/open-mdm/v1/depts"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
            .thenReturn(ResponseEntity.ok(body));

        MdmDirectoryPullClient client = new MdmDirectoryPullClient(gateway, new ObjectMapper(), rest, "http://dts-mdm:8089", "tok");
        List<AdminDirectoryGateway.ModelingDepartment> depts = client.fetchCanonicalDepartments();
        assertThat(depts).containsExactly(new AdminDirectoryGateway.ModelingDepartment("D01", "研发部"));
        verify(gateway, never()).modelingDepartments();
    }

    @Test
    void fallsBackToAdminGatewayWhenStandaloneMdmUnavailable() {
        AdminDirectoryGateway gateway = mock(AdminDirectoryGateway.class);
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.exchange(any(String.class), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
            .thenThrow(new RestClientException("connection refused"));
        when(gateway.modelingDepartments()).thenReturn(List.of(new AdminDirectoryGateway.ModelingDepartment("D01", "研发部")));

        MdmDirectoryPullClient client = new MdmDirectoryPullClient(gateway, new ObjectMapper(), rest, "http://dts-mdm:8089", "tok");
        assertThat(client.fetchCanonicalDepartments()).hasSize(1);
        verify(gateway).modelingDepartments();
    }
}
