package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ModelFieldPhysicalTypeContractNativePostgresTest {

    @ParameterizedTest
    @CsvSource({"int8,bigint,integer", "INT8,BIGINT,integer", "int4,integer,bigint", "' int4 ',int,bigint"})
    void catalogIntegerAliasesMatchOnlyTheSamePhysicalWidth(String catalogType, String declaredType, String otherWidth) {
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch(declaredType, catalogType)).isTrue();
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch(catalogType, declaredType)).isTrue();
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch(otherWidth, catalogType)).isFalse();
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch(declaredType, catalogType + "[]")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "character varying,varchar",
        "character varying(500),varchar(500)",
        "CHARACTER VARYING(200),varchar(200)",
        "' character   varying ( 64 ) ',varchar(64)",
        "character varying(128),varchar(128)"
    })
    void acceptsNativeVarcharAliasWithoutChangingPhysicalMapping(String nativeType, String logicalType) {
        var canonical = ModelFieldPhysicalTypeContract.requireSupported(logicalType);
        assertThat(ModelFieldPhysicalTypeContract.requireSupported(nativeType)).isEqualTo(canonical);
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch(logicalType, nativeType)).isTrue();
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch(nativeType, logicalType)).isTrue();
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch("integer", nativeType)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "character varying(0)",
        "character varying(10485761)",
        "character varying(999999999999999999999)",
        "character varying(-1)",
        "character varying(500",
        "character varying(500)[]",
        "character varyingx(500)",
        "character varying(500); drop table records"
    })
    void rejectsMalformedNativeVarcharAliases(String type) {
        assertThatThrownBy(() -> ModelFieldPhysicalTypeContract.requireSupported(type))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch(type, "varchar(500)")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
        "decimal,'numeric(22,6)',true",
        "numeric,'numeric(18,2)',true",
        "numeric,numeric,true",
        "'numeric(18,2)','numeric(22,6)',false",
        "numeric,text,false",
        "text,'numeric(18,2)',false",
        "numeric,'numeric(18,2)[]',false"
    })
    void sqlBuiltColumnsAcceptAnyPrecisionOnlyWhenTheDeclarationHasNone(String declared, String actual, boolean matches) {
        assertThat(ModelFieldPhysicalTypeContract.sqlDefinedTypeMatches(declared, actual)).isEqualTo(matches);
        assertThat(ModelFieldPhysicalTypeContract.postgresTypesMatch(declared, actual)).isEqualTo(declared.equals(actual));
    }
}
