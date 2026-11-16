package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelDateTextParserTest {
    static Map<String,Object> expression(String format) {
        return ModelTextCleaningCompilationTest.call("PARSE_DATE", ModelTextCleaningCompilationTest.input(),
            ModelTextCleaningCompilationTest.literal(format));
    }
    static ModelSpecCompilerProjection.ImplementationProjection projection(Object expression) {
        return ModelTextCleaningCompilationTest.projection(ModelTextCleaningCompilationTest.cleaning(expression));
    }
    static String sql(Object expression) {
        return ModelingDbtCompiler.compile(projection(expression)).files().get("stg_payment.sql");
    }
    @Test
    void advertisesDateParsingAndAcceptsOnlyExplicitYmdFormats() {
        assertThat(ModelImplementationExecutionPlanner.capabilities().fieldExpressionFunctions())
            .filteredOn(f -> f.code().equals("PARSE_DATE")).singleElement()
            .satisfies(f -> {
                assertThat(f.argumentCount()).isEqualTo(2);
                assertThat(f.formatOptions()).containsExactly("AUTO_YMD", "YYYY-MM-DD", "YYYY/MM/DD", "YYYYMMDD");
            });
        for (String format : List.of("AUTO_YMD","YYYY-MM-DD","YYYY/MM/DD","YYYYMMDD")) {
            assertThat(sql(expression(format))).isNotBlank();
        }
    }
    @Test
    void rejectsMalformedOrTemplateFormatsBeforeFreezingTheCommand() {
        for(String format:List.of("DD/MM/YYYY","", "yyyy-mm-dd", "';drop table x;--", "{{ ref('x') }}")) {
            assertThatThrownBy(()->sql(expression(format))).hasMessageContaining("FIELD_EXPRESSION");
        }
        for(Object invalid:List.of(
            ModelTextCleaningCompilationTest.call("PARSE_DATE", ModelTextCleaningCompilationTest.input()),
            ModelTextCleaningCompilationTest.call("PARSE_DATE", ModelTextCleaningCompilationTest.input(), Map.of("kind","LITERAL","value",1)),
            ModelTextCleaningCompilationTest.call("PARSE_DATE", ModelTextCleaningCompilationTest.input(),
                ModelTextCleaningCompilationTest.literal("AUTO_YMD"),ModelTextCleaningCompilationTest.literal("extra")))) {
            assertThatThrownBy(()->sql(invalid)).hasMessageContaining("FIELD_EXPRESSION");
        }
    }
    @Test
    void composedScalarParsingKeepsSqlGrowthLinearAndTheSourceReferenceUnambiguous() {
        Object node=ModelTextCleaningCompilationTest.input();
        for(int i=0;i<8;i++) node=ModelTextCleaningCompilationTest.call("PARSE_DATE",node,
            ModelTextCleaningCompilationTest.literal("AUTO_YMD"));
        String sql=sql(node);
        assertThat(sql.length()).isLessThan(32000);
        assertThat(sql.split("src_0\\.row_id",-1)).hasSize(2);
        Object overDepth=ModelTextCleaningCompilationTest.call("PARSE_DATE",node,ModelTextCleaningCompilationTest.literal("AUTO_YMD"));
        assertThatThrownBy(()->sql(overDepth)).hasMessageContaining("BUDGET");
    }
    @Test
    void rejectsAConfiguredNumericCastAtTheCompilerBoundary() {
        var base=projection(expression("AUTO_YMD"));
        var settings=new HashMap<>(base.settings());settings.put("casts",Map.of("row_id","integer"));
        var changed=new ModelSpecCompilerProjection.ImplementationProjection(base.model(),base.tenantId(),base.modelChecksum(),
            base.implementationRevision(),base.implementationChecksum(),base.dbtUniqueId(),base.inputMode(),base.inputs(),
            base.fieldMappings(),settings,base.materialization(),base.typedFields());
        assertThatThrownBy(()->ModelingDbtCompiler.compile(changed)).hasMessageContaining("DATE_TARGET_TYPE");
    }
    @Test
    void rejectsIncompatibleDeclaredTypesBeforeSqlAndBeforeSavingAnImplementation() {
        var base=projection(expression("AUTO_YMD"));
        var fields=base.typedFields().stream().map(f -> new ModelSpecCompilerProjection.CompilerField(
            f.name(),f.name().equals("row_id")?"BIGINT":f.dataType(),f.nullable())).toList();
        var changed=new ModelSpecCompilerProjection.ImplementationProjection(base.model(),base.tenantId(),base.modelChecksum(),
            base.implementationRevision(),base.implementationChecksum(),base.dbtUniqueId(),base.inputMode(),base.inputs(),
            base.fieldMappings(),base.settings(),base.materialization(),fields);
        assertThatThrownBy(()->ModelingDbtCompiler.compile(changed)).hasMessageContaining("DATE_TARGET_TYPE");
        var owner=mock(ModelSpecContract.ModelSpecView.class);
        var field=mock(ModelSpecContract.ModelField.class);
        when(field.name()).thenReturn("row_id");when(field.dataType()).thenReturn("BIGINT");
        when(owner.fields()).thenReturn(List.of(field));
        var settings=new HashMap<String,Object>();
        settings.put("targetPhysicalName","date_model");settings.put("loadStrategy","FULL");
        settings.put("fieldExpressions",ModelTextCleaningCompilationTest.cleaning(expression("AUTO_YMD")));
        var command=new ModelLifecycleContract.SaveImplementationCommand(ModelLifecycleContract.InputMode.PHYSICAL_ASSET,
            List.of(new ModelLifecycleContract.PhysicalAssetInput(UUID.randomUUID(),"v1")),List.of(),settings,
            ModelSpecContract.ImplementationMode.DESIGNER_GENERATED,"table","date-parse-type");
        assertThat(ModelImplementationExecutionPlanner.plan(owner,command,"model.dts.date_model").code())
            .contains("DATE_TARGET_TYPE");
    }
    @Test
    void legacyTextCleaningSqlRemainsIdentical() {
        String sql=sql(ModelTextCleaningCompilationTest.call("COALESCE",
            ModelTextCleaningCompilationTest.call("TRIM",ModelTextCleaningCompilationTest.input()),
            ModelTextCleaningCompilationTest.literal("原值")));
        assertThat(sql).contains("coalesce(trim(cast(src_0.row_id as text)), E'原值') as row_id");
    }
    @Test
    void keepsTheLogicalSourceCastKeyWhenQualifyingAScalarParserInput() {
        var base=projection(expression("AUTO_YMD"));
        var mappings=base.fieldMappings().stream().map(mapping -> mapping.targetField().equals("row_id")
            ? new ModelLifecycleContract.FieldMapping("value","row_id") : mapping).toList();
        var settings=new HashMap<>(base.settings());settings.put("casts",Map.of("value","date"));
        var changed=new ModelSpecCompilerProjection.ImplementationProjection(base.model(),base.tenantId(),base.modelChecksum(),
            base.implementationRevision(),base.implementationChecksum(),base.dbtUniqueId(),base.inputMode(),base.inputs(),
            mappings,settings,base.materialization(),base.typedFields());
        String sql=ModelingDbtCompiler.compile(changed).files().get("stg_payment.sql");
        assertThat(sql).contains("cast(src_0.value as text)").contains("as date) as row_id");
    }

}
