package com.yuzhi.dts.platform.service.modeling.imports.converter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OdsStructureDraftColumnValidationTest {
    @Test
    void acceptsTheRegisteredIdentityAndDefaultLiterals() {
        String columns = "[{'name':'id','data_type':'bigint','nullable':False,'identity':True}," +
            "{'name':'loaded_at','data_type':'timestamp','nullable':True,'default':'CURRENT_TIMESTAMP'}," +
            "{'name':'origin','data_type':'text','nullable':True,'default':'EXCEL_SOURCE'}]";
        String sql = "{{ config(materialized='dts_schema_only',dts_columns=" + columns + ",dts_primary_keys=['id']) }}";

        assertThat(SourceOnlyJinjaGuard.inspect(sql).dynamic()).isFalse();
        assertThat(SourceOnlyJinjaGuard.inspect(sql).materialization()).isEqualTo("dts_schema_only");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "'identity':env_var('IDENTITY')", "'identity':'True'", "'identity':False",
        "'default':'now()'", "'default':'CURRENT_TIMESTAMP;drop table protected_model'",
        "'default':env_var('DEFAULT')", "'identity':True,'default':'CURRENT_TIMESTAMP'",
        "'identity':True,'identity':True", "'unexpected':'CURRENT_TIMESTAMP'"
    })
    void rejectsExpressionsUnknownDefaultsAndConflictingColumnOptions(String option) {
        String sql = "{{ config(materialized='dts_schema_only',dts_columns=[" +
            "{'name':'id','data_type':'bigint','nullable':False," + option + "}],dts_primary_keys=['id']) }}";

        assertThat(SourceOnlyJinjaGuard.inspect(sql).dynamic()).isTrue();
        assertThatThrownBy(() -> new AdvancedDbtDraftStaticValidator().validate(Map.of("models/ods/protected_model.sql", sql)))
            .isInstanceOf(AdvancedDbtDraftStaticValidator.StaticValidationException.class);
    }
}
