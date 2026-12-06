package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionConnectorCapability;
import com.yuzhi.dts.ingestion.repository.IngestionConnectorCapabilityRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ConnectorCapabilityServiceTest {

    @Test
    void ensureDefaults_seedsApiAuthProvidersWithEnabledContract() {
        IngestionConnectorCapabilityRepository repository = mock(IngestionConnectorCapabilityRepository.class);
        ObjectMapper objectMapper = new ObjectMapper();
        when(repository.findByConnectorTypeIgnoreCase(anyString())).thenReturn(Optional.empty());

        ConnectorCapabilityService service = new ConnectorCapabilityService(repository, objectMapper);

        service.ensureDefaults();

        ArgumentCaptor<IngestionConnectorCapability> captor = ArgumentCaptor.forClass(IngestionConnectorCapability.class);
        verify(repository, times(4)).save(captor.capture());
        IngestionConnectorCapability apiCapability = captor
            .getAllValues()
            .stream()
            .filter(entity -> "api".equals(entity.getConnectorType()))
            .findFirst()
            .orElseThrow();

        Map<String, Object> constraints = objectMapper.convertValue(
            apiCapability.getConstraintsJson(),
            new TypeReference<Map<String, Object>>() {}
        );
        assertThat(constraints).containsEntry("contractVersion", "1.2.0");
        assertThat((List<?>) constraints.get("authProviders"))
            .anySatisfy(provider -> assertAuthProvider(provider, "jwtLogin", true))
            .anySatisfy(provider -> assertAuthProvider(provider, "customSignature", false))
            .anySatisfy(provider -> assertAuthProvider(provider, "mtls", false));
    }

    @Test
    @SuppressWarnings("unchecked")
    void ensureDefaults_seedsSyncStrategyMatrixForAllConnectorCategories() {
        IngestionConnectorCapabilityRepository repository = mock(IngestionConnectorCapabilityRepository.class);
        ObjectMapper objectMapper = new ObjectMapper();
        when(repository.findByConnectorTypeIgnoreCase(anyString())).thenReturn(Optional.empty());

        ConnectorCapabilityService service = new ConnectorCapabilityService(repository, objectMapper);
        service.ensureDefaults();

        ArgumentCaptor<IngestionConnectorCapability> captor = ArgumentCaptor.forClass(IngestionConnectorCapability.class);
        verify(repository, times(4)).save(captor.capture());

        Map<String, Map<String, Object>> byType = new java.util.LinkedHashMap<>();
        for (IngestionConnectorCapability entity : captor.getAllValues()) {
            byType.put(
                entity.getConnectorType(),
                objectMapper.convertValue(entity.getConstraintsJson(), new TypeReference<Map<String, Object>>() {})
            );
        }

        // JDBC (addax): supports all three strategies, with bounded replay requiring PK + lookback
        Map<String, Object> jdbc = byType.get("addax");
        assertThat(jdbc).containsEntry("connectorCategory", ConnectorCapabilityService.CATEGORY_JDBC);
        assertThat((List<String>) jdbc.get("supportedSyncStrategies")).containsExactly(
            ConnectorCapabilityService.STRATEGY_FULL_REFRESH,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );
        Map<String, Object> jdbcStrategies = (Map<String, Object>) jdbc.get("syncStrategies");
        Map<String, Object> jdbcAppend = (Map<String, Object>) jdbcStrategies.get(
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND
        );
        assertThat(jdbcAppend).containsEntry("supported", true);
        assertThat((String) jdbcAppend.get("boundaryNote"))
            .contains("服务端游标")
            .doesNotContain("ctid");
        Map<String, Object> jdbcBoundedReplay = (Map<String, Object>) jdbcStrategies.get(
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );
        assertThat(jdbcBoundedReplay).containsEntry("supported", true);
        assertThat((List<String>) jdbcBoundedReplay.get("requires"))
            .contains("incrementalColumn", "primaryKeyColumn", "lookbackSeconds");
        assertThat((String) jdbcBoundedReplay.get("boundaryNote")).contains("主键").contains("回看");

        // API: supports FULL_REFRESH, cursor INCREMENTAL_APPEND, and business-key INCREMENTAL_UPDATE
        Map<String, Object> api = byType.get("api");
        assertThat(api).containsEntry("connectorCategory", ConnectorCapabilityService.CATEGORY_API);
        assertThat(api).containsEntry("supportsBusinessKeyUpsert", true);
        assertThat((List<String>) api.get("supportedSyncStrategies")).containsExactly(
            ConnectorCapabilityService.STRATEGY_FULL_REFRESH,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );
        Map<String, Object> apiStrategies = (Map<String, Object>) api.get("syncStrategies");
        assertThat((Map<String, Object>) apiStrategies.get(ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND))
            .containsEntry("supported", true);
        Map<String, Object> apiUpdate = (Map<String, Object>) apiStrategies.get(
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );
        assertThat(apiUpdate).containsEntry("supported", true);
        assertThat((List<String>) apiUpdate.get("requires")).contains("cursor", "businessKeyFields");
        assertThat((String) apiUpdate.get("boundaryNote")).contains("businessKeyFields");

        // FILE: supports FULL_REFRESH & file-batch INCREMENTAL_APPEND, not row-level watermark update
        Map<String, Object> file = byType.get("file");
        assertThat(file).containsEntry("connectorCategory", ConnectorCapabilityService.CATEGORY_FILE);
        assertThat((List<String>) file.get("supportedSyncStrategies")).containsExactly(
            ConnectorCapabilityService.STRATEGY_FULL_REFRESH,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND
        );
        Map<String, Object> fileStrategies = (Map<String, Object>) file.get("syncStrategies");
        Map<String, Object> fileAppend = (Map<String, Object>) fileStrategies.get(
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND
        );
        assertThat(fileAppend).containsEntry("supported", true);
        assertThat((String) fileAppend.get("boundaryNote")).contains("文件").contains("行级水位");
        Map<String, Object> fileBoundedReplay = (Map<String, Object>) fileStrategies.get(
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );
        assertThat(fileBoundedReplay).containsEntry("supported", false);

        // KAFKA: supports Offset INCREMENTAL_APPEND and primaryKeyColumns INCREMENTAL_UPDATE
        Map<String, Object> kafka = byType.get("kafka");
        assertThat(kafka).containsEntry("connectorCategory", ConnectorCapabilityService.CATEGORY_KAFKA);
        assertThat(kafka).containsEntry("supportsBusinessKeyUpsert", true);
        assertThat(kafka).containsEntry("supportsSsl", true);
        assertThat((List<String>) kafka.get("supportedSyncStrategies")).containsExactly(
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );
        Map<String, Object> kafkaStrategies = (Map<String, Object>) kafka.get("syncStrategies");
        assertThat((Map<String, Object>) kafkaStrategies.get(ConnectorCapabilityService.STRATEGY_FULL_REFRESH))
            .containsEntry("supported", false);
        Map<String, Object> kafkaUpdate = (Map<String, Object>) kafkaStrategies.get(
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );
        assertThat(kafkaUpdate).containsEntry("supported", true);
        assertThat((List<String>) kafkaUpdate.get("requires")).contains("bootstrapServers", "topic", "primaryKeyColumns");
        assertThat((String) kafkaUpdate.get("boundaryNote")).contains("primaryKeyColumns");
    }

    @Test
    void syncStrategyMatrixAndBackwardCompatibleSyncModeResolution() {
        IngestionConnectorCapabilityRepository repository = mock(IngestionConnectorCapabilityRepository.class);
        ObjectMapper objectMapper = new ObjectMapper();
        when(repository.findByConnectorTypeIgnoreCase(anyString())).thenReturn(Optional.empty());

        ConnectorCapabilityService service = new ConnectorCapabilityService(repository, objectMapper);

        Map<String, ConnectorCapabilityService.ConnectorSyncStrategyProfile> matrix = service.getSyncStrategyMatrix();
        assertThat(matrix.keySet()).containsExactly(
            ConnectorCapabilityService.CATEGORY_JDBC,
            ConnectorCapabilityService.CATEGORY_API,
            ConnectorCapabilityService.CATEGORY_FILE,
            ConnectorCapabilityService.CATEGORY_KAFKA
        );

        assertThat(service.resolveSupportedSyncStrategies("jdbc")).containsExactly(
            ConnectorCapabilityService.STRATEGY_FULL_REFRESH,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );
        assertThat(service.resolveSupportedSyncStrategies("http")).containsExactly(
            ConnectorCapabilityService.STRATEGY_FULL_REFRESH,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );
        assertThat(service.resolveSupportedSyncStrategies("file")).containsExactly(
            ConnectorCapabilityService.STRATEGY_FULL_REFRESH,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND
        );
        assertThat(service.resolveSupportedSyncStrategies("kafka")).containsExactly(
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_APPEND,
            ConnectorCapabilityService.STRATEGY_INCREMENTAL_UPDATE_BOUNDED_REPLAY
        );

        // Existing syncMode contracts remain 100% backward-compatible
        assertThat(service.resolveSupportedSyncModes("file")).containsExactly("full_refresh");
        assertThat(service.resolveSupportedSyncModes("api")).containsExactly("full_refresh", "incremental");
        assertThat(service.resolveSupportedSyncModes("addax")).containsExactly("full_refresh", "incremental", "realtime");
        assertThat(service.resolveSupportedSyncModes("kafka")).containsExactly("realtime", "incremental");
    }

    @SuppressWarnings("unchecked")
    private static void assertAuthProvider(Object provider, String id, boolean enabled) {
        assertThat(provider).isInstanceOf(Map.class);
        assertThat((Map<String, Object>) provider).containsEntry("id", id).containsEntry("enabled", enabled);
    }
}
