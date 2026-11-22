package com.yuzhi.dts.ingestion.web.rest;

import static org.mockito.Mockito.anyMap;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuzhi.dts.ingestion.service.audit.AuditService;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.MediaType;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(InfraSettingsResource.class)
@AutoConfigureMockMvc(addFilters = false)
class InfraSettingsResourceTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private IngestionSettingsService settingsService;

    @MockBean
    private com.yuzhi.dts.ingestion.config.AddaxProperties addaxProperties;

    @MockBean
    private com.yuzhi.dts.ingestion.config.AirflowProperties airflowProperties;

    @MockBean
    private com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties outboundPlatformProperties;

    @MockBean
    private AuditService auditService;

    @TestConfiguration
    static class RestTemplateTestConfig {
        @Bean
        RestTemplateBuilder restTemplateBuilder() {
            return new RestTemplateBuilder();
        }
    }

    @Test
    void reportsDeployedAssetsOverHistoricalDatabaseSettings() throws Exception {
        when(settingsService.getSettings("addax")).thenReturn(new IngestionSettingsService.SettingsSnapshot(
            Map.of("image", "dts-addax:6.0.8", "jobDir", "/stale/jobs", "enabled", true)));
        when(addaxProperties.getImage()).thenReturn("dts-addax:6.3.0");
        when(addaxProperties.getJobDir()).thenReturn("/opt/airflow/dags");

        mockMvc.perform(get("/api/infra/settings/addax"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.settings.image").value("dts-addax:6.3.0"))
            .andExpect(jsonPath("$.data.settings.jobDir").value("/opt/airflow/dags"))
            .andExpect(jsonPath("$.data.settings.enabled").value(true));

        when(settingsService.getSettings("platform")).thenReturn(new IngestionSettingsService.SettingsSnapshot(
            Map.of("baseUrl", "http://stale-platform:8081", "serviceToken", "stale-token", "catalogSyncOnDataSource", false)));
        when(outboundPlatformProperties.getBaseUrl()).thenReturn("http://dts-platform:8081");
        when(outboundPlatformProperties.getApiPath()).thenReturn("/api");
        when(outboundPlatformProperties.getServiceName()).thenReturn("dts-ingestion");

        mockMvc.perform(get("/api/infra/settings/platform"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.settings.baseUrl").value("http://dts-platform:8081"))
            .andExpect(jsonPath("$.data.settings.apiPath").value("/api"))
            .andExpect(jsonPath("$.data.settings.serviceName").value("dts-ingestion"))
            .andExpect(jsonPath("$.data.settings.serviceToken").doesNotExist())
            .andExpect(jsonPath("$.data.settings.catalogSyncOnDataSource").value(false));
    }

    @Test
    void upsertIgnoresReadOnlyDeploymentAssets() throws Exception {
        when(settingsService.getSettings("addax")).thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of()));
        when(settingsService.getSettings("airflow")).thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of()));
        when(addaxProperties.getImage()).thenReturn("dts-addax:6.3.0");
        when(addaxProperties.getJobDir()).thenReturn("/opt/airflow/dags");
        when(airflowProperties.getDagsDir()).thenReturn("/opt/airflow/dags");

        mockMvc.perform(post("/api/infra/settings/addax")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true,\"image\":\"dts-addax:6.0.8\",\"jobDir\":\"/tmp/evil\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.data.settings.image").value("dts-addax:6.3.0"))
            .andExpect(jsonPath("$.data.settings.jobDir").value("/opt/airflow/dags"))
            .andExpect(jsonPath("$.data.settings.enabled").value(true));

        verify(settingsService).upsertSettings(eq("addax"), eq(Map.of("enabled", true)), anyString());
    }

    @Test
    void getSettingsMasksSecrets() throws Exception {
        when(airflowProperties.getDagsDir()).thenReturn("/opt/airflow/dags");
        when(settingsService.getSettings("airflow"))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(
                Map.of("baseUrl", "http://localhost:8080", "password", "secret", "username", "admin", "dagsDir", "/stale/dags")
            ));

        mockMvc.perform(get("/api/infra/settings/airflow"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(200))
            .andExpect(jsonPath("$.data.service").value("airflow"))
            .andExpect(jsonPath("$.data.settings.baseUrl").value("http://localhost:8080"))
            .andExpect(jsonPath("$.data.settings.dagsDir").value("/opt/airflow/dags"))
            .andExpect(jsonPath("$.data.settings.password").doesNotExist());
    }

    @Test
    void upsertSettingsStoresPayloadAndMasksSecrets() throws Exception {
        when(addaxProperties.getJobDir()).thenReturn("/opt/airflow/dags");
        when(airflowProperties.getDagsDir()).thenReturn("/opt/airflow/dags");
        when(settingsService.getSettings("addax"))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of()));
        when(settingsService.getSettings("airflow"))
            .thenReturn(new IngestionSettingsService.SettingsSnapshot(Map.of("baseUrl", "http://old")));

        mockMvc.perform(post("/api/infra/settings/airflow")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"baseUrl\":\"http://new\",\"password\":\"secret\",\"dagsDir\":\"/tmp/override\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value(200))
            .andExpect(jsonPath("$.data.settings.baseUrl").value("http://new"))
            .andExpect(jsonPath("$.data.settings.dagsDir").value("/opt/airflow/dags"))
            .andExpect(jsonPath("$.data.settings.password").doesNotExist());

        verify(settingsService).upsertSettings(eq("airflow"), anyMap(), anyString());
    }
}
