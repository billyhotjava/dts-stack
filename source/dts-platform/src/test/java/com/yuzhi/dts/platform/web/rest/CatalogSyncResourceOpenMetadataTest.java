package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.CatalogFeatureProperties;
import com.yuzhi.dts.platform.domain.infra.InfraCatalogSyncRun;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.infra.InfraCatalogSyncRunRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.infra.AdminInfraClient;
import com.yuzhi.dts.platform.service.infra.InceptorDataSourceRegistry;
import com.yuzhi.dts.platform.service.infra.InceptorIntegrationCoordinator;
import com.yuzhi.dts.platform.service.infra.JdbcCatalogSyncService;
import com.yuzhi.dts.platform.service.infra.JdbcIntegrationCoordinator;
import com.yuzhi.dts.platform.service.infra.OpenMetadataSyncCoordinator;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class CatalogSyncResourceOpenMetadataTest {

    private InfraCatalogSyncRunRepository runRepository;
    private CatalogFeatureProperties features;
    private JdbcIntegrationCoordinator jdbcCoordinator;
    private OpenMetadataSyncCoordinator openMetadataCoordinator;
    private CatalogSyncResource resource;

    @BeforeEach
    void setUp() {
        runRepository = mock(InfraCatalogSyncRunRepository.class);
        features = new CatalogFeatureProperties();
        jdbcCoordinator = mock(JdbcIntegrationCoordinator.class);
        when(jdbcCoordinator.currentStatus()).thenReturn(JdbcIntegrationCoordinator.JdbcIntegrationStatus.empty());
        openMetadataCoordinator = mock(OpenMetadataSyncCoordinator.class);
        InceptorDataSourceRegistry registry = mock(InceptorDataSourceRegistry.class);
        when(registry.getActive()).thenReturn(Optional.empty());
        InfraDataSourceRepository dataSourceRepository = mock(InfraDataSourceRepository.class);
        when(dataSourceRepository.findByStatusIgnoreCase("ACTIVE")).thenReturn(List.of());
        AdminInfraClient adminInfraClient = mock(AdminInfraClient.class);
        when(adminInfraClient.fetchDefaultDataLake()).thenReturn(Optional.empty());
        InceptorIntegrationCoordinator inceptorCoordinator = mock(InceptorIntegrationCoordinator.class);
        when(inceptorCoordinator.currentStatus()).thenReturn(InceptorIntegrationCoordinator.IntegrationStatus.empty());
        resource = new CatalogSyncResource(
            inceptorCoordinator,
            jdbcCoordinator,
            registry,
            mock(JdbcCatalogSyncService.class),
            mock(AuditService.class),
            runRepository,
            dataSourceRepository,
            mock(CatalogDatasetRepository.class),
            features,
            new ObjectMapper().findAndRegisterModules(),
            adminInfraClient
        );
        ReflectionTestUtils.setField(resource, "openMetadataCoordinator", openMetadataCoordinator);
    }

    @Test
    void theOpenMetadataPipelineShowsItsLastRunAndPendingBatch() {
        when(openMetadataCoordinator.isEnabled()).thenReturn(true);
        when(openMetadataCoordinator.isAutoSyncEnabled()).thenReturn(true);
        InfraCatalogSyncRun run = new InfraCatalogSyncRun();
        run.setId(UUID.randomUUID());
        run.setIntegration("OPENMETADATA");
        run.setStatus("SUCCESS");
        run.setStartedAt(Instant.parse("2026-12-05T03:00:00Z"));
        run.setTablesDiscovered(620);
        run.setDetailsJson(
            "{\"message\":\"已提交待审批批次 META-1\",\"assetCount\":0,\"skippedCount\":0,\"failedCount\":0," +
            "\"discoveredCount\":620,\"createdCount\":0,\"sourceMissingCount\":2,\"pendingBatchNo\":\"META-1\",\"error\":null}"
        );
        when(runRepository.findTop100ByIntegrationOrderByStartedAtDesc("OPENMETADATA")).thenReturn(List.of(run));

        Map<String, Object> pipeline = resource.listPipelines().getData().get(0);

        assertThat(pipeline.get("id")).isEqualTo("openmetadata");
        assertThat(pipeline.get("integration")).isEqualTo("OPENMETADATA");
        assertThat(pipeline.get("status")).isEqualTo("SUCCESS");
        assertThat(pipeline.get("tablesFound")).isEqualTo(620);
        assertThat(pipeline.get("schedule")).isEqualTo("Cron: " + features.getAutoSyncCron());
        assertThat(pipeline.get("logLines").toString()).contains("发现表 620").contains("源端已不存在 2").contains("待审批批次：META-1");
    }

    @Test
    void theOpenMetadataPipelineIsManualUntilItsOwnSwitchIsOn() {
        when(openMetadataCoordinator.isEnabled()).thenReturn(true);
        when(openMetadataCoordinator.isAutoSyncEnabled()).thenReturn(false);
        when(runRepository.findTop100ByIntegrationOrderByStartedAtDesc("OPENMETADATA")).thenReturn(List.of());

        Map<String, Object> pipeline = resource.listPipelines().getData().get(0);

        assertThat(pipeline.get("schedule")).isEqualTo("手动触发");
        assertThat(pipeline.get("autoEnabled")).isEqualTo(false);
        assertThat(pipeline.get("status")).isEqualTo("IDLE");
    }

    @Test
    void noOpenMetadataPipelineIsListedWhenOpenMetadataIsOff() {
        when(openMetadataCoordinator.isEnabled()).thenReturn(false);

        assertThat(resource.listPipelines().getData()).isEmpty();
    }

    @Test
    void aRequestedOpenMetadataSyncStartsOnceAndLeavesOtherPipelinesAlone() {
        when(openMetadataCoordinator.isEnabled()).thenReturn(true);
        when(runRepository.findTop100ByIntegrationOrderByStartedAtDesc("OPENMETADATA")).thenReturn(List.of());

        resource.triggerSync(new CatalogSyncResource.SyncRequest(false, false, "核对新表", true));

        verify(openMetadataCoordinator).synchronizeAsync("api:核对新表", false);
        verify(jdbcCoordinator, never()).synchronizeAsync(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void existingTriggersDoNotStartAnOpenMetadataSync() {
        when(openMetadataCoordinator.isEnabled()).thenReturn(true);
        when(runRepository.findTop100ByIntegrationOrderByStartedAtDesc("OPENMETADATA")).thenReturn(List.of());

        resource.triggerSync(new CatalogSyncResource.SyncRequest(false, true, "manual", null));

        verify(openMetadataCoordinator, never()).synchronizeAsync(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void requestingAnOpenMetadataSyncWhileItIsOffIsRejected() {
        when(openMetadataCoordinator.isEnabled()).thenReturn(false);

        assertThatThrownBy(() -> resource.triggerSync(new CatalogSyncResource.SyncRequest(false, false, "manual", true)))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void aRejectedOpenMetadataRequestDoesNotStartJdbc() {
        when(openMetadataCoordinator.isEnabled()).thenReturn(false);

        assertThatThrownBy(() -> resource.triggerSync(new CatalogSyncResource.SyncRequest(false, true, "manual", true)))
            .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        verify(jdbcCoordinator, never()).synchronizeAsync(org.mockito.ArgumentMatchers.anyString());
    }
}
