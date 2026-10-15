package com.yuzhi.dts.ingestion.service.etl;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SqlFieldNameResolverTest {

    private static List<String> resolveAll(String... headers) {
        Set<String> used = new LinkedHashSet<>();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < headers.length; i++) {
            names.add(SqlFieldNameResolver.resolve(headers[i], i, used));
        }
        return names;
    }

    @Test
    void projectSheetHeadersBecomeReadableAndDistinct() {
        // S10DC-173 reproduction: 项目1014.xlsx headers previously became no/no_2/name/name_2/time/time_2/field_5
        assertThat(resolveAll("序号", "父设备编号", "设备编号", "设备名称", "节点名称", "计划完成时间", "实际完成时间", "责任单位"))
            .containsExactly(
                "seq_no",
                "parent_device_no",
                "device_no",
                "device_name",
                "node_name",
                "plan_finish_time",
                "actual_finish_time",
                "resp_unit"
            );
    }

    @Test
    void unknownChineseCharactersFallBackToPinyinInitialsInsteadOfBeingDropped() {
        assertThat(SqlFieldNameResolver.pinyinInitial('父')).isEqualTo('f');
        assertThat(SqlFieldNameResolver.pinyinInitial('中')).isEqualTo('z');
        assertThat(SqlFieldNameResolver.pinyinInitial('A')).isEqualTo((char) 0);
        // 巡检 / 点检 are not in the term dictionary: they keep distinct initials before the known term
        assertThat(resolveAll("巡检编号", "点检编号")).containsExactly("xj_no", "dj_no");
    }

    @Test
    void collisionsStillGetNumericSuffixes() {
        assertThat(resolveAll("设备名称", "设备 名称", "Device Name"))
            .containsExactly("device_name", "device_name_2", "device_name_3");
    }

    @Test
    void suggestsTableNameFromFileName() {
        assertThat(SqlFieldNameResolver.suggestTableName("项目1014.xlsx")).isEqualTo("project_1014");
        assertThat(SqlFieldNameResolver.suggestTableName("2024 budget.csv")).isEqualTo("file_2024_budget");
        assertThat(SqlFieldNameResolver.suggestTableName("Order.csv")).isEqualTo("order_tbl");
        assertThat(SqlFieldNameResolver.suggestTableName("（）.xlsx")).isEqualTo("file");
        assertThat(SqlFieldNameResolver.suggestTableName(null)).isEqualTo("file");
    }
}
