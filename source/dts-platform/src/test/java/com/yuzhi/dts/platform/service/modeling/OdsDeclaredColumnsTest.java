package com.yuzhi.dts.platform.service.modeling;

import static org.assertj.core.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OdsDeclaredColumnsTest {
    @Test
    void readsTheDeclarationOfAnImportedOdsModel() {
        var columns = OdsDeclaredColumns.fromModelSql("""
            {{ config(materialized='dts_schema_only', alias='ods_x', dts_ods_landing=True,
                dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True},
                  {"name": "it's", 'data_type': 'varchar(500)', 'nullable': True, 'default': None},
                  {'name': 'source', 'data_type': 'text', 'nullable': True, 'default': 'EXCEL_SOURCE', 'scale': 2}],
                dts_primary_keys=['id']) }}
            -- dts_columns are declared above
            select cast(null as bigint) as id where false
            """);

        Map<String, Object> second = new HashMap<>();
        second.put("name", "it's");
        second.put("data_type", "varchar(500)");
        second.put("nullable", true);
        second.put("default", null);
        assertThat(columns).containsExactly(
            Map.of("name", "id", "data_type", "bigint", "nullable", false, "identity", true),
            second,
            Map.of("name", "source", "data_type", "text", "nullable", true, "default", "EXCEL_SOURCE", "scale", 2));
    }

    @Test
    void rejectsAnythingButOneLiteralList() {
        for (String sql : new String[] {
            null,
            "select 1",
            "{{ config(dts_columns=[]) }}",
            "{{ config(dts_columns=columns()) }}",
            "{{ config(dts_columns=[{'name': var('x')}]) }}",
            "{{ config(dts_columns=[{'name': 'a', 'name': 'b'}]) }}",
            "{{ config(dts_columns=[{'name': 'a'}) }}",
            "{{ config(dts_columns=[{'name': 'a}]) }}",
            "{{ config(dts_columns=[{'name': 'a'}]) }} {{ config(dts_columns=[{'name': 'b'}]) }}",
        }) {
            assertThatThrownBy(() -> OdsDeclaredColumns.fromModelSql(sql))
                .as(String.valueOf(sql))
                .hasMessage("ODS_DECLARED_COLUMNS_INVALID");
        }
    }
}
