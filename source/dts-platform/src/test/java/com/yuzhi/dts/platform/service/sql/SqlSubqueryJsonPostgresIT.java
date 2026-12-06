package com.yuzhi.dts.platform.service.sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.platform.service.sql.dto.ColumnMetaDto;
import com.yuzhi.dts.platform.service.sql.dto.ResultMetaDto;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class SqlSubqueryJsonPostgresIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17.6");

    @Test
    void recheckPreservesJsonOperatorsPrecisionAndScope() {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        var stream = mock(SqlResultStreamService.class);
        var service = new SqlSubqueryServiceImpl(dataSource, stream);
        UUID id = UUID.randomUUID();
        List<ColumnMetaDto> columns = List.of(new ColumnMetaDto("payload", "jsonb", true),
            new ColumnMetaDto("legacy", "string", true), new ColumnMetaDto("sql_null", "jsonb", true));
        when(stream.getMeta(id)).thenReturn(new ResultMetaDto(id, "SUCCESS", columns, 1L, false, null, null));
        var row = new LinkedHashMap<String, Object>();
        row.put("payload", "{\"编号\":9007199254740993}");
        row.put("legacy", Map.of("type", "json", "value", "null", "null", false));
        row.put("sql_null", null);
        when(stream.streamRange(id, 0, 100_000)).thenReturn(Stream.of(row));

        String view = service.createTempView(id).viewName();
        try {
            assertThat(service.sourceExecutionId(view)).isEqualTo(id);
            String select = "SELECT payload->>'编号' AS code, payload AS data, legacy, sql_null FROM " + view;
            var result = service.executeOnView(view, select);
            @SuppressWarnings("unchecked")
            var rows = (List<Map<String, Object>>) result.get("rows");
            assertThat(rows).hasSize(1);
            assertThat(rows.getFirst()).containsEntry("code", "9007199254740993").containsEntry("legacy", "null")
                .containsEntry("sql_null", null);
            assertThat(String.valueOf(rows.getFirst().get("data"))).contains("9007199254740993");
            assertThat(result.get("columnMeta")).isEqualTo(List.of(new ColumnMetaDto("code", "text", true),
                new ColumnMetaDto("data", "jsonb", true), new ColumnMetaDto("legacy", "json", true),
                new ColumnMetaDto("sql_null", "jsonb", true)));
            assertThatThrownBy(() -> service.executeOnView(view, "SELECT * FROM information_schema.tables"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("只允许读取当前临时结果");
            assertThatThrownBy(() -> service.executeOnView(view, select, "another-user"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("不存在或已过期");
        } finally {
            service.dropView(view);
        }
    }
}
