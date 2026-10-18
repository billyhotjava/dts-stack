package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceNode;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelImportSourceColumnCheck.PlatformColumn;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelImportSourceColumnCheckRegressionTest {
    private static final UUID BUDGET = UUID.randomUUID();
    private static final UUID RISK = UUID.randomUUID();
    private static final String BUDGET_SOURCE = "source.pm.ods.budget";
    private static final String RISK_SOURCE = "source.pm.ods.risk";
    private final Map<String, SourceNode> sources = Map.of(
        BUDGET_SOURCE, source(BUDGET_SOURCE, "ods.budget", "id", "legacy_code"),
        RISK_SOURCE, source(RISK_SOURCE, "ods.risk", "id", "legacy_code")
    );
    private final Map<UUID, List<PlatformColumn>> platform = Map.of(
        BUDGET, List.of(new PlatformColumn("id", "bigint")),
        RISK, List.of(new PlatformColumn("id", "bigint"), new PlatformColumn("legacy_code", "text"))
    );

    @Test
    void outputAliasDoesNotReadTheMissingSourceColumn() {
        assertThat(check(Map.of(BUDGET_SOURCE, BUDGET), "select b.id as legacy_code from ods.budget b")).isEmpty();
    }

    @Test
    void anotherSourceCannotHideAQualifiedReferenceToTheMissingColumn() {
        var findings = check(Map.of(BUDGET_SOURCE, BUDGET, RISK_SOURCE, RISK),
            "select b.legacy_code from ods.budget b join ods.risk r on b.id = r.id");
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().columns()).containsExactly("legacy_code");
        assertThat(findings.getFirst().blocking()).isTrue();
    }

    @Test
    void qualifiedReferenceToTheOtherSourceDoesNotBlockThisSource() {
        assertThat(check(Map.of(BUDGET_SOURCE, BUDGET, RISK_SOURCE, RISK),
            "select r.legacy_code from ods.budget b join ods.risk r on b.id = r.id")).isEmpty();
    }

    @Test
    void aCteOutputAliasIsNotAReferenceToTheBaseSource() {
        assertThat(check(Map.of(BUDGET_SOURCE, BUDGET),
            "with q as (select b.id as legacy_code from ods.budget b) select q.legacy_code from q")).isEmpty();
    }

    private List<ModelImportSourceColumnCheck.Finding> check(Map<String, UUID> tables, String sql) {
        return ModelImportSourceColumnCheck.check(tables, sources, platform, List.of(sql), Set.of());
    }

    private static SourceNode source(String id, String name, String... columns) {
        return new SourceNode(id, name, null, Arrays.stream(columns)
            .map(column -> new Column(column, null, null, null, null, List.of())).toList());
    }
    @Test
    void orderByMayReadAnOutputAliasWithoutReadingTheMissingInputColumn() {
        assertThat(check(Map.of(BUDGET_SOURCE, BUDGET),
            "select b.id as legacy_code from ods.budget b order by legacy_code")).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
        "select b.id from ods.budget b order by b.legacy_code",
        "select b.id from ods.budget b where b.legacy_code is not null",
        "select count(*) from ods.budget b having max(b.legacy_code) is not null",
        "select b.id from ods.budget b join ods.risk r on b.legacy_code = r.legacy_code",
        "select count(*) from ods.budget b group by b.legacy_code"
    })
    void qualifiedMissingColumnsAreCheckedInEveryReadClause(String sql) {
        var findings = check(Map.of(BUDGET_SOURCE, BUDGET, RISK_SOURCE, RISK), sql);
        assertThat(findings).hasSize(1);
        assertThat(findings.getFirst().columns()).containsExactly("legacy_code");
    }

    @Test
    void groupByMayReadAnOutputAliasWithoutReadingTheMissingInputColumn() {
        assertThat(check(Map.of(BUDGET_SOURCE, BUDGET),
            "select b.id as legacy_code from ods.budget b group by legacy_code")).isEmpty();
    }

}
