package com.yuzhi.dts.ingestion.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.ingestion.service.dto.ColumnInfo;
import com.yuzhi.dts.ingestion.service.etl.FileUploadService;
import com.yuzhi.dts.ingestion.service.etl.ManagedOdsTableWriter;
import java.util.List;
import java.util.Map;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class FileUploadResourceLandTest {

    private FileUploadService fileUploadService;
    private ManagedOdsTableWriter odsTableWriter;
    private FileUploadResource resource;

    @BeforeEach
    void setUp() {
        fileUploadService = mock(FileUploadService.class);
        odsTableWriter = mock(ManagedOdsTableWriter.class);
        resource = new FileUploadResource(fileUploadService);
        resource.setOdsTableWriter(odsTableWriter);

        ManagedOdsTableWriter realHelper = new ManagedOdsTableWriter(null, null, null);
        when(odsTableWriter.sanitizeColumnName(any(), any(Integer.class), any()))
            .thenAnswer(inv -> realHelper.sanitizeColumnName(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));
        when(odsTableWriter.resolveSafeColumnSqlType(any(), any(), any(Integer.class)))
            .thenAnswer(inv -> realHelper.resolveSafeColumnSqlType(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)));
        when(odsTableWriter.parseAndValidateTarget(any()))
            .thenAnswer(inv -> realHelper.parseAndValidateTarget(inv.getArgument(0)));
    }

    @Test
    void landUploadedFileOnAppendDeduplicatesByFileHashAndPreservesInferredSqlTypes() throws Exception {
        when(fileUploadService.parseAllRowsById("file-json-99", null, null, null, null)).thenReturn(
            new FileUploadService.ParsedFileRows(
                "file-json-99",
                "events.ndjson",
                "json",
                "sha256-unique-file",
                List.of(
                    new ColumnInfo("id", "LONG", 100, "id"),
                    new ColumnInfo("score", "DOUBLE", 100, "score"),
                    new ColumnInfo("flag", "BOOLEAN", 100, "flag"),
                    new ColumnInfo("payload", "JSONB", 100, "payload")
                ),
                List.of(List.of("1", "98.5", "true", "{\"k\":\"v\"}")),
                0,
                null,
                List.of(),
                null
            )
        );
        when(odsTableWriter.writeRows(any(), eq("public.ods_events"), anyList(), anyList(), eq(false), anyMap(), anyList(), any()))
            .thenReturn(1L);

        var response = resource.landUploadedFile(
            new FileUploadResource.FileLandRequest("file-json-99", "public.ods_events", null, "APPEND", null, null, null, null, 42L),
            "trace-append-1"
        );

        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().writtenRows()).isEqualTo(1L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ManagedOdsTableWriter.ColumnDef>> colsCaptor = ArgumentCaptor.forClass(List.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> deleteFilterCaptor = ArgumentCaptor.forClass(Map.class);
        verify(odsTableWriter).writeRows(
            eq(null),
            eq("public.ods_events"),
            colsCaptor.capture(),
            anyList(),
            eq(false),
            deleteFilterCaptor.capture(),
            eq(List.of()),
            eq(ManagedOdsTableWriter.ConflictMode.NONE)
        );

        assertThat(colsCaptor.getValue())
            .extracting(ManagedOdsTableWriter.ColumnDef::name, ManagedOdsTableWriter.ColumnDef::sqlType)
            .contains(
                Tuple.tuple("id", "BIGINT"),
                Tuple.tuple("score", "DOUBLE PRECISION"),
                Tuple.tuple("flag", "BOOLEAN"),
                Tuple.tuple("payload", "JSONB"),
                Tuple.tuple("_dts_file_hash", "VARCHAR(128)")
            );
        assertThat(deleteFilterCaptor.getValue()).containsExactlyEntriesOf(Map.of("_dts_file_hash", "sha256-unique-file"));
    }

    @Test
    void landUploadedFileOnReplaceTruncatesWithoutHashDeleteFilter() throws Exception {
        when(fileUploadService.parseAllRowsById("file-log-88", null, null, "NGINX", null)).thenReturn(
            new FileUploadService.ParsedFileRows(
                "file-log-88",
                "access.log",
                "log",
                "sha256-log",
                List.of(new ColumnInfo("status", "LONG", 100, "status")),
                List.of(List.of("200")),
                0,
                null,
                List.of(),
                "NGINX"
            )
        );
        when(odsTableWriter.writeRows(any(), eq("public.ods_nginx"), anyList(), anyList(), eq(true), anyMap(), anyList(), any()))
            .thenReturn(1L);

        resource.landUploadedFile(
            new FileUploadResource.FileLandRequest("file-log-88", "public.ods_nginx", null, "REPLACE", null, null, "NGINX", null, null),
            "trace-replace-1"
        );

        verify(odsTableWriter).writeRows(
            eq(null),
            eq("public.ods_nginx"),
            anyList(),
            anyList(),
            eq(true),
            eq(Map.of()),
            eq(List.of()),
            eq(ManagedOdsTableWriter.ConflictMode.NONE)
        );
    }
}
