package com.yuzhi.dts.admin.service.openmdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.config.MdmGatewayProperties;
import com.yuzhi.dts.admin.domain.OrganizationNode;
import com.yuzhi.dts.admin.repository.AdminKeycloakUserRepository;
import com.yuzhi.dts.admin.repository.OrganizationRepository;
import com.yuzhi.dts.admin.service.OrganizationService;
import com.yuzhi.dts.admin.service.dto.personnel.PersonnelPayload;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAdminClient;
import com.yuzhi.dts.admin.service.keycloak.KeycloakAuthService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

class MdmAuthorityWriteClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void disabledByDefaultMakesZeroHttpCalls() {
        RestTemplate rest = mock(RestTemplate.class);
        MdmAuthorityWriteClient disabled = new MdmAuthorityWriteClient(
            objectMapper,
            rest,
            "http://dts-mdm:8089",
            "secret-token",
            false
        );
        MdmAuthorityWriteClient blankUrl = new MdmAuthorityWriteClient(
            objectMapper,
            rest,
            "   ",
            "secret-token",
            true
        );

        assertThat(disabled.isWriteRoutingActive()).isFalse();
        assertThat(blankUrl.isWriteRoutingActive()).isFalse();

        disabled.createOrganization("DTS-01", "实验室", "ROOT", "desc", "sysadmin");
        disabled.updateOrganization("DTS-01", "实验室2", "ROOT", "1", "desc2", "sysadmin");
        disabled.disableOrganization("DTS-01", "sysadmin");
        disabled.updatePersonDepartment("alice", "P001", "DTS-01", "authadmin");
        disabled.syncInstitutionalOrganizations(
            List.of(new OrganizationService.MdmOrgRecord("9012", "9012", "", "研究所", "所", "1", "1", "1")),
            "mdm-gateway"
        );
        disabled.syncInstitutionalPersons(
            List.of(new PersonnelPayload("P001", null, "alice", "张三", null, "9012", null, null, null, null, null, null, "ACTIVE", null, null, Map.of())),
            "mdm-gateway"
        );
        blankUrl.createOrganization("DTS-01", "实验室", "ROOT", "desc", "sysadmin");

