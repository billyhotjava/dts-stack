package com.yuzhi.dts.ingestion.service.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.config.ApiProperties;
import com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionSchemaSnapshotRepository;
import com.yuzhi.dts.ingestion.service.etl.AirflowClient;
import com.yuzhi.dts.ingestion.service.etl.AirflowDagService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.web.client.MockServerRestTemplateCustomizer;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;

/**
 * Simulates an upgraded 1107 site whose database still retains legacy deployment assets
 * (dts-addax:6.0.8, stale jobDir/dagsDir, stale platform baseUrl/serviceToken).
 * Runtime execution must strictly follow deployed properties rather than stale DB rows.
 */
class DeploymentAssetUpgradeContractTest {

    @TempDir
    Path tempDir;

    @Test
    void upgradedSiteIgnoresStale1107DatabaseAssetsForDagAndPlatformCalls() throws Exception {
        Path deployedDagsDir = tempDir.resolve("deployed-dags");
        Files.createDirectories(deployedDagsDir);

        IngestionSettingsService settingsService = mock(IngestionSettingsService.class);
        when(settingsService.getSettings(IngestionSettingsService.SERVICE_ADDAX)).thenReturn(
            new IngestionSettingsService.SettingsSnapshot(Map.of(
                "enabled", true,
                "image", "dts-addax:6.0.8",
                "jobDir", "/legacy-1107/addax-jobs"
            ))
        );
        when(settingsService.getSettings(IngestionSettingsService.SERVICE_AIRFLOW)).thenReturn(
            new IngestionSettingsService.SettingsSnapshot(Map.of(
                "enabled", true,
                "dagsDir", "/legacy-1107/airflow-dags"
            ))
        );
        when(settingsService.getSettings(IngestionSettingsService.SERVICE_PLATFORM)).thenReturn(
            new IngestionSettingsService.SettingsSnapshot(Map.of(
                "catalogSyncOnDataSource", true,
                "baseUrl", "http://legacy-1107-platform:8081",
                "apiPath", "/legacy-api",
                "serviceName", "legacy-service",
                "serviceToken", "stale-1107-token"
            ))
        );

        AirflowProperties airflowProps = new AirflowProperties();
        airflowProps.setDagsDir(deployedDagsDir.toString());

        AddaxProperties addaxProps = new AddaxProperties();
        addaxProps.setImage("dts-addax:6.3.0");
        addaxProps.setJobDir(deployedDagsDir.toString());

        IngestionOutboundPlatformProperties platformProps = new IngestionOutboundPlatformProperties();
        platformProps.setBaseUrl("http://dts-platform:8081");
        platformProps.setApiPath("/api");
        platformProps.setServiceName("dts-ingestion");
        platformProps.setServiceToken("fresh-deployed-token");

        AirflowDagService dagService = new AirflowDagService(
            airflowProps,
            addaxProps,
            settingsService,
            mock(AirflowClient.class),
            new ApiProperties(),
            platformProps
        );

        IngestionTask task = new IngestionTask();
        task.setId(1107L);
        task.setName("upgrade_1107_smoke");
        task.setSourceType("postgresql");
        task.setSyncMode("full_refresh");
        task.setSyncSchedule("manual");
        task.setAddaxJobPath(deployedDagsDir.resolve("job.json").toString());

        String dagId = dagService.createExecutionDag(task, List.of());

        Path generatedDag = deployedDagsDir.resolve(dagId + ".py");
        assertThat(generatedDag).exists();
        String dagSource = Files.readString(generatedDag);
        assertThat(dagSource)
            .contains("dts-addax:6.3.0")
            .doesNotContain("dts-addax:6.0.8")
            .doesNotContain("/legacy-1107/")
            .doesNotContain("legacy-1107-platform");

        MockServerRestTemplateCustomizer customizer = new MockServerRestTemplateCustomizer();
        PlatformInfraClient platformClient = new PlatformInfraClient(
            new RestTemplateBuilder().additionalCustomizers(customizer),
            settingsService,
            new ObjectMapper(),
            platformProps,
            mock(IngestionSchemaSnapshotRepository.class)
        );
        MockRestServiceServer server = customizer.getServer();
        server.expect(requestTo("http://dts-platform:8081/api/internal/modeling/model-specs/existence"))
            .andExpect(header("X-DTS-Service", "dts-ingestion"))
            .andExpect(header("X-DTS-Service-Token", "fresh-deployed-token"))
            .andRespond(withSuccess("{\"status\":200,\"data\":[]}", MediaType.APPLICATION_JSON));

        assertThat(platformClient.existingModelIds(List.of())).isEmpty();
        server.verify();
    }
}
