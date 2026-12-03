package com.yuzhi.dts.analytics.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.domain.AnalyticsField;
import com.yuzhi.dts.analytics.domain.AnalyticsTable;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsFieldRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsTableRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class MbqlToSqlServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void translateSelect_rendersFilterWithBindings() throws Exception {
        AnalyticsDatabaseRepository databaseRepository = mock(AnalyticsDatabaseRepository.class);
        AnalyticsTableRepository tableRepository = mock(AnalyticsTableRepository.class);
        AnalyticsFieldRepository fieldRepository = mock(AnalyticsFieldRepository.class);

        AnalyticsTable table = new AnalyticsTable();
        table.setId(10L);
        table.setDatabaseId(99L);
        table.setSchemaName("public");
        table.setName("orders");
        when(tableRepository.findById(10L)).thenReturn(Optional.of(table));

        AnalyticsField id = new AnalyticsField();
        id.setId(100L);
        id.setTableId(10L);
        id.setDatabaseId(99L);
        id.setName("id");

        AnalyticsField status = new AnalyticsField();
        status.setId(101L);
        status.setTableId(10L);
        status.setDatabaseId(99L);
        status.setName("status");

        when(fieldRepository.findAllByTableIdOrderByPositionAscIdAsc(10L)).thenReturn(List.of(id, status));

        MbqlToSqlService service = new MbqlToSqlService(databaseRepository, tableRepository, fieldRepository);

        JsonNode mbql = objectMapper.readTree(
                """
                {
                  "source-table": 10,
                  "fields": [["field", 100], ["field", 101]],
                  "filter": ["and",
                    ["=", ["field", 100], 1],
                    ["in", ["field", 101], ["new", null]],
                    ["not-null", ["field", 101]]
                  ],
                  "limit": 50
                }
                """);

        MbqlToSqlService.TranslationResult result =
                service.translateSelect(99L, mbql, new DatasetQueryService.DatasetConstraints(2000, 60, "UTC"));

        assertThat(result.sql())
                .contains("SELECT \"t0\".\"id\", \"t0\".\"status\" FROM \"public\".\"orders\" AS \"t0\" WHERE")
                .contains("\"t0\".\"id\" = ?")
                .contains("\"t0\".\"status\" IN (?)")
                .contains("\"t0\".\"status\" IS NULL")
                .contains("\"t0\".\"status\" IS NOT NULL")
                .contains("LIMIT 50");

        assertThat(result.bindings()).containsExactly(1L, "new");
    }

    @Test
    void translateSelect_rejectsUnsupportedKeys() throws Exception {
        AnalyticsDatabaseRepository databaseRepository = mock(AnalyticsDatabaseRepository.class);
        AnalyticsTableRepository tableRepository = mock(AnalyticsTableRepository.class);
        AnalyticsFieldRepository fieldRepository = mock(AnalyticsFieldRepository.class);
        MbqlToSqlService service = new MbqlToSqlService(databaseRepository, tableRepository, fieldRepository);

        JsonNode mbql = objectMapper.readTree(
                """
                { "source-table": 10, "limit-by": [["field", 100], 5] }
                """);

        assertThatThrownBy(() -> service.translateSelect(1L, mbql, DatasetQueryService.DatasetConstraints.defaults()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MBQL query key is not supported yet");
    }

    @Test
    void translateSelect_usesDialectAwareLimitForOracleSqlServerAndDefault() throws Exception {
        AnalyticsDatabaseRepository databaseRepository = mock(AnalyticsDatabaseRepository.class);
        AnalyticsTableRepository tableRepository = mock(AnalyticsTableRepository.class);
        AnalyticsFieldRepository fieldRepository = mock(AnalyticsFieldRepository.class);

        AnalyticsTable table = new AnalyticsTable();
        table.setId(10L);
        table.setDatabaseId(99L);
        table.setSchemaName("public");
        table.setName("orders");
        when(tableRepository.findById(10L)).thenReturn(Optional.of(table));

        AnalyticsField id = new AnalyticsField();
        id.setId(100L);
        id.setTableId(10L);
        id.setDatabaseId(99L);
        id.setName("id");
        when(fieldRepository.findAllByTableIdOrderByPositionAscIdAsc(10L)).thenReturn(List.of(id));

        MbqlToSqlService service = new MbqlToSqlService(databaseRepository, tableRepository, fieldRepository);
        JsonNode unorderedMbql = objectMapper.readTree("{\"source-table\": 10, \"fields\": [[\"field\", 100]], \"limit\": 25}");
        JsonNode orderedMbql = objectMapper.readTree("""
                {
                  "source-table": 10,
                  "fields": [["field", 100]],
                  "order-by": [["desc", ["field", 100]]],
                  "page": {"items": 25, "page": 2}
                }
                """);

        // Oracle
        AnalyticsDatabase oracleDb = new AnalyticsDatabase();
        oracleDb.setEngine("oracle");
        when(databaseRepository.findById(99L)).thenReturn(Optional.of(oracleDb));
        assertThat(service.translateSelect(99L, unorderedMbql, DatasetQueryService.DatasetConstraints.defaults()).sql())
                .endsWith("FETCH FIRST 25 ROWS ONLY")
                .doesNotContain("LIMIT ");
        assertThat(service.translateSelect(99L, orderedMbql, DatasetQueryService.DatasetConstraints.defaults()).sql())
                .endsWith("OFFSET 25 ROWS FETCH NEXT 25 ROWS ONLY")
                .doesNotContain("LIMIT ");

        // SQL Server
        AnalyticsDatabase sqlServerDb = new AnalyticsDatabase();
        sqlServerDb.setEngine("sqlserver");
        when(databaseRepository.findById(99L)).thenReturn(Optional.of(sqlServerDb));
        assertThat(service.translateSelect(99L, unorderedMbql, DatasetQueryService.DatasetConstraints.defaults()).sql())
                .endsWith("ORDER BY (SELECT NULL) OFFSET 0 ROWS FETCH NEXT 25 ROWS ONLY")
                .doesNotContain("LIMIT ");
        assertThat(service.translateSelect(99L, orderedMbql, DatasetQueryService.DatasetConstraints.defaults()).sql())
                .endsWith("DESC OFFSET 25 ROWS FETCH NEXT 25 ROWS ONLY")
                .doesNotContain("LIMIT ");

        // Unspecified engine -> PG LIMIT default
        when(databaseRepository.findById(99L)).thenReturn(Optional.empty());
        assertThat(service.translateSelect(99L, unorderedMbql, DatasetQueryService.DatasetConstraints.defaults()).sql())
                .endsWith("LIMIT 25");
    }
}
