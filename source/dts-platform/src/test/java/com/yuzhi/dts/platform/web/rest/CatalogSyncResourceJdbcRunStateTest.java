package com.yuzhi.dts.platform.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.config.CatalogFeatureProperties;
import com.yuzhi.dts.platform.domain.infra.InfraCatalogSyncRun;
import com.yuzhi.dts.platform.domain.service.InfraDataSource;
import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.repository.infra.InfraCatalogSyncRunRepository;
import com.yuzhi.dts.platform.repository.service.InfraDataSourceRepository;
import com.yuzhi.dts.platform.service.audit.AuditService;
import com.yuzhi.dts.platform.service.infra.AdminInfraClient;
import com.yuzhi.dts.platform.service.infra.InceptorDataSourceRegistry;
import com.yuzhi.dts.platform.service.infra.InceptorIntegrationCoordinator;
import com.yuzhi.dts.platform.service.infra.JdbcCatalogSyncService;
import com.yuzhi.dts.platform.service.infra.JdbcCatalogSyncService.JdbcSyncResult;
import com.yuzhi.dts.platform.service.infra.JdbcIntegrationCoordinator;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * S10DC-170: after "立即采集" the pipeline card, the run history and the logs must reflect the run that
 * just finished instead of the snapshot taken when the application started with an empty data lake.
 */
class CatalogSyncResourceJdbcRunStateTest {

    private static final UUID LAKE_ID = UUID.fromString("a0000000-0000-0000-0000-000000000001");

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final List<InfraCatalogSyncRun> persistedRuns = new ArrayList<>();
    private InfraCatalogSyncRunRepository runRepository;
    private InfraDataSourceRepository dataSourceRepository;
    private JdbcCatalogSyncService syncService;
    private JdbcIntegrationCoordinator coordinator;
    private CatalogSyncResource resource;
    private InfraDataSource lake;

    @BeforeEach
    void setUp() {
        runRepository = mock(InfraCatalogSyncRunRepository.class);
        when(runRepository.save(any(InfraCatalogSyncRun.class))).thenAnswer(invocation -> {
            InfraCatalogSyncRun run = invocation.getArgument(0);
            if (run.getId() == null) {
                run.setId(UUID.randomUUID());
                persistedRuns.add(run);
            }
            return run;
        });
        when(runRepository.findTop100ByIntegrationOrderByStartedAtDesc("JDBC")).thenAnswer(invocation ->
            persistedRuns
                .stream()
                .filter(run -> "JDBC".equals(run.getIntegration()))
                .sorted(Comparator.comparing(InfraCatalogSyncRun::getStartedAt).reversed())
                .toList()
        );
        when(runRepository.findById(any(UUID.class))).thenAnswer(invocation ->
            persistedRuns.stream().filter(run -> run.getId().equals(invocation.getArgument(0))).findFirst()
        );

        lake = new InfraDataSource();
        lake.setId(LAKE_ID);
        lake.setName("数仓 (biadmin)");
        lake.setType("POSTGRESQL");
        lake.setJdbcUrl("jdbc:postgresql://dts-pg:5432/biadmin");
        lake.setUsername("biadmin");
        lake.setStatus("ACTIVE");
        dataSourceRepository = mock(InfraDataSourceRepository.class);
        when(dataSourceRepository.findByStatusIgnoreCase("ACTIVE")).thenReturn(List.of(lake));
        when(dataSourceRepository.findById(LAKE_ID)).thenReturn(Optional.of(lake));

        CatalogFeatureProperties features = mock(CatalogFeatureProperties.class);
        when(features.isMultiSourceEnabled()).thenReturn(true);
        syncService = mock(JdbcCatalogSyncService.class);
        coordinator = new JdbcIntegrationCoordinator(
            syncService,
            features,
            mock(CatalogDatasetRepository.class),
            runRepository,
            objectMapper,
            dataSourceRepository
        );
        InceptorDataSourceRegistry registry = mock(InceptorDataSourceRegistry.class);
        when(registry.getActive()).thenReturn(Optional.empty());
        AdminInfraClient adminInfraClient = mock(AdminInfraClient.class);
        when(adminInfraClient.fetchDefaultDataLake()).thenReturn(Optional.empty());
        resource = new CatalogSyncResource(
            mock(InceptorIntegrationCoordinator.class),
            coordinator,
            registry,
            syncService,
            mock(AuditService.class),
            runRepository,
            dataSourceRepository,
            mock(CatalogDatasetRepository.class),
            features,
            objectMapper,
            adminInfraClient
        );
    }

