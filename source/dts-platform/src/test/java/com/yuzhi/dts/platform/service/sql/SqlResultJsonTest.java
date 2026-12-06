package com.yuzhi.dts.platform.service.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.platform.domain.explore.QueryExecution;
import com.yuzhi.dts.platform.domain.explore.QueryExecutionChunk;
import com.yuzhi.dts.platform.domain.explore.ResultSet;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionChunkRepository;
import com.yuzhi.dts.platform.repository.explore.QueryExecutionRepository;
import com.yuzhi.dts.platform.repository.explore.ResultSetRepository;
import com.yuzhi.dts.platform.service.sql.dto.ColumnMetaDto;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.junit.jupiter.api.Test;

class SqlResultJsonTest {
    private static final String PAYLOAD = "{\"编号\":9007199254740993,\"明细\":[null,\"a\\nb\"]}";
    private final ObjectMapper mapper = new ObjectMapper();
    private final QueryExecutionRepository executions = mock(QueryExecutionRepository.class);
    private final ResultSetRepository results = mock(ResultSetRepository.class);
    private final QueryExecutionChunkRepository chunks = mock(QueryExecutionChunkRepository.class);
    private final SqlResultStreamService service = new SqlResultStreamServiceImpl(executions, results, chunks, mapper);

    @Test
    void pagingAndExportsKeepTypedAndHistoricalPayloadsLossless() throws Exception {
        var row = new LinkedHashMap<String, Object>();
        row.put("payload.alias", PAYLOAD);
        row.put("legacy", Map.of("type", "json", "value", "[1,2]", "null", false));
        row.put("json_null", "null");
        row.put("sql_null", null);
        row.put("ordinary", "{\"note\":\"text\"}");
        row.put("long_json", "\"" + "a".repeat(33_000) + "\"");
        var id = result(row, List.of(
            column("payload.alias", "jsonb"), column("legacy", "string"), column("json_null", "jsonb"),
            column("sql_null", "jsonb"), column("ordinary", "text"), column("long_json", "jsonb")
        ));

        var page = service.getPage(id, 1, 10);
        assertThat(page.columns()).extracting(ColumnMetaDto::dataType).containsExactly("jsonb", "json", "jsonb", "jsonb", "text", "jsonb");
        assertThat(page.rows().getFirst()).containsEntry("payload.alias", PAYLOAD).containsEntry("legacy", "[1,2]")
            .containsEntry("json_null", "null").containsEntry("sql_null", null).containsEntry("ordinary", row.get("ordinary"));

        var json = new ByteArrayOutputStream();
        service.exportJson(id, json);
        String nativeJson = json.toString(StandardCharsets.UTF_8);
        assertThat(nativeJson).contains("\"payload.alias\":" + PAYLOAD, "\"legacy\":[1,2]", "9007199254740993");
        assertThat(mapper.readTree(nativeJson).get(0).get("ordinary").asText()).isEqualTo(row.get("ordinary"));

        var csv = new ByteArrayOutputStream();
        service.exportCsv(id, csv);
        assertThat(csv.toString(StandardCharsets.UTF_8)).contains(PAYLOAD.replace("\"", "\"\""), "\"[1,2]\"", "\"" + "a".repeat(33_000));

        var excel = new ByteArrayOutputStream();
        service.exportExcel(id, excel);
        try (var workbook = WorkbookFactory.create(new ByteArrayInputStream(excel.toByteArray()))) {
            var cells = workbook.getSheetAt(0).getRow(1);
            assertThat(cells.getCell(0).getStringCellValue()).isEqualTo(PAYLOAD);
            assertThat(cells.getCell(1).getStringCellValue()).isEqualTo("[1,2]");
            assertThat(cells.getCell(2).getStringCellValue()).isEqualTo("null");
            assertThat(cells.getCell(5).getStringCellValue()).contains("请导出 JSON 或 CSV");
        }
    }

    @Test
    void jsonExportRejectsMalformedStoredPayload() throws Exception {
        var id = result(Map.of("payload", "{} {}"), List.of(column("payload", "jsonb")));
        assertThatThrownBy(() -> service.exportJson(id, new ByteArrayOutputStream())).isInstanceOf(UncheckedIOException.class);
    }

    private UUID result(Map<String, Object> row, List<ColumnMetaDto> columns) throws Exception {
        var id = UUID.randomUUID();
        var resultId = UUID.randomUUID();
        var execution = new QueryExecution();
        execution.setResultSetId(resultId);
        var result = new ResultSet();
        result.setPreviewColumns(mapper.writeValueAsString(Map.of("columnMeta", columns)));
        result.setRowCount(1L);
        var chunk = new QueryExecutionChunk();
        chunk.setRowStart(0L);
        chunk.setRowEnd(1L);
        chunk.setRowsJson(mapper.writeValueAsString(List.of(row)));
        when(executions.findById(id)).thenReturn(Optional.of(execution));
        when(results.findById(resultId)).thenReturn(Optional.of(result));
        when(chunks.findByExecutionIdOrderByChunkIndexAsc(id)).thenReturn(List.of(chunk));
        return id;
    }

    private ColumnMetaDto column(String name, String type) {
        return new ColumnMetaDto(name, type, true);
    }
}
