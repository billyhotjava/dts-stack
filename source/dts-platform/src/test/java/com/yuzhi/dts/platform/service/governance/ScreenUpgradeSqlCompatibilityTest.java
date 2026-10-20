package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ScreenUpgradeSqlCompatibilityTest {

    @Test
    void postgresGanttIndentExpressionRetainsAllPhysicalSources() {
        String sql = """
            WITH selected AS (
              SELECT task_no,task_path FROM public.equipment_board
            ), scope AS (
              SELECT b.* FROM public.equipment_board b
              WHERE EXISTS(SELECT 1 FROM selected s WHERE s.task_path LIKE b.task_path || '%')
            )
            SELECT repeat('│',greatest(b.level_no - 1,0)) || b.task_name AS "重大项目",
                   m.task_no AS "子项目"
            FROM scope b LEFT JOIN public.equipment_milestone m
              ON m.task_path LIKE b.task_path || '%'
            """;
        assertThat(QualitySqlScopeValidator.modelingReadTables(sql))
            .containsExactlyInAnyOrder("public.equipment_board", "public.equipment_milestone");
    }

    @Test
    void qualityRuleFunctionPolicyIsUnchanged() {
        assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(
            "SELECT repeat(name,2) FROM public.equipment_board", "public", "equipment_board", "postgres"))
            .isFalse();
    }

    @Test
    void arbitrarySchemaFunctionsAndWriteSideEffectsStillFail() {
        for (String expression : new String[] {
            "public.repeat(name,2)", "repeat(name)", "repeat(name,2,3)",
            "repeat(name,nextval('sequence'))", "repeat(name,pg_sleep(1))"
        }) {
            assertThatThrownBy(() -> QualitySqlScopeValidator.modelingReadTables(
                "SELECT " + expression + " FROM public.equipment_board"))
                .as(expression).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> QualitySqlScopeValidator.modelingReadTables(
            "SELECT repeat(name,2) FROM public.equipment_board; DELETE FROM public.equipment_board"))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
