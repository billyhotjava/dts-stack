package com.yuzhi.dts.platform.service.modeling.imports.preview;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.Column;
import com.yuzhi.dts.platform.service.modeling.imports.contract.ModelPackageContract.SourceNode;
import com.yuzhi.dts.platform.service.modeling.imports.preview.ModelImportSourceColumnCheck.PlatformColumn;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelImportSourceColumnCheckTest {

    private static final UUID BUDGET = UUID.randomUUID();
    private static final UUID RISK = UUID.randomUUID();
    private static final UUID API_LANDED = UUID.randomUUID();

    private static SourceNode source(String id, String name, String... columns) {
        return new SourceNode(id, name, null, java.util.Arrays.stream(columns).map(column -> {
            String[] parts = column.split(":");
            return new Column(parts[0], null, parts.length > 1 ? parts[1] : null, null, null, List.of());
        }).toList());
    }

    private final Map<String, SourceNode> sources = Map.of(
        "source.pm.ods.budget", source("source.pm.ods.budget", "ods.budget", "id:bigint", "amount:numeric(18,2)", "legacy_code:varchar", "note"),
        "source.pm.ods.risk", source("source.pm.ods.risk", "ods.risk", "id", "legacy_code"),
        "source.pm.ods.api", source("source.pm.ods.api", "ods.api", "order_no")
    );
    private final Map<UUID, List<PlatformColumn>> platform = Map.of(
        BUDGET, List.of(new PlatformColumn("ID", "int8"), new PlatformColumn("amount", "decimal"), new PlatformColumn("note", "text")),
        RISK, List.of(new PlatformColumn("id", "bigint"), new PlatformColumn("legacy_code", "varchar(32)")),
        API_LANDED, List.of(new PlatformColumn("_dts_raw_record", "jsonb"), new PlatformColumn("_dts_import_time", "timestamp"))
    );

    @Test
    void blocksOnlyMissingColumnsTheModelSqlUsesAndNoOtherUpstreamProvides() {
        var findings = ModelImportSourceColumnCheck.check(
            Map.of("source.pm.ods.budget", BUDGET),
            sources,
            platform,
            List.of("select b.id, b.legacy_code -- note is gone\nfrom {{ source('ods','budget') }} b where b.amount > 0 and 'note' <> ''"),
            Set.of()
        );

        assertThat(findings).extracting(ModelImportSourceColumnCheck.Finding::code, ModelImportSourceColumnCheck.Finding::columns)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("MODEL_IMPORT_SOURCE_COLUMN_MISSING", List.of("legacy_code")));
        assertThat(findings.getFirst().blocking()).isTrue();
    }

    @Test
    void aColumnAnotherUpstreamStillProvidesIsNotBlamedOnTheSourceThatLostIt() {
        var findings = ModelImportSourceColumnCheck.check(
            Map.of("source.pm.ods.budget", BUDGET, "source.pm.ods.risk", RISK),
            sources,
            platform,
            List.of("select legacy_code from budget join risk using (id)"),
            Set.of()
        );

        assertThat(findings).isEmpty();
        assertThat(ModelImportSourceColumnCheck.check(Map.of("source.pm.ods.budget", BUDGET), sources, platform, List.of("select legacy_code"), Set.of("legacy_code")))
            .isEmpty();
    }

    @Test
    void skipsUncheckableTablesAndWarnsOnChangedTypes() {
        assertThat(ModelImportSourceColumnCheck.check(Map.of("source.pm.ods.api", API_LANDED), sources, platform, List.of("select order_no"), Set.of()))
            .isEmpty();
        assertThat(ModelImportSourceColumnCheck.check(Map.of("source.pm.ods.api", UUID.randomUUID()), sources, platform, List.of("select order_no"), Set.of()))
            .isEmpty();

        var changed = ModelImportSourceColumnCheck.check(
            Map.of("source.pm.ods.budget", BUDGET),
            Map.of("source.pm.ods.budget", source("source.pm.ods.budget", "ods.budget", "id:integer", "amount:numeric(18,2)", "note:varchar")),
            platform,
            List.of("select id"),
            Set.of()
        );
        assertThat(changed).extracting(ModelImportSourceColumnCheck.Finding::code, ModelImportSourceColumnCheck.Finding::blocking)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("MODEL_IMPORT_SOURCE_COLUMN_TYPE_CHANGED", false));
        assertThat(changed.getFirst().columns()).containsExactly("id（integer → bigint）");
    }

    @Test
    void rawJinjaSqlWithoutCompiledCodeStillBlocksAMissingSourceColumn() {
        var findings = ModelImportSourceColumnCheck.check(
            Map.of("source.pm.ods.budget", BUDGET),
            sources,
            platform,
            List.of("""
                {{ config(materialized='table') }}
                {# legacy mapping #}
                select b.id, b.legacy_code
                  from {{ source('ods','budget') }} b
                  join {{ ref('dim_org') }} o on o.id = b.id
                {% if is_incremental() %} where b.amount > {{ var('floor', 0) }} {% endif %}
                """),
            Set.of()
        );

        assertThat(findings).extracting(ModelImportSourceColumnCheck.Finding::columns).containsExactly(List.of("legacy_code"));
    }

    @Test
    void sqlThatCannotBeParsedFallsBackToTheConservativeIdentifierScan() {
        var findings = ModelImportSourceColumnCheck.check(
            Map.of("source.pm.ods.budget", BUDGET),
            sources,
            platform,
            List.of("select legacy_code from budget qualify ??? broken"),
            Set.of()
        );

        assertThat(findings).extracting(ModelImportSourceColumnCheck.Finding::columns).containsExactly(List.of("legacy_code"));
    }
}
