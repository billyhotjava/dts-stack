package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NestedDbtMetadataValidationTest {
    @Test
    void preservesNestedBusinessMetadataAndMoreThanThirtyTwoFieldRoles() {
        String roles = IntStream.range(0, 44).mapToObj(i -> "'field_" + i + "':'ATTRIBUTE'").collect(Collectors.joining(","));
        String meta = "{'dts':{'modelType':'SOURCE','layer':'ODS','grain':{'statement':'one source record','keys':['id']}," +
            "'fieldRoles':{" + roles + "},'technicalOnly':False}}";
        String sql = sql(meta);

        assertThat(SourceOnlyJinjaGuard.inspect(sql).dynamic()).isFalse();
        assertThat(new AdvancedDbtDraftStaticValidator().validate(files(sql)).nodes()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{'dts':{'grain':{'statement':env_var('SECRET')}}}",
        "{'dts':{'technicalOnly':False or run_query('select 1')}}",
        "{'dts':{'fieldRoles':{'id':'KEY','id':'ATTRIBUTE'}}}",
        "{'dts':{'keys':[env_var('KEY')]}}"
    })
    void rejectsDynamicExpressionsAndDuplicateKeysAtEveryDepth(String meta) {
        assertRejected(meta);
    }

    @Test
    void boundsNestedDepthAndRoleCount() {
        assertRejected("{'nested':".repeat(9) + "'value'" + "}".repeat(9));
        String roles = IntStream.range(0, 1001).mapToObj(i -> "'field_" + i + "':'ATTRIBUTE'").collect(Collectors.joining(","));
        assertRejected("{'dts':{'fieldRoles':{" + roles + "}}}");
    }

    @Test
    void rejectsUnclosedMetadataInsteadOfTruncatingTheExpression() {
        assertRejected("{'dts':{'fieldRoles':{'id':'KEY'}}");
    }

    private static void assertRejected(String meta) {
        String sql = sql(meta);
        assertThat(SourceOnlyJinjaGuard.inspect(sql).dynamic()).isTrue();
        assertThatThrownBy(() -> new AdvancedDbtDraftStaticValidator().validate(files(sql)))
            .isInstanceOf(AdvancedDbtDraftStaticValidator.StaticValidationException.class);
    }

    private static String sql(String meta) {
        return "{{ config(materialized='table',meta=" + meta + ") }}\nselect 1 as id\n";
    }

    private static Map<String, String> files(String sql) {
        return Map.of("dbt_project.yml", "name: nested_metadata\nversion: '1.0'\nmodel-paths: [models]\n", "models/source.sql", sql);
    }
}
