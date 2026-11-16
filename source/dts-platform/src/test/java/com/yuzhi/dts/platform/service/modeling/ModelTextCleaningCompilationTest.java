package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelTextCleaningCompilationTest {
    static Map<String, Object> input() { return Map.of("kind", "INPUT"); }
    static Map<String, Object> literal(String text) { return Map.of("kind", "LITERAL", "value", text); }
    static Map<String, Object> call(String function, Object... arguments) {
        return Map.of("kind", "CALL", "function", function, "arguments", List.of(arguments));
    }
    static Map<String, Object> cleaning(Object expression) {
        return Map.of("version", 1, "fields", List.of(Map.of("targetField", "row_id", "expression", expression)));
    }
    static ModelSpecCompilerProjection.ImplementationProjection projection(Object cleaning) {
        var base = ModelDeduplicationCompilationTest.projection(ModelDeduplicationCompilationTest.rule());
        var settings = new java.util.HashMap<>(base.settings());
        settings.put("fieldExpressions", cleaning);
        return new ModelSpecCompilerProjection.ImplementationProjection(base.model(), base.tenantId(), base.modelChecksum(),
            base.implementationRevision(), base.implementationChecksum(), base.dbtUniqueId(), base.inputMode(), base.inputs(),
            base.fieldMappings(), settings, base.materialization(), base.typedFields());
    }
    @Test void composesTextCleaningBeforeExistingCastAndDeduplication() {
        String sql = ModelingDbtCompiler.compile(projection(cleaning(call("COALESCE", call("EMPTY_TO_NULL", call("TRIM", input())), literal("0000")))))
            .files().get("stg_payment.sql");
        assertThat(sql).contains("coalesce(nullif(trim(cast(src_0.row_id as text)), ''), E'0000') as row_id");
        assertThat(sql).contains("order by batch_time desc nulls last, row_id asc nulls last");
    }
    @Test void rejectsUnknownFunctionsArgumentsAndUnboundedTrees() {
        for (Object invalid : List.of(call("SQL", input()), call("TRIM", input(), input()), call("UPPER", literal("x")),
            Map.of("kind", "INPUT", "sql", "drop table x"))) {
            assertThatThrownBy(() -> ModelingDbtCompiler.compile(projection(cleaning(invalid)))).hasMessageContaining("FIELD_EXPRESSION");
        }
        Object tree = input();
        for (int i = 0; i < 9; i++) tree = call("TRIM", tree);
        Object tooDeep = tree;
        assertThatThrownBy(() -> ModelingDbtCompiler.compile(projection(cleaning(tooDeep)))).hasMessageContaining("BUDGET");
    }
    @Test void quotesSqlLiteralAndRejectsTemplateEvaluation() {
        String sql = ModelingDbtCompiler.compile(projection(cleaning(call("COALESCE", input(), literal("O'Reilly\\x")))))
            .files().get("stg_payment.sql");
        assertThat(sql).contains("E'O''Reilly\\\\x'");
        for (String template : List.of("{{ ref('x') }}", "{% macro x() %}", "{# comment #}", "x\u0000")) {
            assertThatThrownBy(() -> ModelingDbtCompiler.compile(projection(cleaning(call("COALESCE", input(), literal(template))))))
                .hasMessageContaining("LITERAL");
        }
    }
    @Test void rejectsUnknownTargetAndAggregationInsteadOfDroppingTheRule() {
        assertThatThrownBy(() -> ModelingDbtCompiler.compile(projection(Map.of("version", 1,
            "fields", List.of(Map.of("targetField", "missing", "expression", call("TRIM", input())))))))
            .hasMessageContaining("TARGET_UNKNOWN");
        var settings = Map.<String, Object>of("fieldExpressions", cleaning(call("TRIM", input())), "aggregations", List.of());
        assertThatThrownBy(() -> ModelFieldExpressionSupport.validate(settings)).hasMessageContaining("AGGREGATION");
    }
    @Test void advertisesOnlyFunctionsTheCompilerAcceptsAndFreezesOnSave() {
        var command = new ModelLifecycleContract.SaveImplementationCommand(ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(java.util.UUID.randomUUID(), "v1")), List.of(),
            Map.of("fieldExpressions", cleaning(call("LOWER", input()))), ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,
            "table", "text-cleaning");
        assertThat(command.settings()).containsKey("fieldExpressions");
        assertThat(ModelImplementationExecutionPlanner.capabilities().fieldExpressionFunctions())
            .extracting(ModelFieldExpressionSupport.FunctionDefinition::code)
            .containsExactly("TRIM", "EMPTY_TO_NULL", "UPPER", "LOWER", "COALESCE", "PARSE_DATE", "PARSE_DECIMAL", "PARSE_TIMESTAMP", "MAP_REFERENCE_CODE");
    }
    @Test void rejectsMissingDeduplicationAndCleaningTargetsAtThePlannerBoundary() {
        var owner = mock(ModelSpecContract.ModelSpecView.class);
        var field = mock(ModelSpecContract.ModelField.class);
        when(field.name()).thenReturn("record_id");
        when(owner.fields()).thenReturn(List.of(field));
        var command = new ModelLifecycleContract.SaveImplementationCommand(ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(java.util.UUID.randomUUID(), "v1")), List.of(),
            Map.of("targetPhysicalName", "payment", "loadStrategy", "FULL", "deduplicateBy", List.of("record_id"),
                "deduplication", ModelDeduplicationCompilationTest.rule()), ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,
            "table", "unknown-target");
        assertThat(ModelImplementationExecutionPlanner.plan(owner, command, "model.dts.payment").code())
            .isEqualTo("IMPLEMENTATION_DEDUPLICATION_FIELD_UNKNOWN");
    }
    @Test void preservesExplicitMappingAndCastAndKeepsFiltersOnRawValues() {
        var base = projection(cleaning(call("LOWER", call("UPPER", input()))));
        var settings = new java.util.HashMap<>(base.settings());
        settings.put("casts", Map.of("row_id", "string"));
        settings.put("filters", List.of(Map.of("field", "row_id", "operator", "EQ", "valueType", "STRING", "value", " original ")));
        var changed = new ModelSpecCompilerProjection.ImplementationProjection(base.model(), base.tenantId(), base.modelChecksum(),
            base.implementationRevision(), base.implementationChecksum(), base.dbtUniqueId(), base.inputMode(), base.inputs(),
            base.fieldMappings(), settings, base.materialization(), base.typedFields());
        String sql = ModelingDbtCompiler.compile(changed).files().get("stg_payment.sql");
        assertThat(sql).contains("cast(lower(upper(cast(src_0.row_id as text))) as text) as row_id");
        assertThat(sql).contains("where src_0.row_id = ' original '");
    }
    @Test void boundsAndValidatesExpressionsBeforeFreezingTheSaveCommand() {
        Object tree = input();
        for (int i = 0; i < 2000; i++) tree = call("TRIM", tree);
        Object tooDeep = tree;
        assertThatThrownBy(() -> new ModelLifecycleContract.SaveImplementationCommand(ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(java.util.UUID.randomUUID(), "v1")), List.of(),
            Map.of("fieldExpressions", cleaning(tooDeep)), ModelSpecContract.ImplementationMode.DESIGNER_GENERATED, "table", "bounded"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("BUDGET");
        for (Object invalid : List.of(Map.of("version", 2, "fields", List.of()), Map.of("version", 1, "fields", java.util.Collections.nCopies(201, Map.of())),
            cleaning(call("COALESCE", input(), literal("x".repeat(1025)))))) {
            assertThatThrownBy(() -> ModelingDbtCompiler.compile(projection(invalid))).hasMessageContaining("FIELD_EXPRESSION");
        }
    }
    @Test void serializesTheFunctionCatalogueAsPublicCapabilityMetadata() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(ModelImplementationExecutionPlanner.capabilities());
        assertThat(json.get("fieldExpressionFunctions").size()).isEqualTo(9);
        assertThat(json.get("fieldExpressionFunctions").get(0).get("code").asText()).isEqualTo("TRIM");
    }

    @Test void rejectsUnknownCleaningTargetsBeforeSaveAndRejectsGeneratedInputsBeforeSqlRendering() {
        var owner = mock(ModelSpecContract.ModelSpecView.class);
        var field = mock(ModelSpecContract.ModelField.class);
        when(field.name()).thenReturn("record_id");
        when(owner.fields()).thenReturn(List.of(field));
        var settings = Map.<String, Object>of("targetPhysicalName", "payment", "loadStrategy", "FULL", "fieldExpressions", cleaning(call("TRIM", input())));
        var command = new ModelLifecycleContract.SaveImplementationCommand(ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(java.util.UUID.randomUUID(), "v1")), List.of(), settings,
            ModelSpecContract.ImplementationMode.DESIGNER_GENERATED, "table", "unknown-cleaning-target");
        assertThat(ModelImplementationExecutionPlanner.plan(owner, command, "model.dts.payment").code())
            .isEqualTo("IMPLEMENTATION_FIELD_EXPRESSION_TARGET_UNKNOWN");
        var base = projection(cleaning(call("TRIM", input())));
        var generated = new ModelSpecCompilerProjection.ImplementationProjection(base.model(), base.tenantId(), base.modelChecksum(),
            base.implementationRevision(), base.implementationChecksum(), base.dbtUniqueId(), ModelLifecycleContract.InputMode.GENERATED,
            List.of(new ModelLifecycleContract.GeneratedInput("DATE_DIMENSION", Map.of())), base.fieldMappings(), base.settings(), base.materialization(), base.typedFields());
        assertThatThrownBy(() -> ModelingDbtCompiler.compile(generated)).hasMessageContaining("FIELD_EXPRESSION_GENERATED_UNSUPPORTED");
    }

}
