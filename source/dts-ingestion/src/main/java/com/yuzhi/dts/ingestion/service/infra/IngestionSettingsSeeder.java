package com.yuzhi.dts.ingestion.service.infra;

import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties;
import com.yuzhi.dts.ingestion.config.OpenMetadataProperties;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class IngestionSettingsSeeder implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionSettingsSeeder.class);

    private final InfraServiceSettingsRepository repository;
    private final AddaxProperties addaxProperties;
    private final AirflowProperties airflowProperties;
    private final OpenMetadataProperties openMetadataProperties;
    private final IngestionOutboundPlatformProperties outboundPlatformProperties;

    public IngestionSettingsSeeder(
        InfraServiceSettingsRepository repository,
        AddaxProperties addaxProperties,
        AirflowProperties airflowProperties,
        OpenMetadataProperties openMetadataProperties,
        IngestionOutboundPlatformProperties outboundPlatformProperties
    ) {
        this.repository = repository;
        this.addaxProperties = addaxProperties;
        this.airflowProperties = airflowProperties;
        this.openMetadataProperties = openMetadataProperties;
        this.outboundPlatformProperties = outboundPlatformProperties;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedOrSyncSystemCredentials(IngestionSettingsService.SERVICE_ADDAX, buildAddaxSettings(), List.of());
        seedOrSyncSystemCredentials(
            IngestionSettingsService.SERVICE_AIRFLOW,
            buildAirflowSettings(),
            List.of("username", "password")
        );
        seedOrSyncSystemCredentials(
            IngestionSettingsService.SERVICE_OPENMETADATA,
            buildOpenMetadataSettings(),
            List.of("authToken")
        );
        seedOrSyncSystemCredentials(IngestionSettingsService.SERVICE_PLATFORM, buildPlatformSettings(), List.of());
    }

    private void seedOrSyncSystemCredentials(
        String service,
        Map<String, Object> desiredSettings,
        List<String> envSyncedCredentialKeys
    ) {
        Optional<Map<String, Object>> existingOpt;
        try {
            existingOpt = repository.findByService(service);
        } catch (InfraServiceSettingsRepository.SettingsReadException ex) {
            LOG.error("[ingestion] Skipped seeding unreadable settings for service={}: {}", service, ex.getMessage());
            return;
        }
        if (existingOpt.isEmpty()) {
            if (desiredSettings == null || desiredSettings.isEmpty()) {
                return;
            }
            repository.upsert(service, desiredSettings, "system");
            LOG.info("[ingestion] Seeded settings for service={} keys={}", service, desiredSettings.keySet());
            return;
        }
        if (envSyncedCredentialKeys == null || envSyncedCredentialKeys.isEmpty() || desiredSettings == null || desiredSettings.isEmpty()) {
            return;
        }
        Optional<String> updatedBy = repository.findUpdatedBy(service);
        if (updatedBy.isEmpty() || !"system".equalsIgnoreCase(updatedBy.get().trim())) {
            return;
        }
        Map<String, Object> merged = new LinkedHashMap<>(existingOpt.get());
        List<String> changedKeys = new ArrayList<>();
        for (String key : envSyncedCredentialKeys) {
            Object desiredValue = desiredSettings.get(key);
            if (!(desiredValue instanceof String desiredText) || !StringUtils.hasText(desiredText)) {
                continue;
            }
            Object existingValue = merged.get(key);
            String existingText = existingValue == null ? null : String.valueOf(existingValue).trim();
            if (!Objects.equals(existingText, desiredText.trim())) {
                merged.put(key, desiredText.trim());
                changedKeys.add(key);
            }
        }
        if (!changedKeys.isEmpty()) {
            repository.upsert(service, merged, "system");
            LOG.info("[ingestion] Synchronized system-seeded credentials for service={} keys={}", service, changedKeys);
        }
    }

    private Map<String, Object> buildAddaxSettings() {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("enabled", addaxProperties.isEnabled());
        return settings;
    }

    private Map<String, Object> buildAirflowSettings() {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("enabled", airflowProperties.isEnabled());
        putIfText(settings, "baseUrl", airflowProperties.getBaseUrl());
        putIfText(settings, "apiPath", airflowProperties.getApiPath());
        putIfText(settings, "username", airflowProperties.getUsername());
        putIfText(settings, "password", airflowProperties.getPassword());
        putIfText(settings, "dagId", airflowProperties.getDagId());
        putIfNumber(settings, "dagReadyWaitSeconds", airflowProperties.getDagReadyWaitSeconds());
        putIfNumber(settings, "dagReadyPollSeconds", airflowProperties.getDagReadyPollSeconds());
        putIfNumber(settings, "dagTriggerRetrySeconds", airflowProperties.getDagTriggerRetrySeconds());
        putIfNumber(settings, "dagNotFoundRetryWaitSeconds", airflowProperties.getDagNotFoundRetryWaitSeconds());
        settings.put("executionPollEnabled", airflowProperties.isExecutionPollEnabled());
        putIfNumber(settings, "executionPollIntervalMs", airflowProperties.getExecutionPollIntervalMs() == null ? null : airflowProperties.getExecutionPollIntervalMs().intValue());
        putIfNumber(settings, "executionPollBatchSize", airflowProperties.getExecutionPollBatchSize());
        return settings;
    }

    private Map<String, Object> buildOpenMetadataSettings() {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("enabled", openMetadataProperties.isEnabled());
        putIfText(settings, "baseUrl", openMetadataProperties.getBaseUrl());
        putIfText(settings, "apiPath", openMetadataProperties.getApiPath());
        putIfText(settings, "authToken", openMetadataProperties.getAuthToken());
        putIfText(settings, "sourceServiceName", openMetadataProperties.getSourceServiceName());
        putIfText(settings, "sourceServiceType", openMetadataProperties.getSourceServiceType());
        putIfText(settings, "destinationServiceName", openMetadataProperties.getDestinationServiceName());
        putIfText(settings, "destinationServiceType", openMetadataProperties.getDestinationServiceType());
        putIfText(settings, "destinationDatabase", openMetadataProperties.getDestinationDatabase());
        putIfText(settings, "destinationSchema", openMetadataProperties.getDestinationSchema());
        putIfText(settings, "sourceDatabase", openMetadataProperties.getSourceDatabase());
        putIfText(settings, "sourceSchema", openMetadataProperties.getSourceSchema());
        settings.put("ingestionEnabled", openMetadataProperties.isIngestionEnabled());
        putIfText(settings, "ingestionPrefix", openMetadataProperties.getIngestionPipelinePrefix());
        putIfText(settings, "ingestionSchedule", openMetadataProperties.getIngestionDefaultSchedule());
        putIfText(settings, "tableFields", openMetadataProperties.getTableFields());
        return settings;
    }

    private Map<String, Object> buildPlatformSettings() {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("catalogSyncOnDataSource", Boolean.TRUE);
        return settings;
    }

    private void putIfText(Map<String, Object> settings, String key, String value) {
        if (StringUtils.hasText(value)) {
            settings.put(key, value.trim());
        }
    }

    private void putIfNumber(Map<String, Object> settings, String key, Integer value) {
        if (value != null) {
            settings.put(key, value);
        }
    }
}
