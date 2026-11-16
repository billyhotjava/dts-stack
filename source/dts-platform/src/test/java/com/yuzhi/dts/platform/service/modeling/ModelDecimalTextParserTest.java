package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelDecimalTextParserTest {
    static Object expression(String format) {
        return ModelTextCleaningCompilationTest.call("PARSE_DECIMAL", ModelTextCleaningCompilationTest.input(),
            ModelTextCleaningCompilationTest.literal(format));
    }
    static ModelSpecCompilerProjection.ImplementationProjection projection(Object expression,String type) {
        var base=ModelTextCleaningCompilationTest.projection(ModelTextCleaningCompilationTest.cleaning(expression));
        var fields=base.typedFields().stream().map(f -> new ModelSpecCompilerProjection.CompilerField(
            f.name(),f.name().equals("row_id")?type:f.dataType(),f.nullable())).toList();
        return new ModelSpecCompilerProjection.ImplementationProjection(base.model(),base.tenantId(),base.modelChecksum(),
            base.implementationRevision(),base.implementationChecksum(),base.dbtUniqueId(),base.inputMode(),base.inputs(),
            base.fieldMappings(),base.settings(),base.materialization(),fields);
    }
    static String sql(Object expression,String type) {
        return ModelingDbtCompiler.compile(projection(expression,type)).files().get("stg_payment.sql");
    }
    @Test void advertisesExplicitDecimalFormatsAndNoRawSqlParameters() {
        assertThat(ModelImplementationExecutionPlanner.capabilities().fieldExpressionFunctions())
            .filteredOn(f -> f.code().equals("PARSE_DECIMAL")).singleElement().satisfies(f -> {
                assertThat(f.argumentCount()).isEqualTo(2);
                assertThat(f.formatOptions()).containsExactly("PLAIN","COMMA_GROUPED");
            });
        assertThat(sql(expression("PLAIN"),"DECIMAL(18,2)")).isNotBlank();
        assertThat(sql(expression("COMMA_GROUPED"),"STRING")).isNotBlank();
    }
    @Test void rejectsUnknownFormatsMalformedArgumentsAndTemplates() {
        for(String format:List.of("","AUTO","1,23","{{ ref('x') }}","';drop table x;--")) {
            assertThatThrownBy(()->sql(expression(format),"STRING")).hasMessageContaining("FIELD_EXPRESSION");
        }
        assertThatThrownBy(()->sql(ModelTextCleaningCompilationTest.call("PARSE_DECIMAL",
            ModelTextCleaningCompilationTest.input()),"STRING")).hasMessageContaining("ARGUMENTS");
    }
    @Test void rejectsIntegerBooleanDateAndIncompatibleCastsBeforeCompilation() {
        for(String type:List.of("BIGINT","BOOLEAN","DATE","TIMESTAMP","JSONB")) {
            assertThatThrownBy(()->sql(expression("PLAIN"),type)).hasMessageContaining("DECIMAL_TARGET_TYPE");
        }
        var base=projection(expression("PLAIN"),"DECIMAL(18,2)");
        var settings=new HashMap<>(base.settings());settings.put("casts",Map.of("row_id","integer"));
        var changed=new ModelSpecCompilerProjection.ImplementationProjection(base.model(),base.tenantId(),base.modelChecksum(),
            base.implementationRevision(),base.implementationChecksum(),base.dbtUniqueId(),base.inputMode(),base.inputs(),
            base.fieldMappings(),settings,base.materialization(),base.typedFields());
        assertThatThrownBy(()->ModelingDbtCompiler.compile(changed)).hasMessageContaining("DECIMAL_TARGET_TYPE");
    }
    @Test void rejectsIncompatibleTypesWhenSavingAnImplementation() {
        var owner=mock(ModelSpecContract.ModelSpecView.class);
        var field=mock(ModelSpecContract.ModelField.class);
        when(field.name()).thenReturn("row_id");when(field.dataType()).thenReturn("BIGINT");
        when(owner.fields()).thenReturn(List.of(field));
        var settings=Map.<String,Object>of("targetPhysicalName","amount_model","loadStrategy","FULL",
            "fieldExpressions",ModelTextCleaningCompilationTest.cleaning(expression("PLAIN")));
        var command=new ModelLifecycleContract.SaveImplementationCommand(ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(UUID.randomUUID(),"v1")),List.of(),settings,
            ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,"table","amount-type");
        assertThat(ModelImplementationExecutionPlanner.plan(owner,command,"model.dts.amount_model").code())
            .contains("DECIMAL_TARGET_TYPE");
    }
    @Test void boundsEightNestedParsersAndRetainsOneQualifiedInputReference() {
        Object node=ModelTextCleaningCompilationTest.input();
        for(int i=0;i<8;i++)node=ModelTextCleaningCompilationTest.call("PARSE_DECIMAL",node,
            ModelTextCleaningCompilationTest.literal("COMMA_GROUPED"));
        String sql=sql(node,"STRING");
        assertThat(sql.length()).isLessThan(32000);
        assertThat(sql.split("src_0\\.row_id",-1)).hasSize(2);
        Object tooDeep=ModelTextCleaningCompilationTest.call("PARSE_DECIMAL",node,ModelTextCleaningCompilationTest.literal("PLAIN"));
        assertThatThrownBy(()->sql(tooDeep,"STRING")).hasMessageContaining("BUDGET");
    }
    @Test void retainsLogicalSourceKeyForAnExplicitDecimalCast() {
        var base=projection(expression("COMMA_GROUPED"),"NUMERIC(18,2)");
        var mappings=base.fieldMappings().stream().map(m->m.targetField().equals("row_id")
            ?new ModelLifecycleContract.FieldMapping("value","row_id"):m).toList();
        var settings=new HashMap<>(base.settings());settings.put("casts",Map.of("value","decimal"));
        var changed=new ModelSpecCompilerProjection.ImplementationProjection(base.model(),base.tenantId(),base.modelChecksum(),
            base.implementationRevision(),base.implementationChecksum(),base.dbtUniqueId(),base.inputMode(),base.inputs(),
            mappings,settings,base.materialization(),base.typedFields());
        assertThat(ModelingDbtCompiler.compile(changed).files().get("stg_payment.sql"))
            .contains("cast(src_0.value as text)").contains("as numeric) as row_id");
    }
}
