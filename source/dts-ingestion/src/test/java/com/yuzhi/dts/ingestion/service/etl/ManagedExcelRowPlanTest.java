package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.ingestion.config.AddaxProperties;
import com.yuzhi.dts.ingestion.config.InfraSecurityProperties;
import com.yuzhi.dts.ingestion.service.infra.InfraSettingsCryptoService;
import com.yuzhi.dts.ingestion.service.infra.IngestionSettingsService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class ManagedExcelRowPlanTest {
    @TempDir Path directory;
    private AddaxJobService service;

    @BeforeEach
    void setup() {
        var security = new InfraSecurityProperties();
        security.setEncryptionKey(Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8)));
        security.setKeyVersion("v1");
        var crypto = new InfraSettingsCryptoService(security);
        crypto.init();
        var properties = new AddaxProperties();
        properties.setJobDir(directory.toString());
        var mapper = new ObjectMapper();
        service = new AddaxJobService(properties, mock(IngestionSettingsService.class), mapper,
            mock(JdbcMetadataService.class), new AddaxJdbcConfigNormalizer(mapper), new MockEnvironment(), crypto);
    }

    @ParameterizedTest
    @ValueSource(strings = {"xls", "xlsx"})
    @SuppressWarnings("unchecked")
    void carriesOriginalPositionIntoTheAtomicStage(String format) {
        var result = service.createJob("source-rows", "excelreader", source(format, true), "postgresqlwriter", writer(),
            null, "full_refresh", null, Map.of("executionId", 42L, "taskId", 7L, "batchId", "batch-42",
                "fileWriteBinding", Map.of("schemaName", "public", "tableName", "ods_rows",
                    "bindingId", "1839b026-9b70-4b47-b56c-835bd2bef201")));
        var content = content(result.jobConfig());
        var reader = (Map<String, Object>) ((Map<?, ?>) content.get("reader")).get("parameter");
        var writer = (Map<String, Object>) ((Map<?, ?>) content.get("writer")).get("parameter");
        assertThat(reader.get("includeSourceRowNumber")).isEqualTo(true);
        assertThat((List<String>) writer.get("column")).containsExactly("\"name\"", "\"amount\"", "\"_dts_row_number\"");
        assertThat(writer.toString()).contains("_dts_model_refresh_42");
        assertThat(writer).doesNotContainKey("postSql");
    }

    @Test
    @SuppressWarnings("unchecked")
    void stagedWriterKeepsBusinessFieldsDistinctFromGeneratedAndTechnicalColumns() {
        var source = source("xlsx", true);
        source.put("_autoId", true);
        source.put("_fileColumns", List.of(
            Map.of("safeName", "ID", "type", "long"),
            Map.of("safeName", "ID_2", "type", "long"),
            Map.of("safeName", "_DTS_ROW_NUMBER", "type", "string")
        ));
        var result = service.createJob("source-id", "excelreader", source, "postgresqlwriter", writer(),
            null, "full_refresh", null, Map.of("executionId", 42L,
                "fileWriteBinding", Map.of("schemaName", "public", "tableName", "ods_rows",
                    "bindingId", "1839b026-9b70-4b47-b56c-835bd2bef201")));

        var parameters = (Map<?, ?>) ((Map<?, ?>) content(result.jobConfig()).get("writer")).get("parameter");
        assertThat((List<String>) parameters.get("column"))
            .containsExactly("\"id_2\"", "\"id_2_2\"", "\"_dts_row_number_2\"", "\"_dts_row_number\"");
    }

    @Test
    @SuppressWarnings("unchecked")
    void stagedWriterNormalizesPrefixAndSuffixBeforeDisambiguation() {
        var source = source("xlsx", true);
        source.put("_fileColumns", List.of(
            Map.of("safeName", "DTS_TASK", "type", "string"),
            Map.of("safeName", "DOC", "type", "string")
        ));
        var writer = writer();
        writer.put("_columnPrefix", " _ ");
        writer.put("_columnSuffix", " _ID ");
        var result = service.createJob("source-prefix", "excelreader", source, "postgresqlwriter", writer,
            null, "full_refresh", null, Map.of("executionId", 42L,
                "fileWriteBinding", Map.of("schemaName", "public", "tableName", "ods_rows",
                    "bindingId", "1839b026-9b70-4b47-b56c-835bd2bef201")));

        var parameters = (Map<?, ?>) ((Map<?, ?>) content(result.jobConfig()).get("writer")).get("parameter");
        assertThat((List<String>) parameters.get("column"))
            .containsExactly("\"_dts_task_id_2\"", "\"_doc_id\"", "\"_dts_row_number\"");
    }

    @Test
    void preservesTheColumnContractForUnmanagedExcel() {
        var result = service.createJob("legacy-rows", "excelreader", source("xlsx", false), "postgresqlwriter", writer(), null);
        var content = content(result.jobConfig());
        var reader = (Map<?, ?>) ((Map<?, ?>) content.get("reader")).get("parameter");
        var writer = (Map<?, ?>) ((Map<?, ?>) content.get("writer")).get("parameter");
        assertThat(reader.containsKey("includeSourceRowNumber")).isFalse();
        assertThat((List<?>) writer.get("column")).hasSize(2);
    }

    @Test
    void leavesCsvRecordsOnTheirExistingContract() {
        var result = service.createJob("csv-rows", "txtfilereader", source("csv", false), "postgresqlwriter", writer(), null);
        var content = content(result.jobConfig());
        var reader = (Map<?, ?>) ((Map<?, ?>) content.get("reader")).get("parameter");
        var writer = (Map<?, ?>) ((Map<?, ?>) content.get("writer")).get("parameter");
        assertThat(reader.containsKey("includeSourceRowNumber")).isFalse();
        assertThat((List<?>) writer.get("column")).hasSize(2);
    }

    @Test
    @SuppressWarnings("unchecked")
    void managedCsvUsesOriginalRecordPositionsAndServerOwnedLimits() {
        var source = source("csv", true);
        source.put("sourceLimits", Map.of("maxCells", Long.MAX_VALUE));
        var result = service.createJob("source-csv", "txtfilereader", source, "postgresqlwriter", writer(),
            null, "full_refresh", null, Map.of("executionId", 42L, "taskId", 7L, "batchId", "batch-42",
                "fileWriteBinding", Map.of("schemaName", "public", "tableName", "ods_rows",
                    "bindingId", "1839b026-9b70-4b47-b56c-835bd2bef201")));
        var content = content(result.jobConfig());
        var reader = (Map<String, Object>) content.get("reader");
        var parameters = (Map<String, Object>) reader.get("parameter");
        var writer = (Map<String, Object>) ((Map<?, ?>) content.get("writer")).get("parameter");
        assertThat(reader.get("name")).isEqualTo("dtscsvreader");
        assertThat(parameters.get("sourceRowNumberKind")).isEqualTo("CSV_RECORD");
        assertThat(parameters.get("sourceRowNumberContractVersion")).isEqualTo(1);
        assertThat(parameters.get("sourceColumnCount")).isEqualTo(2);
        assertThat(((Map<?, ?>) parameters.get("sourceLimits")).get("maxCells")).isEqualTo(FileParsingLimits.MAX_CELLS);
        assertThat((List<String>) writer.get("column")).containsExactly("\"name\"", "\"amount\"", "\"_dts_row_number\"");
        assertThat(writer).doesNotContainKey("postSql");
        assertThat(writer.toString()).contains("_dts_model_refresh_42");
    }

    private Map<String, Object> source(String format, boolean managed) {
        var source = new LinkedHashMap<String, Object>();
        source.put("path", "/tmp/source." + format);
        source.put("header", true);
        source.put("_fileType", format);
        source.put("_fileColumns", List.of(Map.of("name", "name", "type", "string"), Map.of("name", "amount", "type", "string")));
        if (managed) {
            source.put("_fileId", "source-file");
            source.put("_fileLanding", Map.of("landingMode", "create_new", "targetTable", "public.ods_rows", "loadMode", "replace"));
        }
        return source;
    }

    private Map<String, Object> writer() {
        return new LinkedHashMap<>(Map.of("jdbcUrl", "jdbc:postgresql://localhost:5432/example", "username", "test",
            "password", "test", "table", List.of("public.ods_rows")));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> content(Map<String, Object> job) {
        return ((List<Map<String, Object>>) ((Map<?, ?>) job.get("job")).get("content")).getFirst();
    }
}
