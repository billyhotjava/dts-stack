package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.service.infra.PlatformInfraClient;
import java.sql.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ModelTargetGuardTest {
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
        var query = mock(PreparedStatement.class); when(connection.prepareStatement(anyString())).thenReturn(query);
        var columns = mock(ResultSet.class); when(query.executeQuery()).thenReturn(columns);
        when(columns.next()).thenReturn(true, false);
        when(columns.getString("attname")).thenReturn("id"); when(columns.getString("physical_type")).thenReturn("bigint");
        when(columns.getBoolean("attnotnull")).thenReturn(true);
        var metadata = mock(DatabaseMetaData.class); when(connection.getMetaData()).thenReturn(metadata);
        var keys = mock(ResultSet.class); when(metadata.getPrimaryKeys(null, "ods", "orders")).thenReturn(keys);
        when(keys.next()).thenReturn(true, false); when(keys.getString("COLUMN_NAME")).thenReturn("id");
        new ModelTargetGuard(platform).validate(task, connection, "ods", "orders", List.of(new JdbcMetadataService.ColumnMeta("id", Types.BIGINT, "int8", 19, 0)));
        verify(platform).validateModelIngestionTarget(task.getDestinationConfig().get("modelTarget"));
        verify(connection).prepareStatement(startsWith("select c.oid"));
        verify(connection, never()).createStatement(); verify(query, never()).executeUpdate();
    }
    @Test
    void rejectsStaleBindingsBeforeReadingOrWritingTheTarget() throws Exception {
        var task = new IngestionTask(); task.setDestinationConfig(new ObjectMapper().readTree("{\"modelTarget\":{\"schemaVersion\":1}}"));
        var platform = mock(PlatformInfraClient.class);
        doThrow(new IllegalStateException("MODEL_INGESTION_TARGET_STALE")).when(platform).validateModelIngestionTarget(any());
        var connection = mock(Connection.class);
        assertThatThrownBy(() -> new ModelTargetGuard(platform).validate(task, connection, "ods", "orders", List.of())).hasMessageContaining("STALE");
        verifyNoInteractions(connection);
    }
    @Test
    void doesNotAcceptTypeNarrowingOrUndeclaredColumns() {
        assertThat(ModelTargetGuard.compatible(new JdbcMetadataService.ColumnMeta("id", Types.BIGINT, "int8", 19, 0), "integer")).isFalse();
        assertThat(ModelTargetGuard.compatible(new JdbcMetadataService.ColumnMeta("label", Types.VARCHAR, "varchar", 80, null), "varchar(32)")).isFalse();
        assertThat(ModelTargetGuard.compatible(new JdbcMetadataService.ColumnMeta("id", Types.INTEGER, "int4", 10, 0), "bigint")).isTrue();
        assertThat(ModelTargetGuard.type("timestamp with time zone")).isEqualTo("timestamptz");
    }
    @Test void replacedPhysicalObjectIsRejectedEvenWhenItsNameAndDeclaredFieldsMatch()throws Exception {
        var task=new IngestionTask();
        task.setDestinationConfig(new ObjectMapper().readTree("""
            {"targetDataSourceId":"source","modelTarget":{"dataSourceId":"source","databaseName":"warehouse",
             "schemaName":"ods","tableName":"orders","objectId":11,"columns":[]}}
            """));
        var c=mock(Connection.class);when(c.getCatalog()).thenReturn("warehouse");
        var query=mock(PreparedStatement.class);when(c.prepareStatement(anyString())).thenReturn(query);
        var columns=mock(ResultSet.class);when(query.executeQuery()).thenReturn(columns);
        when(columns.next()).thenReturn(true);when(columns.getLong("object_id")).thenReturn(12L);
        assertThatThrownBy(()->new ModelTargetGuard(mock(PlatformInfraClient.class)).validate(task,c,"ods","orders",List.of()))
            .hasMessageContaining("MODEL_INGESTION_TARGET_PHYSICAL_OBJECT_CHANGED");
        verify(c,never()).createStatement();
    }
    @Test void unboundWriterTellsThePlatformWhichTableHoldsTheName() throws Exception {
        var platform=mock(PlatformInfraClient.class);
        var task=new IngestionTask();task.setDestinationConfig(new ObjectMapper().readTree("{\"targetDataSourceId\":\"source\"}"));
        var c=postgres("warehouse");
        var query=mock(PreparedStatement.class);when(c.prepareStatement(startsWith("select c.oid"))).thenReturn(query);
        var rows=mock(ResultSet.class);when(query.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(true);when(rows.getLong(1)).thenReturn(108052L);
        new ModelTargetGuard(platform).requireUnboundAllowed(task,c,"public","ods_patent_register");
        var sent=ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(platform).requireUnmanagedModelTargets(sent.capture());
        var target=sent.getValue().path("targets").get(0);
        assertThat(sent.getValue().path("dataSourceId").asText()).isEqualTo("source");
        assertThat(target.path("table").asText()).isEqualTo("ods_patent_register");
        assertThat(target.path("relationInspected").asBoolean()).isTrue();
        assertThat(target.path("objectId").asLong()).isEqualTo(108052L);
        verify(query).setString(1,"public");verify(query).setString(2,"ods_patent_register");
    }
    @Test void aMissingTableIsReportedAsInspectedWithoutAnObject() throws Exception {
        var platform=mock(PlatformInfraClient.class);
        var task=new IngestionTask();task.setDestinationConfig(new ObjectMapper().readTree("{}"));
        var c=postgres("warehouse");
        var query=mock(PreparedStatement.class);when(c.prepareStatement(anyString())).thenReturn(query);
        var rows=mock(ResultSet.class);when(query.executeQuery()).thenReturn(rows);when(rows.next()).thenReturn(false);
        new ModelTargetGuard(platform).requireUnboundAllowed(task,c,"public","ods_patent_register");
        var sent=ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(platform).requireUnmanagedModelTargets(sent.capture());
        var target=sent.getValue().path("targets").get(0);
        assertThat(target.path("relationInspected").asBoolean()).isTrue();
        assertThat(target.has("objectId")).isFalse();
    }
    @Test void otherEnginesAreNotInspectedAndKeepTheStrictRule() throws Exception {
        var platform=mock(PlatformInfraClient.class);
        var task=new IngestionTask();task.setDestinationConfig(new ObjectMapper().readTree("{}"));
        var c=mock(Connection.class);when(c.getCatalog()).thenReturn("warehouse");
        var metadata=mock(DatabaseMetaData.class);when(c.getMetaData()).thenReturn(metadata);when(metadata.getDatabaseProductName()).thenReturn("MySQL");
        new ModelTargetGuard(platform).requireUnboundAllowed(task,c,"ods","orders");
        var sent=ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(platform).requireUnmanagedModelTargets(sent.capture());
        var target=sent.getValue().path("targets").get(0);
        assertThat(target.has("relationInspected")).isFalse();assertThat(target.has("objectId")).isFalse();
        verify(c,never()).prepareStatement(anyString());
    }
    private static Connection postgres(String catalog) throws Exception {
        var c=mock(Connection.class);when(c.getCatalog()).thenReturn(catalog);
        var metadata=mock(DatabaseMetaData.class);when(c.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("PostgreSQL");
        return c;
    }
}
