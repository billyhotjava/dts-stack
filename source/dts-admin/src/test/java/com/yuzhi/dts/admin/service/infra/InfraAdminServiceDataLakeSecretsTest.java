package com.yuzhi.dts.admin.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.admin.domain.InfraDataSource;
import com.yuzhi.dts.admin.repository.InfraDataSourceRepository;
import com.yuzhi.dts.admin.service.infra.dto.HiveConnectionTestResult;
import com.yuzhi.dts.admin.service.infra.dto.InfraDataSourceDto;
import com.yuzhi.dts.admin.service.infra.dto.JdbcConnectionTestRequest;
import com.yuzhi.dts.admin.service.infra.dto.PlatformDataLakeConfigResponse;
import com.yuzhi.dts.admin.service.infra.dto.UpsertInfraDataSourcePayload;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
class InfraAdminServiceDataLakeSecretsTest {

    @Mock
    private PlatformInfraClient platformInfraClient;

    @Mock
    private IngestionInfraClient ingestionInfraClient;

    @Mock
    private JdbcConnectionTestService jdbcConnectionTestService;

    @Mock
    private JdbcDriverCatalogService jdbcDriverCatalogService;

    @Mock
    private InfraDataSourceRepository repository;

    @Mock
    private JdbcTemplate jdbcTemplate;

    private InfraSecretService secretService;
    private InfraAdminService service;

