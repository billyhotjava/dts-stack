package com.yuzhi.dts.dataservice.mdm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.dataservice.config.DataserviceProperties;
import com.yuzhi.dts.dataservice.config.MdmClientProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * V225-F6 (S4/T03): verifies AdminOpenMdmClient default dts-admin path, optional dts.mdm.base-url
 * switchover, token fallback, wire payload parity, and resilience when dts-mdm is unreachable.
 */
class AdminOpenMdmClientTest {

    private static final Path FIXTURES = Path.of("../dts-common/src/test/resources/contracts/open-mdm/v1");
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void defaultsToDtsAdminWhenMdmBaseUrlIsBlank() throws Exception {
        String deptsFixture = Files.readString(FIXTURES.resolve("depts.json"));
        String usersFixture = Files.readString(FIXTURES.resolve("users.json"));

        RestClient.Builder adminBuilder = RestClient.builder().baseUrl("http://dts-admin:8081");
        MockRestServiceServer adminServer = MockRestServiceServer.bindTo(adminBuilder).build();
        adminServer
            .expect(requestTo("http://dts-admin:8081/api/internal/open-mdm/v1/depts"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-Service", "dts-dataservice"))
            .andExpect(header("X-DTS-Service-Token", "admin-tok"))
            .andRespond(withSuccess(deptsFixture, MediaType.APPLICATION_JSON));
        adminServer
            .expect(requestTo("http://dts-admin:8081/api/internal/open-mdm/v1/users"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-Service", "dts-dataservice"))
            .andExpect(header("X-DTS-Service-Token", "admin-tok"))
            .andRespond(withSuccess(usersFixture, MediaType.APPLICATION_JSON));

        RestClient.Builder mdmBuilder = RestClient.builder();
        MockRestServiceServer mdmServer = MockRestServiceServer.bindTo(mdmBuilder).build();

        DataserviceProperties props = new DataserviceProperties();
        props.getAdmin().setServiceToken("admin-tok");
        MdmClientProperties mdmProps = new MdmClientProperties(); // base-url blank -> default fallback!

        AdminOpenMdmClient client = new AdminOpenMdmClient(adminBuilder.build(), mdmBuilder.build(), props, mdmProps, mapper);

        assertThat(client.activeSource()).isEqualTo("dts-admin");
        MdmExportResponse<MdmDept> depts = client.fetchDepts();
        MdmExportResponse<MdmUser> users = client.fetchUsers();
        assertThat(depts.count()).isEqualTo(4);
        assertThat(users.count()).isEqualTo(4);
        adminServer.verify();
        mdmServer.verify();
    }

    @Test
    void switchesToDtsMdmWhenBaseUrlIsConfiguredAndProducesIdenticalParity() throws Exception {
        String deptsFixture = Files.readString(FIXTURES.resolve("depts.json"));
        String usersFixture = Files.readString(FIXTURES.resolve("users.json"));

        RestClient.Builder adminBuilder = RestClient.builder().baseUrl("http://dts-admin:8081");
        MockRestServiceServer adminServer = MockRestServiceServer.bindTo(adminBuilder).build();

        RestClient.Builder mdmBuilder = RestClient.builder().baseUrl("http://dts-mdm:8089");
        MockRestServiceServer mdmServer = MockRestServiceServer.bindTo(mdmBuilder).build();
        mdmServer
            .expect(requestTo("http://dts-mdm:8089/api/internal/open-mdm/v1/depts"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-Service", "dts-dataservice"))
            .andExpect(header("X-DTS-Service-Token", "mdm-tok"))
            .andRespond(withSuccess(deptsFixture, MediaType.APPLICATION_JSON));
        mdmServer
            .expect(requestTo("http://dts-mdm:8089/api/internal/open-mdm/v1/users"))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header("X-DTS-Service", "dts-dataservice"))
            .andExpect(header("X-DTS-Service-Token", "mdm-tok"))
            .andRespond(withSuccess(usersFixture, MediaType.APPLICATION_JSON));

        DataserviceProperties props = new DataserviceProperties();
        props.getAdmin().setServiceToken("admin-tok");
        MdmClientProperties mdmProps = new MdmClientProperties();
        mdmProps.setBaseUrl("http://dts-mdm:8089/");
        mdmProps.setServiceToken("mdm-tok");

        AdminOpenMdmClient client = new AdminOpenMdmClient(adminBuilder.build(), mdmBuilder.build(), props, mdmProps, mapper);

        assertThat(client.activeSource()).isEqualTo("dts-mdm");
        MdmExportResponse<MdmDept> depts = client.fetchDepts();
        MdmExportResponse<MdmUser> users = client.fetchUsers();
        assertThat(depts.version()).isEqualTo("v1");
        assertThat(depts.items()).extracting(MdmDept::deptCode).containsExactly("9012", "901201", "901299", "LOCAL01");
        assertThat(users.items()).extracting(MdmUser::userCode).containsExactly("zhangsan", "lisi", "wangwu", "local_user");
        mdmServer.verify();
        adminServer.verify(); // zero calls hit dts-admin!
    }

    @Test
    void fallsBackToAdminServiceTokenWhenMdmServiceTokenIsBlank() throws Exception {
        String deptsFixture = Files.readString(FIXTURES.resolve("depts.json"));

        RestClient.Builder adminBuilder = RestClient.builder().baseUrl("http://dts-admin:8081");
        RestClient.Builder mdmBuilder = RestClient.builder().baseUrl("http://dts-mdm:8089");
        MockRestServiceServer mdmServer = MockRestServiceServer.bindTo(mdmBuilder).build();
        mdmServer
            .expect(requestTo("http://dts-mdm:8089/api/internal/open-mdm/v1/depts"))
            .andExpect(header("X-DTS-Service-Token", "shared-admin-tok"))
            .andRespond(withSuccess(deptsFixture, MediaType.APPLICATION_JSON));

        DataserviceProperties props = new DataserviceProperties();
        props.getAdmin().setServiceToken("shared-admin-tok");
        MdmClientProperties mdmProps = new MdmClientProperties();
        mdmProps.setBaseUrl("http://dts-mdm:8089");
        // mdmProps.serviceToken left blank -> falls back to admin token

        AdminOpenMdmClient client = new AdminOpenMdmClient(adminBuilder.build(), mdmBuilder.build(), props, mdmProps, mapper);
        assertThat(client.fetchDepts().count()).isEqualTo(4);
        mdmServer.verify();
    }

    @Test
    void unreachableMdmPreservesExistingLocalSnapshotWithoutCrashing() {
        RestClient.Builder adminBuilder = RestClient.builder().baseUrl("http://dts-admin:8081");
        RestClient.Builder mdmBuilder = RestClient.builder().baseUrl("http://dts-mdm:8089");
        MockRestServiceServer mdmServer = MockRestServiceServer.bindTo(mdmBuilder).build();
        mdmServer
            .expect(requestTo("http://dts-mdm:8089/api/internal/open-mdm/v1/depts"))
            .andRespond(request -> {
                throw new ResourceAccessException("Connection refused", new IOException("Connection refused"));
            });

        DataserviceProperties props = new DataserviceProperties();
        props.getAdmin().setServiceToken("admin-tok");
        MdmClientProperties mdmProps = new MdmClientProperties();
        mdmProps.setBaseUrl("http://dts-mdm:8089");

        AdminOpenMdmClient client = new AdminOpenMdmClient(adminBuilder.build(), mdmBuilder.build(), props, mdmProps, mapper);
        MdmSnapshotRepository repository = mock(MdmSnapshotRepository.class);
        when(repository.findState(any())).thenReturn(Optional.empty());
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());

        MdmSnapshotSyncService sync = new MdmSnapshotSyncService(
            client,
            repository,
            new TransactionTemplate(tm),
            mapper,
            props,
            Clock.fixed(Instant.parse("2026-12-02T04:00:00Z"), ZoneOffset.UTC)
        );

        assertThat(sync.syncDepts()).isEqualTo(MdmSnapshotSyncService.Outcome.FAILED);
        verify(repository).markFailure(MdmDataset.DEPTS, "TRANSPORT_IOException", Instant.parse("2026-12-02T04:00:00Z"));
        verify(repository, never()).replaceDepts(anyList(), any(), any(), any());
        mdmServer.verify();
    }

    @Test
    void rejectsSyncWhenNeitherMdmNorAdminTokenIsConfigured() {
        DataserviceProperties props = new DataserviceProperties();
        MdmClientProperties mdmProps = new MdmClientProperties();
        mdmProps.setBaseUrl("http://dts-mdm:8089");
        AdminOpenMdmClient client = new AdminOpenMdmClient(
            RestClient.builder().build(),
            RestClient.builder().baseUrl("http://dts-mdm:8089").build(),
            props,
            mdmProps,
            mapper
        );
        assertThatThrownBy(client::fetchDepts)
            .isInstanceOf(AdminOpenMdmClient.SyncFailure.class)
            .extracting(ex -> ((AdminOpenMdmClient.SyncFailure) ex).code())
            .isEqualTo("SERVICE_TOKEN_NOT_CONFIGURED");
    }
}
