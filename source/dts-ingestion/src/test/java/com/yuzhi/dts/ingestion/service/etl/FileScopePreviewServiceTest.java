package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.ingestion.repository.IngestionTaskRepository;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class FileScopePreviewServiceTest {

    private final UUID dataSourceId = UUID.randomUUID();
    private final IngestionSourceResolver sources = mock(IngestionSourceResolver.class);
    private final JdbcMetadataService metadata = mock(JdbcMetadataService.class);
    private final IngestionTaskRepository tasks = mock(IngestionTaskRepository.class);
    private final FileScopePreviewService service = new FileScopePreviewService(sources, metadata, tasks);

    @Test
    void looksUpTheQualifiedTableInTheSelectedWarehouse() throws Exception {
        var info = new JdbcMetadataService.JdbcConnectionInfo(
            "jdbc:postgresql://example.test/warehouse", null, null, null, null, Map.of()
        );
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        when(sources.resolveJdbcInfo(dataSourceId)).thenReturn(info);
        when(metadata.openConnection(info)).thenReturn(connection);
        when(connection.prepareStatement("select to_regclass(?)::oid::bigint")).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true);

        assertThat(service.preview(request("west.ods_file")).objectId()).isNull();
        verify(statement).setString(1, "\"west\".\"ods_file\"");
        verify(connection).setReadOnly(true);
    }

    @Test
    void rejectsAnUnresolvedTargetAndBothInternalLedgersBeforeJdbc() {
        assertThatThrownBy(() -> service.preview(request("ods_file")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("schema.table");
        for (String name : new String[] { "dts_file_scope_head", "dts_file_scope_batch" }) {
            assertThatThrownBy(() -> service.preview(request("public." + name)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("INGESTION_TARGET_FORBIDDEN_SYSTEM");
        }
        verifyNoInteractions(sources, metadata);
    }

    private FileScopePreviewService.Request request(String targetTable) {
        return new FileScopePreviewService.Request(null, dataSourceId, targetTable, "branch", "2026-11");
    }
}
