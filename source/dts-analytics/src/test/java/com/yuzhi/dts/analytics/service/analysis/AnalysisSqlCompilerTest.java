package com.yuzhi.dts.analytics.service.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuzhi.dts.analytics.domain.AnalyticsDatabase;
import com.yuzhi.dts.analytics.repository.AnalyticsDatabaseRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AnalysisSqlCompilerTest {

    private final AnalysisSqlCompiler compiler = new AnalysisSqlCompiler(new AnalysisQuerySpecValidator());

    @Test
    void compilesPinnedSpecIntoParameterizedReadOnlyPlan() {
        GovernedAnalysisDatasetContract contract = contract();
        AnalysisQuerySpec spec = new AnalysisQuerySpec(
            "dts.analysis/v1",
            new AnalysisQuerySpec.DatasetRef(contract.datasetId(), 3, "r7", "checksum-7"),
            List.of(new AnalysisQuerySpec.DimensionSelection("project_code", null)),
            List.of(new AnalysisQuerySpec.MetricSelection("record_count", null)),
            List.of(),
            List.of(new AnalysisQuerySpec.FilterSelection("project_code", "EQ", List.of("P-001"), true)),
            null,
            List.of(new AnalysisQuerySpec.OrderSelection("record_count", "DESC")),
            100,
            new AnalysisQuerySpec.Visualization("table", Map.of())
        );

        AnalysisSqlCompiler.CompiledAnalysisQuery compiled = compiler.compile(spec, contract, 11L, List.of());

        assertThat(compiled.sql())
            .startsWith("SELECT")
            .contains("FROM (select project_code from ads_project_health) governed_dataset")
            .contains("COUNT(*) AS \"record_count\"")
            .contains("\"project_code\" = ?")
            .contains("LIMIT 101");
        assertThat(compiled.bindings()).containsExactly("P-001");
        assertThat(compiled.constraints().maxResults()).isEqualTo(101);
        assertThat(compiled.requestedLimit()).isEqualTo(100);
    }

    @Test
    void rejectsUnsafeContractIdentifiersInsteadOfInterpolatingThem() {
        GovernedAnalysisDatasetContract contract = contract();
        GovernedAnalysisDatasetContract unsafe = new GovernedAnalysisDatasetContract(
            contract.datasetId(),
            contract.version(),
            contract.status(),
            contract.sourceDatasourceId(),
            contract.baseSql(),
            List.of(new GovernedAnalysisDatasetContract.Dimension("project_code;drop", "bad", "text", List.of(), null, List.of("EQ"))),
            contract.metrics(),
            contract.joins(),
            contract.policyRefs(),
            contract.classification(),
            contract.contractVersion(),
            contract.contractChecksum()
        );
        AnalysisQuerySpec spec = new AnalysisQuerySpec(
            "dts.analysis/v1",
            new AnalysisQuerySpec.DatasetRef(contract.datasetId(), 3, "r7", "checksum-7"),
            List.of(new AnalysisQuerySpec.DimensionSelection("project_code;drop", null)),
            List.of(),
            List.of(),
            List.of(),
            null,
            List.of(),
            100,
            new AnalysisQuerySpec.Visualization("table", Map.of())
        );

        assertThatThrownBy(() -> compiler.compile(spec, unsafe, 11L, List.of()))
            .isInstanceOf(AnalysisSpecValidationException.class)
            .hasMessageContaining("identifier");
    }

    @Test
    void compilesDialectAwareLimitClausesForOracleSqlServerAndXinchuangEngines() {
        GovernedAnalysisDatasetContract contract = contract();
        AnalysisQuerySpec orderedSpec = new AnalysisQuerySpec(
            "dts.analysis/v1",
            new AnalysisQuerySpec.DatasetRef(contract.datasetId(), 3, "r7", "checksum-7"),
            List.of(new AnalysisQuerySpec.DimensionSelection("project_code", null)),
            List.of(new AnalysisQuerySpec.MetricSelection("record_count", null)),
            List.of(),
            List.of(),
            null,
            List.of(new AnalysisQuerySpec.OrderSelection("record_count", "DESC")),
            50,
            new AnalysisQuerySpec.Visualization("table", Map.of())
        );
        AnalysisQuerySpec unorderedSpec = new AnalysisQuerySpec(
            "dts.analysis/v1",
            new AnalysisQuerySpec.DatasetRef(contract.datasetId(), 3, "r7", "checksum-7"),
            List.of(new AnalysisQuerySpec.DimensionSelection("project_code", null)),
            List.of(new AnalysisQuerySpec.MetricSelection("record_count", null)),
            List.of(),
            List.of(),
            null,
            List.of(),
            50,
            new AnalysisQuerySpec.Visualization("table", Map.of())
        );

        AnalyticsDatabaseRepository repo = mock(AnalyticsDatabaseRepository.class);
        AnalysisSqlCompiler repoCompiler = new AnalysisSqlCompiler(new AnalysisQuerySpecValidator(), repo);

        AnalyticsDatabase oracleDb = new AnalyticsDatabase();
        oracleDb.setEngine("oracle");
        when(repo.findById(21L)).thenReturn(Optional.of(oracleDb));
        assertThat(repoCompiler.compile(orderedSpec, contract, 21L, List.of()).sql())
            .endsWith("ORDER BY \"record_count\" DESC FETCH FIRST 51 ROWS ONLY")
            .doesNotContain("LIMIT ");

        AnalyticsDatabase sqlServerDb = new AnalyticsDatabase();
        sqlServerDb.setEngine("sqlserver");
        when(repo.findById(22L)).thenReturn(Optional.of(sqlServerDb));
        assertThat(repoCompiler.compile(orderedSpec, contract, 22L, List.of()).sql())
            .endsWith("ORDER BY \"record_count\" DESC OFFSET 0 ROWS FETCH NEXT 51 ROWS ONLY")
            .doesNotContain("LIMIT ");
        assertThat(repoCompiler.compile(unorderedSpec, contract, 22L, List.of()).sql())
            .startsWith("SELECT TOP (51) * FROM (SELECT ")
            .endsWith(") _dts_lim")
            .doesNotContain("LIMIT ");

        for (String engine : List.of("dm", "kingbase", "opengauss", "mysql", "postgres")) {
            assertThat(compiler.compile(orderedSpec, contract, 11L, List.of(), List.of(), engine).sql())
                .endsWith("LIMIT 51");
        }
    }

    private GovernedAnalysisDatasetContract contract() {
        return new GovernedAnalysisDatasetContract(
            UUID.randomUUID(),
            3,
            "PUBLISHED",
            UUID.randomUUID(),
            "select project_code from ads_project_health",
            List.of(new GovernedAnalysisDatasetContract.Dimension("project_code", "项目编码", "text", List.of(), null, List.of("EQ", "IN"))),
            List.of(new GovernedAnalysisDatasetContract.Metric("record_count", "记录数", "COUNT", null, "*")),
            List.of(),
            List.of("classification:snapshot-7"),
            "DATA_INTERNAL",
            "r7",
            "checksum-7"
        );
    }
}