    @Test
    void manualRunReplacesTheStartupSnapshotOnThePipelineAndInHistory() {
        // Startup sync saw an empty lake.
        when(syncService.synchronizeAllActive(any())).thenReturn(List.of(result(0, 0, 0, 0)));
        coordinator.synchronize("startup-auto");
        // The user lands a file and clicks "立即采集".
        when(syncService.synchronize(eq(lake), any(), eq(Boolean.TRUE))).thenReturn(result(1, 1, 1, 17));

        ApiResponse<Map<String, Object>> trigger = resource.triggerJdbcSync(LAKE_ID, new CatalogSyncResource.SingleSyncRequest("manual"));
        assertThat(trigger.getData().get("status")).isEqualTo("SUCCESS");

        Map<String, Object> pipeline = resource.listPipelines().getData().get(0);
        assertThat(pipeline.get("sourceId")).isEqualTo(LAKE_ID.toString());
        assertThat(pipeline.get("tablesFound")).isEqualTo(1);
        assertThat(pipeline.get("status")).isEqualTo("SUCCESS");
        @SuppressWarnings("unchecked")
        List<String> logLines = (List<String>) pipeline.get("logLines");
        assertThat(logLines).contains("Created 1, Updated 0, Removed 0", "Tables 1, Columns 17");

        List<Map<String, Object>> history = resource.listRuns("JDBC", 20, false, LAKE_ID).getData();
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("datasetsCreated")).isEqualTo(1);
        assertThat(history.get(0).get("tablesDiscovered")).isEqualTo(1);
        assertThat(history.get(0).get("columnsImported")).isEqualTo(17);
        assertThat(history.get(1).get("datasetsCreated")).isEqualTo(0);

        InfraCatalogSyncRun manualRun = persistedRuns
            .stream()
            .filter(run -> run.getReason().startsWith("single:"))
            .findFirst()
            .orElseThrow();
        assertThat(manualRun.getTablesDiscovered()).isEqualTo(1);
    }

    @Test
    void persistedManualRunWinsOverOlderInMemorySnapshotAfterRestart() {
        // A newer scheduled/manual run is persisted, but the in-memory snapshot is from an earlier batch.
        InfraCatalogSyncRun older = run(Instant.parse("2026-10-15T01:00:00Z"), result(0, 0, 0, 0));
        InfraCatalogSyncRun newer = run(Instant.parse("2026-10-15T02:00:00Z"), result(1, 1, 1, 17));
        persistedRuns.add(older);
        persistedRuns.add(newer);

        Map<String, Object> pipeline = resource.listPipelines().getData().get(0);

        assertThat(pipeline.get("tablesFound")).isEqualTo(1);
        assertThat(pipeline.get("lastRun")).isEqualTo(newer.getFinishedAt());
    }

    @Test
    void scheduledBatchNewerThanManualRunIsShown() {
        when(syncService.synchronize(eq(lake), any(), eq(Boolean.TRUE))).thenReturn(result(1, 1, 1, 17));
        resource.triggerJdbcSync(LAKE_ID, null);
        when(syncService.synchronizeAllActive(any())).thenReturn(List.of(result(2, 1, 1, 30)));

        coordinator.synchronize("scheduled");

        Map<String, Object> pipeline = resource.listPipelines().getData().get(0);
        assertThat(pipeline.get("tablesFound")).isEqualTo(2);
        List<Map<String, Object>> history = resource.listRuns("JDBC", 20, false, LAKE_ID).getData();
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("tablesDiscovered")).isEqualTo(2);
    }

    private InfraCatalogSyncRun run(Instant startedAt, JdbcSyncResult result) {
        InfraCatalogSyncRun run = new InfraCatalogSyncRun();
        run.setId(UUID.randomUUID());
        run.setIntegration("JDBC");
        run.setReason("single:manual");
        run.setStatus("SUCCESS");
        run.setStartedAt(startedAt);
        run.setFinishedAt(startedAt.plusSeconds(1));
        try {
            run.setDetailsJson(objectMapper.writeValueAsString(Map.of("single", true, "result", result)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        return run;
    }

    private JdbcSyncResult result(int discovered, int created, int tablesCreated, int columns) {
        return new JdbcSyncResult(
            LAKE_ID,
            "SUCCESS",
            null,
            68L,
            "PostgreSQL",
            "17",
            List.of("public"),
            discovered,
            created,
            discovered - created,
            tablesCreated,
            columns,
            0,
            0,
            0
        );
    }
}
