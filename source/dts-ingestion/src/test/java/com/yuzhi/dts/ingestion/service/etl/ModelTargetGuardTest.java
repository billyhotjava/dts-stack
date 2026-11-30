package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelTargetGuardTest {
    private static final UUID SOURCE_ID = UUID.fromString("a0000000-0000-0000-0000-000000000001");

    @Test
    void validatesExistingStructureWithoutAnyDdlOrDataMutation() throws Exception {
        var platform = mock(PlatformInfraClient.class);
        var task = new IngestionTask();
        task.setDestinationConfig(new ObjectMapper().readTree("""
            {"targetDataSourceId":"source-1","modelTarget":{"dataSourceId":"source-1","databaseName":"warehouse",
             "schemaName":"ods","tableName":"orders","columns":[{"name":"id","dataType":"bigint","nullable":false,"primaryKey":true}]}}
            """));
        var connection = mock(Connection.class);
        when(connection.getCatalog()).thenReturn("warehouse");
        var query = mock(PreparedStatement.class);
        when(connection.prepareStatement(anyString())).thenReturn(query);
        var columns = mock(ResultSet.class);
        when(query.executeQuery()).thenReturn(columns);
        when(columns.next()).thenReturn(true, false);
        when(columns.getString("attname")).thenReturn("id");
        when(columns.getString("physical_type")).thenReturn("bigint");
        when(columns.getBoolean("attnotnull")).thenReturn(true);
        var metadata = mock(DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(metadata);
        var keys = mock(ResultSet.class);
        when(metadata.getPrimaryKeys(null, "ods", "orders")).thenReturn(keys);
        when(keys.next()).thenReturn(true, false);
        when(keys.getString("COLUMN_NAME")).thenReturn("id");

        new ModelTargetGuard(platform).validate(
            task, connection, "ods", "orders",
            List.of(new JdbcMetadataService.ColumnMeta("id", Types.BIGINT, "int8", 19, 0))
        );

        verify(platform).validateModelIngestionTarget(task.getDestinationConfig().get("modelTarget"));
        verify(connection).prepareStatement(startsWith("select c.oid"));
        verify(connection, never()).createStatement();
        verify(query, never()).executeUpdate();
    }

    @Test
    void rejectsStaleBindingsBeforeReadingOrWritingTheTarget() throws Exception {
        var task = new IngestionTask();
        task.setDestinationConfig(new ObjectMapper().readTree("{\"modelTarget\":{\"schemaVersion\":1}}"));
        var platform = mock(PlatformInfraClient.class);
        doThrow(new IllegalStateException("MODEL_INGESTION_TARGET_STALE")).when(platform).validateModelIngestionTarget(any());
        var connection = mock(Connection.class);
        assertThatThrownBy(() -> new ModelTargetGuard(platform).validate(task, connection, "ods", "orders", List.of()))
            .hasMessageContaining("STALE");
        verifyNoInteractions(connection);
    }

    @Test
    void doesNotAcceptTypeNarrowingOrUndeclaredColumns() {
        assertThat(ModelTargetGuard.compatible(new JdbcMetadataService.ColumnMeta("id", Types.BIGINT, "int8", 19, 0), "integer")).isFalse();
        assertThat(ModelTargetGuard.compatible(new JdbcMetadataService.ColumnMeta("label", Types.VARCHAR, "varchar", 80, null), "varchar(32)")).isFalse();
        assertThat(ModelTargetGuard.compatible(new JdbcMetadataService.ColumnMeta("id", Types.INTEGER, "int4", 10, 0), "bigint")).isTrue();
        assertThat(ModelTargetGuard.type("timestamp with time zone")).isEqualTo("timestamptz");
    }

    @Test
    void replacedPhysicalObjectIsRejectedEvenWhenItsNameAndDeclaredFieldsMatch() throws Exception {
        var task = new IngestionTask();
        task.setDestinationConfig(new ObjectMapper().readTree("""
            {"targetDataSourceId":"source","modelTarget":{"dataSourceId":"source","databaseName":"warehouse",
             "schemaName":"ods","tableName":"orders","objectId":11,"columns":[]}}
            """));
        var c = mock(Connection.class);
        when(c.getCatalog()).thenReturn("warehouse");
        var query = mock(PreparedStatement.class);
        when(c.prepareStatement(anyString())).thenReturn(query);
        var columns = mock(ResultSet.class);
        when(query.executeQuery()).thenReturn(columns);
        when(columns.next()).thenReturn(true);
        when(columns.getLong("object_id")).thenReturn(12L);
        assertThatThrownBy(() -> new ModelTargetGuard(mock(PlatformInfraClient.class)).validate(task, c, "ods", "orders", List.of()))
            .hasMessageContaining("MODEL_INGESTION_TARGET_PHYSICAL_OBJECT_CHANGED");
        verify(c, never()).createStatement();
    }

    @Test
    void unboundWriterAllowsSourceManagedTargetAndRejectsModelDerivedAndSystemTables() throws Exception {
        var platform = mock(PlatformInfraClient.class);
        var task = new IngestionTask();
        task.setId(7L);
        task.setDestinationConfig(new ObjectMapper().readTree("{\"targetDataSourceId\":\"" + SOURCE_ID + "\"}"));
        var c = postgres("warehouse");

        when(platform.inspectTargetStructurePolicy(eq(SOURCE_ID), anyList(), eq(7L))).thenReturn(
            new PlatformInfraClient.TargetStructurePolicyResult(
                true,
                Map.of("public.ods_patent_register", new PlatformInfraClient.TargetStructurePolicyItem(
                    "warehouse", "public", "ods_patent_register", "INGESTION_ALLOWED", true, true, List.of()
                ))
            )
        );
        var allowed = new ModelTargetGuard(platform).checkUnboundTarget(task, c, "public", "ods_patent_register");
        assertThat(allowed.allowed()).isTrue();
        assertThat(allowed.structureMutationAllowed()).isTrue();
        assertThat(allowed.platformReachable()).isTrue();

        when(platform.inspectTargetStructurePolicy(eq(SOURCE_ID), anyList(), eq(7L))).thenReturn(
            new PlatformInfraClient.TargetStructurePolicyResult(
                true,
                Map.of("dwd.dwd_orders", new PlatformInfraClient.TargetStructurePolicyItem(
                    "warehouse", "dwd", "dwd_orders", "MODEL_DERIVED", false, false, List.of()
                ))
            )
        );
        assertThatThrownBy(() -> new ModelTargetGuard(platform).checkUnboundTarget(task, c, "dwd", "dwd_orders"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TARGET_FORBIDDEN_DERIVED");

        assertThatThrownBy(() -> new ModelTargetGuard(platform).checkUnboundTarget(task, c, "pg_catalog", "pg_tables"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TARGET_FORBIDDEN_SYSTEM");
    }

    @Test
    void unboundWriterDegradesGracefullyWhenPlatformUnreachable() throws Exception {
        var platform = mock(PlatformInfraClient.class);
        var task = new IngestionTask();
        task.setId(8L);
        task.setDestinationConfig(new ObjectMapper().readTree("{\"targetDataSourceId\":\"" + SOURCE_ID + "\"}"));
        var c = postgres("warehouse");
        when(platform.inspectTargetStructurePolicy(eq(SOURCE_ID), anyList(), eq(8L)))
            .thenReturn(PlatformInfraClient.TargetStructurePolicyResult.unreachable());

        var policy = new ModelTargetGuard(platform).checkUnboundTarget(task, c, "public", "ods_orders");
        assertThat(policy.allowed()).isTrue();
        assertThat(policy.platformReachable()).isFalse();
        assertThat(policy.structureMutationAllowed()).isFalse();
    }

    @Test
    void unboundBatchChecksMultipleTargetsInOnePlatformCallAndRejectsForbiddenTables() throws Exception {
        var platform = mock(PlatformInfraClient.class);
        var task = new IngestionTask();
        task.setId(9L);
        task.setDestinationConfig(new ObjectMapper().readTree("{\"targetDataSourceId\":\"" + SOURCE_ID + "\"}"));
        var c = postgres("warehouse");

        when(platform.inspectTargetStructurePolicy(eq(SOURCE_ID), anyList(), eq(9L))).thenReturn(
            new PlatformInfraClient.TargetStructurePolicyResult(
                true,
                Map.of(
                    "public.ods_a", new PlatformInfraClient.TargetStructurePolicyItem("warehouse", "public", "ods_a", "INGESTION_ALLOWED", true, true, List.of()),
                    "public.ods_b", new PlatformInfraClient.TargetStructurePolicyItem("warehouse", "public", "ods_b", "INGESTION_ALLOWED", true, true, List.of())
                )
            )
        );
        new ModelTargetGuard(platform).requireUnboundAllowedBatch(
            task,
            c,
            List.of(new ModelTargetGuard.TargetRef("public", "ods_a"), new ModelTargetGuard.TargetRef("public", "ods_b"))
        );
        verify(platform, times(1)).inspectTargetStructurePolicy(eq(SOURCE_ID), argThat(q -> q.size() == 2), eq(9L));

        when(platform.inspectTargetStructurePolicy(eq(SOURCE_ID), anyList(), eq(9L))).thenReturn(
            new PlatformInfraClient.TargetStructurePolicyResult(
                true,
                Map.of("dwd.dwd_orders", new PlatformInfraClient.TargetStructurePolicyItem("warehouse", "dwd", "dwd_orders", "MODEL_DERIVED", false, false, List.of()))
            )
        );
        assertThatThrownBy(() -> new ModelTargetGuard(platform).requireUnboundAllowedBatch(
            task,
            c,
            List.of(new ModelTargetGuard.TargetRef("public", "ods_a"), new ModelTargetGuard.TargetRef("dwd", "dwd_orders"))
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TARGET_FORBIDDEN_DERIVED");

        assertThatThrownBy(() -> new ModelTargetGuard(platform).requireUnboundAllowedBatch(
            task,
            c,
            List.of(new ModelTargetGuard.TargetRef("pg_catalog", "pg_tables"))
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("INGESTION_TARGET_FORBIDDEN_SYSTEM");
    }

    private static Connection postgres(String catalog) throws Exception {
        var c = mock(Connection.class);
        when(c.getCatalog()).thenReturn(catalog);
        var metadata = mock(DatabaseMetaData.class);
        when(c.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
        return c;
    }
}