    @BeforeEach
    void setUp() {
        secretService = AdminInfraSecretServiceTest.service(AdminInfraSecretServiceTest.TEST_KEY, false);
        service = new InfraAdminService(
            platformInfraClient,
            ingestionInfraClient,
            jdbcConnectionTestService,
            jdbcDriverCatalogService,
            repository,
            secretService,
            jdbcTemplate,
            new ObjectMapper(),
            true,
            5000
        );
        lenient()
            .when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(Object[].class)))
            .thenReturn(1);
    }

    @Test
    void heartbeat_usesSameJdbcCredentialsAsConnectionTest_andMissingPasswordIsDown() {
        InfraDataSource lake = lake();
        when(repository.findAll()).thenReturn(List.of(lake));
        when(jdbcConnectionTestService.testConnection(any())).thenReturn(failure("SQLState=08004; no password was provided"));
        service.reloadCache();

        service.heartbeat();

        ArgumentCaptor<JdbcConnectionTestRequest> captor = ArgumentCaptor.forClass(JdbcConnectionTestRequest.class);
        verify(jdbcConnectionTestService).testConnection(captor.capture());
        assertThat(captor.getValue().getJdbcUrl()).isEqualTo("jdbc:postgresql://dts-pg:5432/biadmin");
        assertThat(captor.getValue().getUsername()).isEqualTo("biadmin");
        assertThat(captor.getValue().getPassword()).isNull();
        assertThat(lake.getHeartbeatStatus()).isEqualTo("DOWN");
        assertThat(lake.getStatus()).isEqualTo("INACTIVE");
        assertThat(lake.getLastError()).contains("08004");
    }

    @Test
    void heartbeat_passesStoredPasswordAndReportsUpOnSuccess() {
        InfraDataSource lake = lake();
        secretService.applySecrets(lake, Map.of("password", "BiPwd#2026"));
        when(repository.findAll()).thenReturn(List.of(lake));
        HiveConnectionTestResult ok = new HiveConnectionTestResult();
        ok.setSuccess(true);
        ok.setElapsedMillis(4L);
        when(jdbcConnectionTestService.testConnection(any())).thenReturn(ok);
        service.reloadCache();

        service.heartbeat();

        ArgumentCaptor<JdbcConnectionTestRequest> captor = ArgumentCaptor.forClass(JdbcConnectionTestRequest.class);
        verify(jdbcConnectionTestService).testConnection(captor.capture());
        assertThat(captor.getValue().getPassword()).isEqualTo("BiPwd#2026");
        assertThat(lake.getHeartbeatStatus()).isEqualTo("UP");
    }

    @Test
    void listedDataLake_neverEchoesPassword() {
        InfraDataSource lake = lake();
        Map<String, Object> legacyTemplate = new LinkedHashMap<>();
        legacyTemplate.put("username", "biadmin");
        legacyTemplate.put("password", "legacy-plain");
        secretService.applySecrets(lake, Map.of("password", "BiPwd#2026", "destinationConfig", legacyTemplate));
        when(repository.findAll()).thenReturn(List.of(lake));
        service.reloadCache();

        InfraDataSourceDto dto = service.listDataSources().get(0);

        assertThat(dto.isPasswordConfigured()).isTrue();
        assertThat(dto.getDestinationConfig()).containsEntry("password", DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);
        assertThat(dto.getDestinationConfig().toString()).doesNotContain("legacy-plain").doesNotContain("BiPwd#2026");
    }

    @Test
    void update_withBlankPasswordKeepsStoredOne_andTemplateStoresOnlyReference() {
        InfraDataSource lake = lake();
        secretService.applySecrets(lake, Map.of("password", "BiPwd#2026"));
        when(repository.findById(lake.getId())).thenReturn(Optional.of(lake));
        lenient().when(repository.findAll()).thenReturn(List.of(lake));
        lenient().when(repository.findByDefaultedTrueAndIdNot(any())).thenReturn(List.of());

        UpsertInfraDataSourcePayload payload = new UpsertInfraDataSourcePayload();
        payload.setName(lake.getName());
        payload.setType("POSTGRESQL");
        payload.setJdbcUrl(lake.getJdbcUrl());
        payload.setUsername("biadmin");
        payload.setDefaulted(true);
        payload.setProps(Map.of("destinationDefinitionId", "postgresqlwriter"));
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("username", "biadmin");
        template.put("password", DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);
        payload.setSecrets(Map.of("destinationConfig", template));

        service.updateDataSource(lake.getId(), payload, "sysadmin");

        Map<String, Object> stored = secretService.readSecrets(lake);
        assertThat(stored).containsEntry("password", "BiPwd#2026");
        assertThat(stored.get("destinationConfig").toString()).doesNotContain("BiPwd#2026");
    }

    @Test
    void update_plaintextPasswordInTemplateIsMovedToSecrets() {
        InfraDataSource lake = lake();
        when(repository.findById(lake.getId())).thenReturn(Optional.of(lake));
        lenient().when(repository.findAll()).thenReturn(List.of(lake));

        UpsertInfraDataSourcePayload payload = new UpsertInfraDataSourcePayload();
        payload.setName(lake.getName());
        payload.setType("POSTGRESQL");
        payload.setJdbcUrl(lake.getJdbcUrl());
        payload.setUsername("biadmin");
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("password", "typed-in-json");
        payload.setSecrets(Map.of("destinationConfig", template));

        service.updateDataSource(lake.getId(), payload, "sysadmin");

        Map<String, Object> stored = secretService.readSecrets(lake);
        assertThat(stored).containsEntry("password", "typed-in-json");
        assertThat(stored.get("destinationConfig").toString()).doesNotContain("typed-in-json");
    }

    @Test
    void platformRuntimeConfig_resolvesPasswordReferenceServerSide() {
        InfraDataSource lake = lake();
        Map<String, Object> template = new LinkedHashMap<>();
        template.put("username", "biadmin");
        template.put("password", DataLakeSecretPolicy.PASSWORD_PLACEHOLDER);
        secretService.applySecrets(lake, Map.of("password", "BiPwd#2026", "destinationConfig", template));
        when(repository.findAll()).thenReturn(List.of(lake));
        when(repository.findById(lake.getId())).thenReturn(Optional.of(lake));
        service.reloadCache();

        PlatformDataLakeConfigResponse resp = service.currentPlatformDefaultDataLakeConfig().orElseThrow();

        assertThat(resp.getPassword()).isEqualTo("BiPwd#2026");
        assertThat(resp.getDestinationConfig()).containsEntry("password", "BiPwd#2026");
    }

    private static HiveConnectionTestResult failure(String message) {
        HiveConnectionTestResult result = new HiveConnectionTestResult();
        result.setSuccess(false);
        result.setMessage(message);
        result.setElapsedMillis(3L);
        return result;
    }

    private static InfraDataSource lake() {
        InfraDataSource lake = new InfraDataSource();
        lake.setId(UUID.randomUUID());
        lake.setName("数仓 (biadmin)");
        lake.setType("postgres");
        lake.setJdbcUrl("jdbc:postgresql://dts-pg:5432/biadmin");
        lake.setUsername("biadmin");
        lake.setStatus("ACTIVE");
        lake.setDefaulted(true);
        lake.setHeartbeatStatus("UP");
        return lake;
    }
}
