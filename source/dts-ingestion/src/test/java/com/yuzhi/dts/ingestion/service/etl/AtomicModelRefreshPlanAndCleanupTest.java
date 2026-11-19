package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class AtomicModelRefreshPlanAndCleanupTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void markerSupportsPinnedPhysicalVersionAndUnpinnedLegacyFallback() {
        String modelId = "00000000-0000-0000-0000-000000000001";
        String pinnedVersion = "00000000-0000-0000-0000-0000000000f1";

        assertThat(AtomicModelRefreshPlan.marker(modelId, pinnedVersion, 99L))
            .isEqualTo("dts:model-refresh:" + modelId + ":" + pinnedVersion + ":99");
        assertThat(AtomicModelRefreshPlan.marker(modelId, null, 99L))
            .isEqualTo("dts:model-refresh:" + modelId + ":unpinned:99");
        assertThat(AtomicModelRefreshPlan.marker(modelId, "null", 99L))
            .isEqualTo("dts:model-refresh:" + modelId + ":unpinned:99");
    }

    @Test
    void cleanupUsesFrozenRevisionModelTargetEvenAfterCanonicalTaskAutoFollowedToR2() throws Exception {
        UUID sourceId = UUID.fromString("10000000-0000-0000-0000-000000000001");
        String modelId = "00000000-0000-0000-0000-000000000001";
        String r1PhysicalVersion = "00000000-0000-0000-0000-0000000000f1";
        String r2PhysicalVersion = "00000000-0000-0000-0000-0000000000f2";

        IngestionTask canonicalTaskOnR2 = new IngestionTask();
        canonicalTaskOnR2.setSyncMode("full_refresh");
        canonicalTaskOnR2.setSourceType("mysqlreader");
        canonicalTaskOnR2.setDestinationConfig(objectMapper.readTree("""
            {
              "modelTarget": {
                "schemaVersion": 1,
                "modelSpecId": "%s",
                "modelRevision": 2,
                "dataSourceId": "%s",
                "databaseName": "warehouse",
                "schemaName": "ods",
                "tableName": "orders",
                "objectId": 42,
                "physicalVersion": "%s"
              }
            }
            """.formatted(modelId, sourceId, r2PhysicalVersion)));

        String frozenR1TargetJson = """
            {
              "schemaVersion": 1,
              "modelSpecId": "%s",
              "modelRevision": 1,
              "dataSourceId": "%s",
              "databaseName": "warehouse",
              "schemaName": "ods",
              "tableName": "orders",
              "objectId": 42,
              "physicalVersion": "%s"
            }
            """.formatted(modelId, sourceId, r1PhysicalVersion);

        JdbcTemplate ledger = mock(JdbcTemplate.class);
        when(ledger.queryForList(anyString(), eq(String.class), eq(501L))).thenReturn(List.of(frozenR1TargetJson));

        IngestionSourceResolver sources = mock(IngestionSourceResolver.class);
        JdbcMetadataService metadata = mock(JdbcMetadataService.class);
        JdbcMetadataService.JdbcConnectionInfo info = new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://localhost:5432/warehouse", "postgres", "secret", "org.postgresql.Driver", null, java.util.Map.of()
        );
        when(sources.resolveJdbcInfo(sourceId)).thenReturn(info);

        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        PreparedStatement existsQuery = mock(PreparedStatement.class);
        ResultSet existsRows = mock(ResultSet.class);
        PreparedStatement ownerQuery = mock(PreparedStatement.class);
        ResultSet ownerRows = mock(ResultSet.class);

        when(metadata.openConnection(info)).thenReturn(connection);
        when(connection.getCatalog()).thenReturn("warehouse");
        when(connection.createStatement()).thenReturn(statement);
        when(connection.prepareStatement("select to_regclass(?) is not null")).thenReturn(existsQuery);
        when(existsQuery.executeQuery()).thenReturn(existsRows);
        when(existsRows.next()).thenReturn(true);
        when(existsRows.getBoolean(1)).thenReturn(true);

        when(connection.prepareStatement("select obj_description(to_regclass(?),'pg_class')")).thenReturn(ownerQuery);
        when(ownerQuery.executeQuery()).thenReturn(ownerRows);
        when(ownerRows.next()).thenReturn(true);
        when(ownerRows.getString(1)).thenReturn("dts:model-refresh:" + modelId + ":" + r1PhysicalVersion + ":501:committed");

        var service = new AtomicModelRefreshService(sources, metadata, mock(PlatformInfraClient.class), ledger);
        service.cleanup(canonicalTaskOnR2, 501L);

        verify(statement).executeUpdate("DROP TABLE IF EXISTS \"ods\".\"_dts_model_refresh_501\"");
    }
}