        verifyNoInteractions(rest);
    }

    @Test
    void springContextInstantiatesWithDisabledDefaultAndActivatesOnlyWhenBothFlagAndUrlSet() {
        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            ctx.register(MdmAuthorityWriteClient.class);
            ctx.refresh();

            MdmAuthorityWriteClient bean = ctx.getBean(MdmAuthorityWriteClient.class);
            assertThat(bean.isWriteRoutingActive()).isFalse();
        }

        try (AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext()) {
            ctx.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource(
                    "test",
                    Map.of(
                        "dts.mdm.base-url",
                        "http://dts-mdm:8089",
                        "dts.mdm.service-token",
                        "tok-123",
                        "dts.mdm.write-routing-enabled",
                        "true"
                    )
                )
            );
            ctx.registerBean(ObjectMapper.class, () -> new ObjectMapper());
            ctx.register(MdmAuthorityWriteClient.class);
            ctx.refresh();

            MdmAuthorityWriteClient bean = ctx.getBean(MdmAuthorityWriteClient.class);
            assertThat(bean.isWriteRoutingActive()).isTrue();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void routesOrgCreateUpdateDisableWithAuthHeaders() throws Exception {
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.exchange(any(String.class), any(HttpMethod.class), any(HttpEntity.class), eq(String.class)))
            .thenReturn(ResponseEntity.status(HttpStatus.CREATED).body("{\"status\":200,\"message\":\"OK\",\"data\":{}}"));

        MdmAuthorityWriteClient client = new MdmAuthorityWriteClient(
            objectMapper,
            rest,
            "http://dts-mdm:8089/",
            "admin-mdm-secret",
            true
        );
        assertThat(client.isWriteRoutingActive()).isTrue();

        client.createOrganization("DTS-LAB01", "算法实验室", "9012", "本地部门", "sysadmin");

        ArgumentCaptor<HttpEntity<String>> createCaptor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest).exchange(
            eq("http://dts-mdm:8089/api/internal/mdm/v1/orgs"),
            eq(HttpMethod.POST),
            createCaptor.capture(),
            eq(String.class)
        );
        HttpHeaders createHeaders = createCaptor.getValue().getHeaders();
        assertThat(createHeaders.getFirst(MdmAuthorityWriteClient.SERVICE_HEADER)).isEqualTo("dts-admin");
        assertThat(createHeaders.getFirst(MdmAuthorityWriteClient.SERVICE_TOKEN_HEADER)).isEqualTo("admin-mdm-secret");
        assertThat(createHeaders.getFirst(MdmAuthorityWriteClient.ACTOR_HEADER)).isEqualTo("sysadmin");
        JsonNode createBody = objectMapper.readTree(createCaptor.getValue().getBody());
        assertThat(createBody.path("deptCode").asText()).isEqualTo("DTS-LAB01");
        assertThat(createBody.path("deptName").asText()).isEqualTo("算法实验室");
        assertThat(createBody.path("parentDeptCode").asText()).isEqualTo("9012");
        assertThat(createBody.path("sourceType").asText()).isEqualTo("LOCAL");
        assertThat(createBody.path("enabled").asBoolean()).isTrue();

        client.updateOrganization("DTS-LAB01", "算法研发室", "9012", "1", "新描述", "sysadmin");
        ArgumentCaptor<HttpEntity<String>> updateCaptor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest).exchange(
            eq("http://dts-mdm:8089/api/internal/mdm/v1/orgs/DTS-LAB01"),
            eq(HttpMethod.PUT),
            updateCaptor.capture(),
            eq(String.class)
        );
        JsonNode updateBody = objectMapper.readTree(updateCaptor.getValue().getBody());
        assertThat(updateBody.path("deptName").asText()).isEqualTo("算法研发室");
        assertThat(updateBody.path("parentDeptCode").asText()).isEqualTo("9012");
        assertThat(updateBody.path("enabled").asBoolean()).isTrue();

        client.disableOrganization("DTS-LAB01", "sysadmin");
        ArgumentCaptor<HttpEntity<String>> disableCaptor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest, org.mockito.Mockito.times(2)).exchange(
            eq("http://dts-mdm:8089/api/internal/mdm/v1/orgs/DTS-LAB01"),
            eq(HttpMethod.PUT),
            disableCaptor.capture(),
            eq(String.class)
        );
        JsonNode disableBody = objectMapper.readTree(disableCaptor.getAllValues().get(1).getBody());
        assertThat(disableBody.path("enabled").asBoolean()).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void routesPersonDepartmentTransferAndInstitutionalSync() throws Exception {
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.exchange(any(String.class), any(HttpMethod.class), any(HttpEntity.class), eq(String.class)))
            .thenReturn(ResponseEntity.ok("{\"status\":200,\"message\":\"OK\",\"data\":{}}"));

        MdmAuthorityWriteClient client = new MdmAuthorityWriteClient(
            objectMapper,
            rest,
            "http://dts-mdm:8089",
            "tok-sync",
            true
        );

        client.updatePersonDepartment("alice", "P100", "DTS-LAB01", "authadmin");
        ArgumentCaptor<HttpEntity<String>> personCaptor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest).exchange(
            eq("http://dts-mdm:8089/api/internal/mdm/v1/persons/department"),
            eq(HttpMethod.PUT),
            personCaptor.capture(),
            eq(String.class)
        );
        assertThat(personCaptor.getValue().getHeaders().getFirst(MdmAuthorityWriteClient.SERVICE_TOKEN_HEADER))
            .isEqualTo("tok-sync");
        JsonNode personBody = objectMapper.readTree(personCaptor.getValue().getBody());
        assertThat(personBody.path("account").asText()).isEqualTo("alice");
        assertThat(personBody.path("personCode").asText()).isEqualTo("P100");
        assertThat(personBody.path("deptCode").asText()).isEqualTo("DTS-LAB01");

        client.syncInstitutionalOrganizations(
            List.of(new OrganizationService.MdmOrgRecord("901201", "9012", "9012", "一部", "一部", "1", "10", "1")),
            "mdm-gateway"
        );
        client.syncInstitutionalPersons(
            List.of(
                new PersonnelPayload(
                    "U100",
                    "diep-1",
                    "u100",
                    "李四",
                    null,
                    "901201",
                    "一部",
                    null,
                    "工程师",
                    "10",
                    "u100@example.com",
                    "13800000000",
                    "ACTIVE",
                    null,
                    null,
                    Map.of("orgCode", "9012", "securityLevel", "2", "status", "1")
                )
            ),
            "mdm-gateway"
        );

        ArgumentCaptor<HttpEntity<String>> syncCaptor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest, org.mockito.Mockito.times(2)).exchange(
            eq("http://dts-mdm:8089/api/internal/mdm/v1/mdm-sync"),
            eq(HttpMethod.POST),
            syncCaptor.capture(),
            eq(String.class)
        );
        JsonNode orgSyncBody = objectMapper.readTree(syncCaptor.getAllValues().getFirst().getBody());
        assertThat(orgSyncBody.path("orgs")).hasSize(1);
        assertThat(orgSyncBody.path("orgs").get(0).path("deptCode").asText()).isEqualTo("901201");

        JsonNode personSyncBody = objectMapper.readTree(syncCaptor.getAllValues().get(1).getBody());
        assertThat(personSyncBody.path("persons")).hasSize(1);
        assertThat(personSyncBody.path("persons").get(0).path("userCode").asText()).isEqualTo("U100");
        assertThat(personSyncBody.path("persons").get(0).path("deptCode").asText()).isEqualTo("901201");
        assertThat(personSyncBody.path("persons").get(0).path("securityLevel").asText()).isEqualTo("2");
    }

    @Test
    void propagates409And403And422AndTransportErrorsWithoutSwallowing() {
        RestTemplate rest = mock(RestTemplate.class);
        MdmAuthorityWriteClient client = new MdmAuthorityWriteClient(
            objectMapper,
            rest,
            "http://dts-mdm:8089",
            "tok",
            true
        );

        HttpClientErrorException conflict = HttpClientErrorException.create(
            HttpStatus.CONFLICT,
            "Conflict",
            HttpHeaders.EMPTY,
            "{\"status\":-1,\"code\":\"DEPT_CODE_DUPLICATE\",\"message\":\"部门编码已存在\"}".getBytes(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8
        );
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/mdm/v1/orgs"), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
            .thenThrow(conflict);

        assertThatThrownBy(() -> client.createOrganization("DTS-DUP", "重复部门", "9012", null, "sysadmin"))
            .isInstanceOf(MdmAuthorityWriteClient.MdmAuthorityWriteException.class)
            .satisfies(ex -> {
                MdmAuthorityWriteClient.MdmAuthorityWriteException m = (MdmAuthorityWriteClient.MdmAuthorityWriteException) ex;
                assertThat(m.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT);
                assertThat(m.getErrorCode()).isEqualTo("DEPT_CODE_DUPLICATE");
                assertThat(m.getMessage()).contains("部门编码已存在");
            });

        HttpClientErrorException forbidden = HttpClientErrorException.create(
            HttpStatus.FORBIDDEN,
            "Forbidden",
            HttpHeaders.EMPTY,
            "{\"status\":-1,\"code\":\"FORBIDDEN\",\"message\":\"无权写入主数据\"}".getBytes(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8
        );
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/mdm/v1/persons/department"), eq(HttpMethod.PUT), any(HttpEntity.class), eq(String.class)))
            .thenThrow(forbidden);

        assertThatThrownBy(() -> client.updatePersonDepartment("alice", "P001", "DTS-01", "authadmin"))
            .isInstanceOf(MdmAuthorityWriteClient.MdmAuthorityWriteException.class)
            .satisfies(ex -> {
                MdmAuthorityWriteClient.MdmAuthorityWriteException m = (MdmAuthorityWriteClient.MdmAuthorityWriteException) ex;
                assertThat(m.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                assertThat(m.getErrorCode()).isEqualTo("FORBIDDEN");
            });

        HttpClientErrorException unprocessable = HttpClientErrorException.create(
            HttpStatus.UNPROCESSABLE_ENTITY,
            "Unprocessable Entity",
            HttpHeaders.EMPTY,
            "{\"status\":-1,\"code\":\"DEPT_CODE_INVALID\",\"message\":\"非法编码\"}".getBytes(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8
        );
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/mdm/v1/orgs/BAD"), eq(HttpMethod.PUT), any(HttpEntity.class), eq(String.class)))
            .thenThrow(unprocessable);

        assertThatThrownBy(() -> client.disableOrganization("BAD", "sysadmin"))
            .isInstanceOf(MdmAuthorityWriteClient.MdmAuthorityWriteException.class)
            .satisfies(ex -> {
                MdmAuthorityWriteClient.MdmAuthorityWriteException m = (MdmAuthorityWriteClient.MdmAuthorityWriteException) ex;
                assertThat(m.getHttpStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                assertThat(m.getErrorCode()).isEqualTo("DEPT_CODE_INVALID");
            });

        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/mdm/v1/mdm-sync"), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
            .thenThrow(new ResourceAccessException("connection refused"));

        assertThatThrownBy(() ->
            client.syncInstitutionalOrganizations(
                List.of(new OrganizationService.MdmOrgRecord("9012", "9012", "", "研究所", "所", "1", "1", "1")),
                "mdm-gateway"
            )
        )
            .isInstanceOf(MdmAuthorityWriteClient.MdmAuthorityWriteException.class)
            .satisfies(ex -> {
                MdmAuthorityWriteClient.MdmAuthorityWriteException m = (MdmAuthorityWriteClient.MdmAuthorityWriteException) ex;
                assertThat(m.getHttpStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
                assertThat(m.getErrorCode()).isEqualTo("MDM_AUTHORITY_UNAVAILABLE");
            });
    }

    @Test
    void organizationServiceAbortsLocalSaveWhenMdmAuthorityRejectsWrite() {
        OrganizationRepository orgRepo = mock(OrganizationRepository.class);
        AdminKeycloakUserRepository userRepo = mock(AdminKeycloakUserRepository.class);
        RestTemplate rest = mock(RestTemplate.class);

        OrganizationNode parent = new OrganizationNode();
        parent.setId(1L);
        parent.setDeptCode("9012");
        parent.setName("总院");
        parent.setRoot(true);
        when(orgRepo.findById(1L)).thenReturn(Optional.of(parent));
        when(orgRepo.findAllByDeptCodeIgnoreCase("DTS-NEW01")).thenReturn(List.of());
        when(orgRepo.findFirstByDeptCodeIgnoreCase("DTS-NEW01")).thenReturn(Optional.empty());

        HttpClientErrorException conflict = HttpClientErrorException.create(
            HttpStatus.CONFLICT,
            "Conflict",
            HttpHeaders.EMPTY,
            "{\"status\":-1,\"code\":\"DEPT_CODE_DUPLICATE\",\"message\":\"权威库已存在该部门\"}".getBytes(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8
        );
        when(rest.exchange(eq("http://dts-mdm:8089/api/internal/mdm/v1/orgs"), eq(HttpMethod.POST), any(HttpEntity.class), eq(String.class)))
            .thenThrow(conflict);

        OrganizationService orgService = new OrganizationService(
            orgRepo,
            userRepo,
            mock(KeycloakAdminClient.class),
            mock(KeycloakAuthService.class),
            "",
            "",
            false,
            "",
            "",
            "",
            "",
            new MdmGatewayProperties()
        );
        orgService.setMdmAuthorityWriteClient(
            new MdmAuthorityWriteClient(objectMapper, rest, "http://dts-mdm:8089", "tok", true)
        );

        assertThatThrownBy(() -> orgService.create("新建研发室", 1L, "测试", false, "DTS-NEW01"))
            .isInstanceOf(MdmAuthorityWriteClient.MdmAuthorityWriteException.class)
            .hasMessageContaining("权威库已存在该部门");

        // Must NOT write local cache when authoritative dts-mdm rejects!
        verify(orgRepo, never()).save(any(OrganizationNode.class));
    }
}
