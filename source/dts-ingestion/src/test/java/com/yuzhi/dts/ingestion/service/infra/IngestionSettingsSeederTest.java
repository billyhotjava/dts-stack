package com.yuzhi.dts.ingestion.service.infra;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.AirflowProperties;
import com.yuzhi.dts.ingestion.config.IngestionOutboundPlatformProperties;
import com.yuzhi.dts.ingestion.config.OpenMetadataProperties;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class IngestionSettingsSeederTest {

    @Test
    void unreadableExistingSettingsAreNotOverwrittenAndOtherMissingServicesAreSeeded() throws Exception {
        InfraSettingsCryptoService writer = InfraServiceSettingsRepositoryTest.crypto((byte) 1);
        byte[] iv = writer.randomIv();
        byte[] encrypted = writer.encryptStrict("{\"enabled\":true}".getBytes(StandardCharsets.UTF_8), iv);
        InfraServiceSettingsRepository unreadable = InfraServiceSettingsRepositoryTest.row(
            encrypted, iv, "v1", "", InfraServiceSettingsRepositoryTest.crypto((byte) 2));
        InfraServiceSettingsRepository repository = mock(InfraServiceSettingsRepository.class);
        when(repository.findByService(anyString())).thenReturn(Optional.empty());
        when(repository.findByService("airflow")).thenAnswer(invocation -> unreadable.findByService("airflow"));

        seeder(repository).run(null);

        verify(repository, never()).upsert(eq("airflow"), anyMap(), anyString());
        for (String service : new String[] {"addax", "openmetadata", "platform"}) {
            verify(repository).upsert(eq(service), anyMap(), eq("system"));
        }
    }

    @Test
    void unrelatedRepositoryFailureStillPropagates() {
        InfraServiceSettingsRepository repository = mock(InfraServiceSettingsRepository.class);
        when(repository.findByService("addax")).thenThrow(new IllegalStateException("database unavailable"));

        assertThatThrownBy(() -> seeder(repository).run(null))
            .isInstanceOf(IllegalStateException.class).hasMessage("database unavailable");
        verify(repository, never()).upsert(anyString(), anyMap(), anyString());
    }

    @Test
    void aNewInstallationStillSeedsAllNormallyMissingServices() {
        InfraServiceSettingsRepository repository = mock(InfraServiceSettingsRepository.class);
        when(repository.findByService(anyString())).thenReturn(Optional.empty());

        seeder(repository).run(null);

        for (String service : new String[] {"addax", "airflow", "openmetadata", "platform"}) {
            verify(repository).upsert(eq(service), anyMap(), eq("system"));
        }
        verify(repository).upsert(eq("addax"), argThat(map -> !map.containsKey("image") && !map.containsKey("jobDir")), eq("system"));
        verify(repository).upsert(eq("airflow"), argThat(map -> !map.containsKey("dagsDir")), eq("system"));
        verify(repository).upsert(eq("platform"), argThat(map -> !map.containsKey("baseUrl") && !map.containsKey("apiPath") && !map.containsKey("serviceToken") && !map.containsKey("serviceName")), eq("system"));
    }

    @Test
    void systemSeededAirflowCredentialsResyncWhenEnvironmentPasswordChanges() {
        InfraServiceSettingsRepository repository = mock(InfraServiceSettingsRepository.class);
        when(repository.findByService(anyString())).thenReturn(Optional.empty());
        when(repository.findByService("airflow")).thenReturn(
            Optional.of(
                java.util.Map.of(
                    "enabled",
                    true,
                    "baseUrl",
                    "http://dts-airflow-webserver:8080",
                    "username",
                    "airflow",
                    "password",
                    "stale-old-password",
                    "dagId",
                    "dbt_load"
                )
            )
        );
        when(repository.findUpdatedBy("airflow")).thenReturn(Optional.of("system"));

        AirflowProperties airflow = new AirflowProperties();
        airflow.setUsername("airflow");
        airflow.setPassword("rotated-env-password");
        new IngestionSettingsSeeder(
            repository,
            new AddaxProperties(),
            airflow,
            new OpenMetadataProperties(),
            new IngestionOutboundPlatformProperties()
        ).run(null);

        verify(repository).upsert(
            eq("airflow"),
            argThat(map ->
                "rotated-env-password".equals(map.get("password")) &&
                "airflow".equals(map.get("username")) &&
                "dbt_load".equals(map.get("dagId")) &&
                "http://dts-airflow-webserver:8080".equals(map.get("baseUrl"))
            ),
            eq("system")
        );
    }

    @Test
    void adminCustomizedAirflowSettingsAreNotOverwrittenByEnvironmentPassword() {
        InfraServiceSettingsRepository repository = mock(InfraServiceSettingsRepository.class);
        when(repository.findByService(anyString())).thenReturn(Optional.empty());
        when(repository.findByService("airflow")).thenReturn(
            Optional.of(java.util.Map.of("enabled", true, "username", "airflow", "password", "admin-chosen-password"))
        );
        when(repository.findUpdatedBy("airflow")).thenReturn(Optional.of("opadmin"));

        AirflowProperties airflow = new AirflowProperties();
        airflow.setUsername("airflow");
        airflow.setPassword("different-env-password");
        new IngestionSettingsSeeder(
            repository,
            new AddaxProperties(),
            airflow,
            new OpenMetadataProperties(),
            new IngestionOutboundPlatformProperties()
        ).run(null);

        verify(repository, never()).upsert(eq("airflow"), anyMap(), anyString());
    }

    @Test
    void systemSeededAirflowSettingsSkipUpsertWhenCredentialsAlreadyMatch() {
        InfraServiceSettingsRepository repository = mock(InfraServiceSettingsRepository.class);
        when(repository.findByService(anyString())).thenReturn(Optional.empty());
        when(repository.findByService("airflow")).thenReturn(
            Optional.of(java.util.Map.of("enabled", true, "username", "airflow", "password", "same-password"))
        );
        when(repository.findUpdatedBy("airflow")).thenReturn(Optional.of("system"));

        AirflowProperties airflow = new AirflowProperties();
        airflow.setUsername("airflow");
        airflow.setPassword("same-password");
        new IngestionSettingsSeeder(
            repository,
            new AddaxProperties(),
            airflow,
            new OpenMetadataProperties(),
            new IngestionOutboundPlatformProperties()
        ).run(null);

        verify(repository, never()).upsert(eq("airflow"), anyMap(), anyString());
    }

    private IngestionSettingsSeeder seeder(InfraServiceSettingsRepository repository) {
        return new IngestionSettingsSeeder(repository, new AddaxProperties(), new AirflowProperties(),
            new OpenMetadataProperties(), new IngestionOutboundPlatformProperties());
    }
}
