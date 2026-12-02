package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.domain.IngestionTask;
import com.yuzhi.dts.ingestion.repository.IngestionExecutionRepository;
import com.yuzhi.dts.ingestion.service.IngestionAccessContractService;
import com.yuzhi.dts.ingestion.service.dto.ColumnInfo;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.postgresql.util.PGobject;
import org.springframework.jdbc.core.JdbcTemplate;

class JsonParseAndOdsJsonbWriterTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void jsonParseServiceInfersNestedObjectsAndArraysAsJsonb() throws Exception {
        String ndjson = """
            {"id": 1001, "amount": 99.5, "active": true, "meta": {"region": "north", "tags": ["a"]}, "items": [1, 2], "note": "{not-valid-json}"}
            {"id": 1002, "amount": 12.25, "active": false, "meta": {"region": "south"}, "items": [], "note": "plain"}
            """;
        JsonParseService parser = new JsonParseService(objectMapper);
        var output = parser.parseDetailed(new ByteArrayInputStream(ndjson.getBytes(StandardCharsets.UTF_8)));

        Map<String, String> typesByName = output.parseResult().columns().stream()
            .collect(java.util.stream.Collectors.toMap(ColumnInfo::name, ColumnInfo::inferredType));

        assertThat(typesByName)
            .containsEntry("id", "LONG")
            .containsEntry("amount", "DOUBLE")
            .containsEntry("active", "BOOLEAN")
            .containsEntry("meta", "JSONB")
            .containsEntry("items", "JSONB")
            .containsEntry("note", "STRING");
    }

    @Test
    void jsonParseServiceFallsBackToStringWhenColumnMixesObjectAndScalarText() throws Exception {
        String ndjson = """
            {"payload": {"k": "v"}}
            {"payload": "plain-text"}
            """;
        JsonParseService parser = new JsonParseService(objectMapper);
        var output = parser.parseDetailed(new ByteArrayInputStream(ndjson.getBytes(StandardCharsets.UTF_8)));

        assertThat(output.parseResult().columns())
            .singleElement()
            .extracting(ColumnInfo::inferredType)
            .isEqualTo("STRING");
    }

    @Test
    void managedOdsTableWriterBindsJsonbWithPgObjectAndFallsBackOnNonPgJdbc() throws Exception {
        ManagedOdsTableWriter writer = new ManagedOdsTableWriter(null, null, null);

        // PostgreSQL connection -> PGobject with type "jsonb"
        PreparedStatement pgPs = mock(PreparedStatement.class);
        Connection pgConn = mock(Connection.class);
        DatabaseMetaData pgMeta = mock(DatabaseMetaData.class);
        when(pgPs.getConnection()).thenReturn(pgConn);
        when(pgConn.getMetaData()).thenReturn(pgMeta);
        when(pgMeta.getURL()).thenReturn("jdbc:postgresql://localhost:5432/biadmin");

        writer.bindValue(pgPs, 1, "{\"a\":1,\"nested\":[true]}", "JSONB");
        ArgumentCaptor<Object> pgArg = ArgumentCaptor.forClass(Object.class);
        verify(pgPs).setObject(eq(1), pgArg.capture());
        assertThat(pgArg.getValue()).isInstanceOf(PGobject.class);
        PGobject bound = (PGobject) pgArg.getValue();
        assertThat(bound.getType()).isEqualTo("jsonb");
        assertThat(bound.getValue()).isEqualTo("{\"a\":1,\"nested\":[true]}");

        // Non-PG JDBC connection -> safe fallback to setString
        PreparedStatement h2Ps = mock(PreparedStatement.class);
        Connection h2Conn = mock(Connection.class);
        DatabaseMetaData h2Meta = mock(DatabaseMetaData.class);
        when(h2Ps.getConnection()).thenReturn(h2Conn);
        when(h2Conn.getMetaData()).thenReturn(h2Meta);
        when(h2Meta.getURL()).thenReturn("jdbc:h2:mem:testdb");

        writer.bindValue(h2Ps, 1, "{\"a\":1}", "JSONB");
        verify(h2Ps).setString(1, "{\"a\":1}");

        // Typed scalar string conversions for PostgreSQL strict columns
        writer.bindValue(pgPs, 2, "42", "BIGINT");
        writer.bindValue(pgPs, 3, "3.14", "DOUBLE PRECISION");
        writer.bindValue(pgPs, 4, "true", "BOOLEAN");
        verify(pgPs).setLong(2, 42L);
        verify(pgPs).setDouble(3, 3.14d);
        verify(pgPs).setBoolean(4, true);
    }

    @Test
    void managedOdsTableWriterDeletesMatchingHashBeforeInsertInSameTransaction() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement ddlStmt = mock(Statement.class);
        PreparedStatement deletePs = mock(PreparedStatement.class);
        PreparedStatement insertPs = mock(PreparedStatement.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);

        when(dataSource.getConnection()).thenReturn(conn);
        when(conn.getAutoCommit()).thenReturn(true);
        when(conn.getMetaData()).thenReturn(meta);
        when(meta.getURL()).thenReturn("jdbc:postgresql://localhost:5432/biadmin");
        when(conn.createStatement()).thenReturn(ddlStmt);
        when(conn.prepareStatement(anyString())).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            return sql.startsWith("DELETE") ? deletePs : insertPs;
        });
        when(deletePs.getConnection()).thenReturn(conn);
        when(insertPs.getConnection()).thenReturn(conn);
        when(insertPs.executeBatch()).thenReturn(new int[] { 1 });

        ManagedOdsTableWriter writer = new ManagedOdsTableWriter(null, null, new JdbcTemplate(dataSource));
        List<ManagedOdsTableWriter.ColumnDef> cols = List.of(
            new ManagedOdsTableWriter.ColumnDef("payload", "JSONB"),
            new ManagedOdsTableWriter.ColumnDef("_dts_file_hash", "VARCHAR(128)")
        );

        long written = writer.writeRows(
            null,
            "public.ods_json_events",
            cols,
            List.of(List.of("{\"event\":\"login\"}", "sha256-abc")),
            false,
            Map.of("_dts_file_hash", "sha256-abc"),
            List.of(),
            ManagedOdsTableWriter.ConflictMode.NONE
        );

        assertThat(written).isEqualTo(1L);
        InOrder order = inOrder(conn, ddlStmt, deletePs, insertPs);
        order.verify(conn).setAutoCommit(false);
        order.verify(ddlStmt).execute(eq("CREATE TABLE IF NOT EXISTS \"public\".\"ods_json_events\" (\"payload\" JSONB, \"_dts_file_hash\" VARCHAR(128))"));
        order.verify(deletePs).setString(1, "sha256-abc");
        order.verify(deletePs).executeUpdate();
        order.verify(insertPs).setObject(eq(1), any(PGobject.class));
        order.verify(insertPs).setString(2, "sha256-abc");
        order.verify(insertPs).executeBatch();
        order.verify(conn).commit();
    }

    @Test
    void fileExecutionSourceServicePreservesJsonAndLogFileTypes() {
        FileExecutionSourceService service = new FileExecutionSourceService(
            mock(IngestionExecutionRepository.class),
            mock(IngestionAccessContractService.class),
            objectMapper
        );

        IngestionTask jsonTask = new IngestionTask();
        jsonTask.setSourceConfig(objectMapper.createObjectNode()
            .put("_fileId", "f-json")
            .put("_fileType", "json")
            .put("_originalName", "events.ndjson"));
        JsonNode jsonSnap = service.freeze(jsonTask);
        assertThat(jsonSnap.path("fileType").asText()).isEqualTo("json");

        IngestionTask logTask = new IngestionTask();
        logTask.setSourceConfig(objectMapper.createObjectNode()
            .put("_fileId", "f-log")
            .put("_originalName", "nginx_access.log"));
        JsonNode logSnap = service.freeze(logTask);
        assertThat(logSnap.path("fileType").asText()).isEqualTo("log");

        IngestionTask csvTask = new IngestionTask();
        csvTask.setSourceConfig(objectMapper.createObjectNode()
            .put("_fileId", "f-csv")
            .put("_fileType", "csv")
            .put("_originalName", "orders.csv"));
        assertThat(service.freeze(csvTask).path("fileType").asText()).isEqualTo("csv");
    }
}
