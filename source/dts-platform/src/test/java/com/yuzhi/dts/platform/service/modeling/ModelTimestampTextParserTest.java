package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelTimestampTextParserTest {
    static Map<String, Object> expression(String format) {
        return ModelTextCleaningCompilationTest.call("PARSE_TIMESTAMP", ModelTextCleaningCompilationTest.input(),
            ModelTextCleaningCompilationTest.literal(format));
    }

    @Test
    void advertisesTheSameExplicitFormatsThatTheCompilerAccepts() {
        assertThat(ModelImplementationExecutionPlanner.capabilities().fieldExpressionFunctions())
            .filteredOn(function -> function.code().equals("PARSE_TIMESTAMP")).singleElement()
            .satisfies(function -> assertThat(function.formatOptions()).containsExactly("LOCAL_ISO", "LOCAL_SLASH", "ISO_OFFSET"));
        for (String format : ModelTimestampTextParser.formats()) {
            assertThat(ModelDateTextParserTest.sql(expression(format))).contains("__dts_timestamp_input");
        }
    }

    @Test
    void rejectsUnknownFormatsAtTheExistingExpressionBoundary() {
        for (String format : List.of("", "AUTO", "UTC", "DD/MM/YYYY", "';drop table x;--")) {
            assertThatThrownBy(() -> ModelDateTextParserTest.sql(expression(format)))
                .hasMessageContaining("TIMESTAMP_FORMAT_UNSUPPORTED");
        }
    }

    @Test
    void compilationRejectsTimezoneLossAndDoesNotSilentlyApplyTheSessionTimezone() {
        var base = ModelDateTextParserTest.projection(expression("ISO_OFFSET"));
        for (String type : List.of("TIMESTAMP", "DATE", "BIGINT")) {
            var fields = base.typedFields().stream().map(field -> new ModelSpecCompilerProjection.CompilerField(
                field.name(), field.name().equals("row_id") ? type : field.dataType(), field.nullable())).toList();
            var changed = new ModelSpecCompilerProjection.ImplementationProjection(base.model(), base.tenantId(), base.modelChecksum(),
                base.implementationRevision(), base.implementationChecksum(), base.dbtUniqueId(), base.inputMode(), base.inputs(),
                base.fieldMappings(), base.settings(), base.materialization(), fields);
            assertThatThrownBy(() -> ModelingDbtCompiler.compile(changed)).hasMessageContaining("TIMESTAMP_TARGET_TYPE");
        }
    }

    @Test
    void validatesExplicitCastsEvenWhenTheDeclaredOutputIsText() {
        var base = ModelDateTextParserTest.projection(expression("ISO_OFFSET"));
        var settings = new HashMap<>(base.settings());
        settings.put("casts", Map.of("row_id", "timestamp"));
        var changed = new ModelSpecCompilerProjection.ImplementationProjection(base.model(), base.tenantId(), base.modelChecksum(),
            base.implementationRevision(), base.implementationChecksum(), base.dbtUniqueId(), base.inputMode(), base.inputs(),
            base.fieldMappings(), settings, base.materialization(), base.typedFields());
        assertThatThrownBy(() -> ModelingDbtCompiler.compile(changed)).hasMessageContaining("TIMESTAMP_TARGET_TYPE");
    }

    @Test
    void localAndOffsetFormatsRequireTheirCorrespondingPhysicalTypes() {
        assertThat(ModelTimestampTextParser.targetIssue(Map.of("time", expression("LOCAL_ISO")),
            Map.of("time", "timestamptz"), null, List.of())).isNotNull();
        assertThat(ModelTimestampTextParser.targetIssue(Map.of("time", expression("ISO_OFFSET")),
            Map.of("time", "timestamptz"), null, List.of())).isNull();
        assertThat(ModelTimestampTextParser.targetIssue(Map.of("time", expression("LOCAL_SLASH")),
            Map.of("time", "timestamp"), null, List.of())).isNull();
    }
}
