package com.yuzhi.dts.analytics.service.semantic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.domain.AnalyticsField;
import com.yuzhi.dts.analytics.domain.AnalyticsSemanticModel;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsFieldRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsMetricRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsSemanticJoinRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsSemanticModelRepository;
import com.yuzhi.dts.analytics.repository.AnalyticsVirtualDatasetRepository;
import com.yuzhi.dts.analytics.service.analysis.AnalysisQueryGateway;
import com.yuzhi.dts.analytics.web.support.PlatformContext;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SemanticQueryDialectTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AnalyticsSemanticModelRepository semanticModelRepository;
    private AnalyticsSemanticJoinRepository semanticJoinRepository;
    private AnalyticsMetricRepository metricRepository;
    private AnalyticsFieldRepository fieldRepository;
    private AnalyticsVirtualDatasetRepository virtualDatasetRepository;
    private AnalysisQueryGateway analysisQueryGateway;
    private PlatformIndicatorPlanClient indicatorPlans;
    private AnalyticsDatabaseRepository databaseRepository;
    private SemanticQueryService service;

    @BeforeEach
    void setUp() {
        semanticModelRepository = mock(AnalyticsSemanticModelRepository.class);
        semanticJoinRepository = mock(AnalyticsSemanticJoinRepository.class);
        metricRepository = mock(AnalyticsMetricRepository.class);
        fieldRepository = mock(AnalyticsFieldRepository.class);
        virtualDatasetRepository = mock(AnalyticsVirtualDatasetRepository.class);
        analysisQueryGateway = mock(AnalysisQueryGateway.class);
        indicatorPlans = mock(PlatformIndicatorPlanClient.class);
        databaseRepository = mock(AnalyticsDatabaseRepository.class);

        service = new SemanticQueryService(
            semanticModelRepository,
            semanticJoinRepository,
            metricRepository,
            fieldRepository,
            virtualDatasetRepository,
            analysisQueryGateway,
            objectMapper,
            indicatorPlans,
            databaseRepository
        );

        AnalyticsSemanticModel model = new AnalyticsSemanticModel();
        model.setDatabaseId(77L);
        model.setTableId(501L);
        model.setModelName("sales_orders");
        model.setSchemaName("dw");
        model.setTableName("fact_sales");
        model.setSecurityLevel("DATA_PUBLIC");

        AnalyticsField deptField = new AnalyticsField();
        deptField.setDatabaseId(77L);
        deptField.setTableId(501L);
        deptField.setName("dept_code");
        deptField.setDisplayName("部门");
        deptField.setBaseType("type/Text");
        deptField.setActive(true);

        when(semanticModelRepository.findByModelNameIgnoreCase("sales_orders")).thenReturn(Optional.of(model));
        when(semanticModelRepository.findAll()).thenReturn(List.of(model));
        when(metricRepository.findAllByArchivedFalseOrderByIdAsc()).thenReturn(List.of());
        when(fieldRepository.findAllByActiveTrueOrderByTableIdAscPositionAscIdAsc()).thenReturn(List.of(deptField));
    }

    @Test
    void previewSqlUsesDialectAwarePaginationForOracleSqlServerAndXinchuangEngines() throws Exception {
        PlatformContext context = new PlatformContext("dept-a", "DATA_CONFIDENTIAL", "ROLE_ANALYST");
        var unorderedBody = objectMapper.readTree(
            """
            {
              "base": "sales_orders",
              "dimensions": ["sales_orders.dept_code"],
              "limit": 50
            }
            """
        );
        var orderedBody = objectMapper.readTree(
            """
            {
              "base": "sales_orders",
              "dimensions": ["sales_orders.dept_code"],
              "order_by": [{"field": "sales_orders.dept_code", "direction": "desc"}],
              "limit": 50
            }
            """
        );

        // Oracle
        when(databaseRepository.findById(77L)).thenReturn(Optional.of(dbWithEngine("oracle")));
        String oracleSql = extractSqlPreview(service.previewSql(unorderedBody, context));
        assertThat(oracleSql).endsWith("FETCH FIRST 50 ROWS ONLY").doesNotContain("LIMIT ");

        // SQL Server unordered -> TOP wrapper; ordered -> OFFSET/FETCH
        when(databaseRepository.findById(77L)).thenReturn(Optional.of(dbWithEngine("sqlserver")));
        String sqlServerUnordered = extractSqlPreview(service.previewSql(unorderedBody, context));
        assertThat(sqlServerUnordered)
            .startsWith("SELECT TOP (50) * FROM (SELECT ")
            .endsWith(") _dts_lim")
            .doesNotContain("LIMIT ");
        String sqlServerOrdered = extractSqlPreview(service.previewSql(orderedBody, context));
        assertThat(sqlServerOrdered)
            .endsWith("ORDER BY dept_code DESC OFFSET 0 ROWS FETCH NEXT 50 ROWS ONLY")
            .doesNotContain("LIMIT ");

        // Kingbase / openGauss / DM / unspecified default -> LIMIT
        for (String engine : List.of("kingbase", "opengauss", "dm")) {
            when(databaseRepository.findById(77L)).thenReturn(Optional.of(dbWithEngine(engine)));
            assertThat(extractSqlPreview(service.previewSql(unorderedBody, context))).endsWith("LIMIT 50");
        }
        when(databaseRepository.findById(77L)).thenReturn(Optional.empty());
        assertThat(extractSqlPreview(service.previewSql(unorderedBody, context))).endsWith("LIMIT 50");
    }

    @SuppressWarnings("unchecked")
    private String extractSqlPreview(Map<String, Object> response) {
        Map<String, Object> meta = (Map<String, Object>) response.get("meta");
        return (String) meta.get("sql_preview");
    }

    private AnalyticsDatabase dbWithEngine(String engine) {
        AnalyticsDatabase db = new AnalyticsDatabase();
        db.setId(77L);
        db.setEngine(engine);
        return db;
    }
}
