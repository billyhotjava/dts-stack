package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelDeduplicationCompilationTest {
    static Map<String, Object> rule() {
        return Map.of("orderBy", List.of(Map.of("field", "batch_time", "direction", "DESC", "nulls", "LAST")),
            "tieBreakers", List.of("row_id"));
    }
    static ModelSpecCompilerProjection.ImplementationProjection projection(Map<String, Object> rule) {
        var columns = List.of("record_id", "amount", "batch_time", "row_id");
        var model = new ModelingCompilerContract.CompilerModel("payment", ModelingCompilerContract.Layer.DWD,
            ModelingCompilerContract.ModelType.FACT, ModelingCompilerContract.ImplementationMode.DESIGNER_GENERATED,
            "payment", new ModelingCompilerContract.Grain("one payment", List.of("record_id")), List.of(),
            List.of(new ModelingCompilerContract.SourceRef("DBT_MODEL", "stg_payment", ModelingCompilerContract.Layer.STG)),
            List.of("record_id"), columns, 1);
        return new ModelSpecCompilerProjection.ImplementationProjection(model, "tenant", "a".repeat(64), 1,
            "b".repeat(64), "model.dts.payment", ModelLifecycleContract.InputMode.UPSTREAM_MODEL, List.of(),
            columns.stream().map(c -> new ModelLifecycleContract.FieldMapping("src_0." + c, c)).toList(),
            Map.of("targetPhysicalName", "payment", "loadStrategy", "FULL", "deduplicateBy", List.of("record_id"), "deduplication", rule),
            "table", columns.stream().map(c -> new ModelSpecCompilerProjection.CompilerField(c,
                "amount".equals(c) ? "decimal(18,2)" : "batch_time".equals(c) ? "timestamp" : "varchar(64)",
                true)).toList());
    }
    @Test void compilesBusinessPriorityAndStableTieBreakerIntoTheExistingStagingModel() {
        String sql = ModelingDbtCompiler.compile(projection(rule())).files().get("stg_payment.sql");
        assertThat(sql).contains("partition by record_id order by batch_time desc nulls last, row_id asc nulls last");
        assertThat(sql).contains("where __dts_row_number = 1");
    }
    @Test void rejectsUnknownTargetFieldsInsteadOfIgnoringTheOrdering() {
        assertThatThrownBy(() -> ModelingDbtCompiler.compile(projection(Map.of("orderBy",
            List.of(Map.of("field", "missing", "direction", "DESC", "nulls", "LAST")), "tieBreakers", List.of("row_id")))))
            .hasMessageContaining("DEDUPLICATION_FIELD_UNKNOWN");
    }
    @Test void rejectsMissingTieBreakerAndSqlFragments() {
        for (Map<String, Object> bad : List.of(
            Map.<String, Object>of("orderBy", List.of(Map.of("field", "batch_time", "direction", "DESC", "nulls", "LAST")), "tieBreakers", List.of()),
            Map.<String, Object>of("orderBy", List.of(Map.of("field", "batch_time; drop table x", "direction", "DESC", "nulls", "LAST")), "tieBreakers", List.of("row_id")),
            Map.<String, Object>of("orderBy", List.of(Map.of("field", "batch_time", "direction", "WRONG", "nulls", "LAST")), "tieBreakers", List.of("row_id")))) {
            assertThatThrownBy(() -> ModelingDbtCompiler.compile(projection(bad))).hasMessageContaining("DEDUPLICATION");
        }
    }
    @Test void acceptsAndFreezesTheSameRuleThroughTheExistingSaveCommandAndCapabilities() {
        var command = new ModelLifecycleContract.SaveImplementationCommand(ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(java.util.UUID.randomUUID(), "v1")),
            List.of(new ModelLifecycleContract.FieldMapping("src_0.record_id", "record_id")),
            Map.of("deduplicateBy", List.of("record_id"), "deduplication", rule()),
            ModelSpecContract.ImplementationMode.DESIGNER_GENERATED, "table", "ordered-dedup");
        assertThat(command.settings().get("deduplication")).isEqualTo(rule());
        assertThat(ModelImplementationExecutionPlanner.capabilities().settingKeys()).contains("deduplication");
        assertThatThrownBy(() -> command.settings().put("casts", Map.of())).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void rejectsASecondRuleConfigurationWithoutDeduplicationKeysAtTheSaveBoundary() {
        assertThatThrownBy(() -> new ModelLifecycleContract.SaveImplementationCommand(ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(java.util.UUID.randomUUID(), "v1")), List.of(),
            Map.of("deduplication", rule()), ModelSpecContract.ImplementationMode.DESIGNER_GENERATED, "table", "invalid-rule"))
            .hasMessageContaining("DEDUPLICATION_KEYS_REQUIRED");
    }

}
