package com.yuzhi.dts.platform.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.infra.InfraConnector;
import com.yuzhi.dts.platform.repository.infra.InfraConnectorRepository;
import com.yuzhi.dts.platform.service.infra.dto.ConnectorDriverBindingDto;
import com.yuzhi.dts.platform.service.infra.dto.InfraConnectorDto;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ConnectorRegistryServiceTest {

    @Mock
    private InfraConnectorRepository connectorRepository;

    @Mock
    private ConnectorDriverBindingService driverBindingService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ConnectorRegistryService service;

    @BeforeEach
    void setUp() {
        service = new ConnectorRegistryService(connectorRepository, objectMapper, driverBindingService);
    }

    @Test
    void listIncludesDriverReadinessFromInstalledInventory() {
        InfraConnector connector = connector("mysql", "MySQL");
        ConnectorDriverBindingDto driver = new ConnectorDriverBindingDto(
            "BUNDLED",
            "READY",
            "com.mysql.cj.jdbc.Driver",
            "mysql-connector-j-9.7.0.jar",
            "9.7.0",
            "17",
            "连接器驱动已就绪"
        );
        when(connectorRepository.findByStatusIgnoreCaseOrderByDisplayOrderAscConnectorKeyAsc("ACTIVE")).thenReturn(
            List.of(connector)
        );
        when(driverBindingService.installedDrivers()).thenReturn(List.of());
        when(driverBindingService.resolve(connector, List.of())).thenReturn(driver);

        List<InfraConnectorDto> result = service.list(null, false);

        assertThat(result).singleElement().extracting(InfraConnectorDto::driver).isEqualTo(driver);
        verify(driverBindingService).installedDrivers();
    }

    @Test
    void seedBindsInceptorToPackagedQuarkDriver() throws Exception {
        when(connectorRepository.findByConnectorKeyIgnoreCase(any())).thenReturn(Optional.empty());
        when(connectorRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.seedBuiltInConnectors();

        ArgumentCaptor<InfraConnector> captor = ArgumentCaptor.forClass(InfraConnector.class);
        verify(connectorRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        InfraConnector inceptor = captor
            .getAllValues()
            .stream()
            .filter(item -> "inceptor".equals(item.getConnectorKey()))
            .findFirst()
            .orElseThrow();
        Map<String, Object> compatibility = objectMapper.readValue(
            inceptor.getCompatibilityPayload(),
            new TypeReference<Map<String, Object>>() {}
        );
        assertThat(compatibility)
            .containsEntry("driverPolicy", "BUNDLED")
            .containsEntry("driverClass", "io.transwarp.jdbc.QuarkDriver");
    }

    @Test
    void seedRegistersKingbaseAndOpenGaussWithPgCompatibleDefaults() throws Exception {
        when(connectorRepository.findByConnectorKeyIgnoreCase(any())).thenReturn(Optional.empty());
        when(connectorRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.seedBuiltInConnectors();

        ArgumentCaptor<InfraConnector> captor = ArgumentCaptor.forClass(InfraConnector.class);
        verify(connectorRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());

        InfraConnector kingbase = captor
            .getAllValues()
            .stream()
            .filter(item -> "kingbase".equals(item.getConnectorKey()))
            .findFirst()
            .orElseThrow();
        Map<String, Object> kingbaseCompat = objectMapper.readValue(
            kingbase.getCompatibilityPayload(),
            new TypeReference<Map<String, Object>>() {}
        );
        Map<String, Object> kingbaseSchema = objectMapper.readValue(
            kingbase.getConfigSchemaPayload(),
            new TypeReference<Map<String, Object>>() {}
        );
        assertThat(kingbaseCompat)
            .containsEntry("driverClass", "com.kingbase8.Driver")
            .containsEntry("driverPolicy", "ADMIN_PROVIDED")
            .containsEntry("sqlDialect", "postgresql");
        @SuppressWarnings("unchecked")
        Map<String, Object> kingbaseDefaults = (Map<String, Object>) kingbaseSchema.get("defaults");
        assertThat(kingbaseDefaults)
            .containsEntry("driverClass", "com.kingbase8.Driver")
            .containsEntry("defaultPort", 54321);

        InfraConnector openGauss = captor
            .getAllValues()
            .stream()
            .filter(item -> "opengauss".equals(item.getConnectorKey()))
            .findFirst()
            .orElseThrow();
        Map<String, Object> openGaussCompat = objectMapper.readValue(
            openGauss.getCompatibilityPayload(),
            new TypeReference<Map<String, Object>>() {}
        );
        Map<String, Object> openGaussSchema = objectMapper.readValue(
            openGauss.getConfigSchemaPayload(),
            new TypeReference<Map<String, Object>>() {}
        );
        assertThat(openGauss.getSourceType()).isEqualTo("opengauss");
        assertThat(openGaussCompat)
            .containsEntry("driverClass", "org.opengauss.Driver")
            .containsEntry("driverPolicy", "ADMIN_PROVIDED")
            .containsEntry("sqlDialect", "postgresql");
        @SuppressWarnings("unchecked")
        Map<String, Object> openGaussDefaults = (Map<String, Object>) openGaussSchema.get("defaults");
        assertThat(openGaussDefaults)
            .containsEntry("driverClass", "org.opengauss.Driver")
            .containsEntry("defaultPort", 5432);
    }

    @Test
    void seedRegistersAllBuiltInXinchuangAndEnterpriseIntegrationPresets() {
        when(connectorRepository.findByConnectorKeyIgnoreCase(any())).thenReturn(Optional.empty());
        when(connectorRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.seedBuiltInConnectors();

        ArgumentCaptor<InfraConnector> captor = ArgumentCaptor.forClass(InfraConnector.class);
        verify(connectorRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());

        List<String> keys = captor.getAllValues().stream().map(InfraConnector::getConnectorKey).toList();
        assertThat(keys)
            .containsExactlyInAnyOrder(
                // Standard & big-data JDBC
                "postgresql",
                "mysql",
                "oracle",
                "sqlserver",
                "clickhouse",
                "hive",
                "inceptor",
                "jdbc",
                // Xinchuang JDBC
                "dm",
                "kingbase",
                "opengauss",
                "gbase",
                // File & external & stream
                "excel",
                "csv",
                "json",
                "sftp",
                "minio",
                "kafka",
                // Generic HTTP API + GAP-04 ERP / PLM / QMIS presets
                "http-api",
                "erp_yonbip_opm",
                "plm_http",
                "qmis_http"
            );
    }

    @Test
    void seedRegistersErpPlmQmisPresetsWithApiHttpEngineAndZeroHardcodedSecrets() throws Exception {
        when(connectorRepository.findByConnectorKeyIgnoreCase(any())).thenReturn(Optional.empty());
        when(connectorRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.seedBuiltInConnectors();

        ArgumentCaptor<InfraConnector> captor = ArgumentCaptor.forClass(InfraConnector.class);
        verify(connectorRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());

        Map<String, InfraConnector> byKey = captor
            .getAllValues()
            .stream()
            .collect(java.util.stream.Collectors.toMap(InfraConnector::getConnectorKey, item -> item));

        // 1. ERP (YonBIP OPM)
        InfraConnector erp = byKey.get("erp_yonbip_opm");
        assertThat(erp).isNotNull();
        assertThat(erp.getCategory()).isEqualTo("API");
        assertThat(erp.getSourceType()).isEqualTo("httpreader");
        assertThat(erp.getDefaultEngine()).isEqualTo("API_HTTP");
        assertThat(erp.getStatus()).isEqualTo("ACTIVE");

        Map<String, Object> erpSchema = readMap(erp.getConfigSchemaPayload());
        Map<String, Object> erpCompat = readMap(erp.getCompatibilityPayload());
        Map<String, Object> erpCaps = readMap(erp.getCapabilitiesPayload());
        List<String> erpSensitive = readList(erp.getSensitiveFieldsPayload());

        assertThat(erpCaps)
            .containsEntry("connectionTest", true)
            .containsEntry("schemaDiscover", true)
            .containsEntry("fullRefresh", true)
            .containsEntry("timestampIncremental", true)
            .containsEntry("odsGeneration", true);
        assertThat(readStringList(erpSchema, "required")).contains("baseUrl", "bizCenter", "clientId", "clientSecret", "publicKey");
        assertThat(readStringList(erpSchema, "authTypes")).contains("jwtLogin", "oauth2ClientCredentials");
        assertThat(readStringList(erpSchema, "recommendedSyncModes")).contains("FULL", "INCREMENTAL_TIMESTAMP");
        assertThat(erpSensitive).contains("clientSecret", "publicKey", "password", "token");
        assertThat(erpCompat)
            .containsEntry("integrationDomain", "ERP")
            .containsEntry("engine", "API_HTTP");

        // 2. PLM (HTTP)
        InfraConnector plm = byKey.get("plm_http");
        assertThat(plm).isNotNull();
        assertThat(plm.getCategory()).isEqualTo("API");
        assertThat(plm.getSourceType()).isEqualTo("httpreader");
        assertThat(plm.getDefaultEngine()).isEqualTo("API_HTTP");

        Map<String, Object> plmSchema = readMap(plm.getConfigSchemaPayload());
        Map<String, Object> plmCompat = readMap(plm.getCompatibilityPayload());
        assertThat(readStringList(plmSchema, "required")).contains("baseUrl", "method", "path", "targetTable");
        assertThat(readStringList(plmSchema, "authTypes")).contains("oauth2ClientCredentials", "bearerToken", "apiKey");
        assertThat(readStringList(plmSchema, "recommendedSyncModes")).contains("FULL", "INCREMENTAL_TIMESTAMP");
        assertThat(plmCompat)
            .containsEntry("integrationDomain", "PLM")
            .containsEntry("engine", "API_HTTP");

        // 3. QMIS (HTTP)
        InfraConnector qmis = byKey.get("qmis_http");
        assertThat(qmis).isNotNull();
        assertThat(qmis.getCategory()).isEqualTo("API");
        assertThat(qmis.getSourceType()).isEqualTo("httpreader");
        assertThat(qmis.getDefaultEngine()).isEqualTo("API_HTTP");

        Map<String, Object> qmisSchema = readMap(qmis.getConfigSchemaPayload());
        Map<String, Object> qmisCompat = readMap(qmis.getCompatibilityPayload());
        assertThat(readStringList(qmisSchema, "required")).contains("baseUrl", "method", "path", "targetTable");
        assertThat(readStringList(qmisSchema, "authTypes")).contains("bearerToken", "apiKey", "oauth2ClientCredentials");
        assertThat(readStringList(qmisSchema, "recommendedSyncModes")).contains("FULL", "INCREMENTAL_TIMESTAMP", "APPEND");
        assertThat(qmisCompat)
            .containsEntry("integrationDomain", "QMIS")
            .containsEntry("engine", "API_HTTP");

        // 4. Zero hardcoded URLs or credentials across all enterprise presets
        for (InfraConnector preset : List.of(erp, plm, qmis)) {
            assertThat(preset.getConfigSchemaPayload()).doesNotContain("http://").doesNotContain("https://");
            assertThat(preset.getCompatibilityPayload()).doesNotContain("http://").doesNotContain("https://");
            @SuppressWarnings("unchecked")
            Map<String, Object> defaults = (Map<String, Object>) readMap(preset.getConfigSchemaPayload()).get("defaults");
            assertThat(defaults)
                .doesNotContainKeys("baseUrl", "password", "clientSecret", "publicKey", "token", "apiKey", "secret")
                .containsEntry("readerType", "httpreader");
        }
    }

    private Map<String, Object> readMap(String payload) throws Exception {
        return objectMapper.readValue(payload, new TypeReference<Map<String, Object>>() {});
    }

    private List<String> readList(String payload) throws Exception {
        return objectMapper.readValue(payload, new TypeReference<List<String>>() {});
    }

    @SuppressWarnings("unchecked")
    private List<String> readStringList(Map<String, Object> map, String key) {
        return (List<String>) map.get(key);
    }

    private InfraConnector connector(String key, String name) {
        InfraConnector connector = new InfraConnector();
        connector.setConnectorKey(key);
        connector.setName(name);
        connector.setCategory("DATABASE");
        connector.setSourceType(key);
        connector.setDefaultEngine("ADDAX");
        connector.setStatus("ACTIVE");
        connector.setDisplayOrder(10);
        return connector;
    }
}
