package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.util.List;
import org.junit.jupiter.api.Test;

class IngestionTargetResolverTest {

    private static final String DEFAULT_LAKE = "00000000-0000-0000-0000-000000000099";
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void resolvesDatabaseApiAndFileTargetsConsistentlyAndFoldsUnquotedPostgresIdentifiers() throws Exception {
        PlatformInfraClient platform = mock(PlatformInfraClient.class);
        when(platform.resolveDefaultLakeDataSourceId()).thenReturn(DEFAULT_LAKE);
        IngestionTargetResolver resolver = new IngestionTargetResolver(platform);

        // Database task missing targetDataSourceId -> falls back to platform default lake
        IngestionTask dbTask = new IngestionTask();
        dbTask.setSourceType("mysqlreader");
        dbTask.setDestinationConfig(mapper.readTree("{\"schema\":\"ODS\"}"));
        dbTask.setTableMapping(mapper.readTree("[{\"source\":\"T_ORDER\",\"target\":\"ODS_ORDER\"},{\"source\":\"T_MIX\",\"target\":\"\\\"CustomSchema\\\".\\\"MixedTable\\\"\"}]"));
        List<IngestionTargetResolver.ResolvedTarget> dbTargets = resolver.resolveTaskTargets(dbTask);
        assertThat(dbTargets).extracting(IngestionTargetResolver.ResolvedTarget::physicalKey)
            .containsExactly(
                DEFAULT_LAKE + "|ods.ods_order",
                DEFAULT_LAKE + "|CustomSchema.MixedTable"
            );

        // File task
        IngestionTask fileTask = new IngestionTask();
        fileTask.setSourceType("excelreader");
        fileTask.setSourceConfig(mapper.readTree("{\"_fileLanding\":{\"targetTable\":\"ODS_BUDGET\"}}"));
        fileTask.setDestinationConfig(mapper.readTree("{\"targetDataSourceId\":\"ds-lake-1\"}"));
        List<IngestionTargetResolver.ResolvedTarget> fileTargets = resolver.resolveTaskTargets(fileTask);
        assertThat(fileTargets).extracting(IngestionTargetResolver.ResolvedTarget::physicalKey)
            .containsExactly("ds-lake-1|public.ods_budget");

        // API task with explicit and default targetTable
        IngestionTask apiTask = new IngestionTask();
        apiTask.setSourceType("httpreader");
        apiTask.setSourceConfig(mapper.readTree("""
            {
              "sourceSystem": "ERP",
              "resources": [
                {"id": "purchase-orders"},
                {"id": "invoices", "targetTable": "ods.ods_api_custom_inv"}
              ]
            }
            """));
        apiTask.setDestinationConfig(mapper.readTree("{\"targetDataSourceId\":\"ds-lake-1\"}"));
        List<IngestionTargetResolver.ResolvedTarget> apiTargets = resolver.resolveTaskTargets(apiTask);
        assertThat(apiTargets).extracting(IngestionTargetResolver.ResolvedTarget::physicalKey)
            .containsExactly(
                "ds-lake-1|public.ods_api_erp_purchase_orders",
                "ds-lake-1|ods.ods_api_custom_inv"
            );
    }

    @Test
    void rejectsSystemSchemasAndInternalStagingTables() {
        assertThat(IngestionTargetResolver.isForbiddenSystemOrInternal("pg_catalog", "pg_class")).isTrue();
        assertThat(IngestionTargetResolver.isForbiddenSystemOrInternal("information_schema", "tables")).isTrue();
        assertThat(IngestionTargetResolver.isForbiddenSystemOrInternal("dts_platform", "modeling_ods_template")).isTrue();
        assertThat(IngestionTargetResolver.isForbiddenSystemOrInternal("public", "_dts_model_refresh_42")).isTrue();
        assertThat(IngestionTargetResolver.isForbiddenSystemOrInternal("public", "dbt_temp_123")).isTrue();
        assertThat(IngestionTargetResolver.isForbiddenSystemOrInternal("public", "dts_file_scope_head")).isTrue();
        assertThat(IngestionTargetResolver.isForbiddenSystemOrInternal("public", "DTS_FILE_SCOPE_BATCH")).isTrue();
        assertThat(IngestionTargetResolver.isForbiddenSystemOrInternal("public", "ods_orders")).isFalse();

        assertThatThrownBy(() -> IngestionTargetResolver.requireNotSystemOrInternal("pg_catalog", "pg_class"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TARGET_FORBIDDEN_SYSTEM");
    }

    @Test
    void failsFastInsteadOfFallingBackToDefaultKeyWhenDefaultLakeIsMissingOrSettingsFail() throws Exception {
        PlatformInfraClient unconfiguredPlatform = mock(PlatformInfraClient.class);
        when(unconfiguredPlatform.resolveDefaultLakeDataSourceId()).thenReturn(null);
        IngestionTargetResolver resolver = new IngestionTargetResolver(unconfiguredPlatform);

        IngestionTask dbTask = new IngestionTask();
        dbTask.setSourceType("mysqlreader");
        dbTask.setDestinationConfig(mapper.readTree("{\"schema\":\"ods\"}"));
        dbTask.setTableMapping(mapper.readTree("[{\"source\":\"orders\",\"target\":\"ods_orders\"}]"));

        assertThatThrownBy(() -> resolver.resolveTaskTargets(dbTask))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("DEFAULT_LAKE_NOT_CONFIGURED");

        when(unconfiguredPlatform.resolveDefaultLakeDataSourceId())
            .thenThrow(new IllegalStateException("DEFAULT_LAKE_RESOLUTION_FAILED：db error"));
        assertThatThrownBy(() -> resolver.resolveTaskTargets(dbTask))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("DEFAULT_LAKE_RESOLUTION_FAILED");
    }
}
