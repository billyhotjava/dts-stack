package com.yuzhi.dts.platform.service.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.yuzhi.dts.platform.repository.catalog.CatalogDatasetRepository;
import com.yuzhi.dts.platform.service.catalog.CatalogConsumerClassificationService.SubjectRef;
import com.yuzhi.dts.platform.service.catalog.ConsumerSqlSourceResolver;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QualitySqlScopeValidatorDisplayAliasTest {

    private static final UUID SOURCE = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final String TABLE = "public.biz_dwd_project_node_v2";

    @Test
    void resolvesTheTaskProgressQueryFromS10dc181WithoutExecutingIt() {
        ConsumerSqlSourceResolver resolver = new ConsumerSqlSourceResolver(mock(CatalogDatasetRepository.class));

        assertThat(resolver.resolve(33, SOURCE, """
            SELECT d.project_no AS "项目编号",
                   COALESCE(d.subsystem,'') || CASE WHEN d.node_task IS NOT NULL AND d.node_task<>'' THEN ' / ' || d.node_task ELSE '' END AS "分系统/分任务",
                   COALESCE(d.node_task,'') || CASE WHEN d.deliverable IS NOT NULL THEN ' · ' || d.deliverable ELSE '' END AS "节点任务及目标",
                   to_char(d.plan_date,'YYYY-MM-DD') AS "计划完成时间",
                   d.node_type AS "节点类型", d.owner AS "负责人", d.dept AS "责任科室",
                   d.completion_status AS "完成情况", to_char(d.actual_date,'YYYY-MM-DD') AS "实际完成时间"
            FROM public.biz_dwd_project_node_v2 d
            WHERE d.plan_month >= to_char({{dateFrom}}::date,'YYYY-MM')
              AND d.plan_month <= to_char({{dateTo}}::date,'YYYY-MM')
              [[AND d.dept = {{deptId}}]] [[AND d.project_no = {{projectNo}}]]
            ORDER BY d.plan_date ASC LIMIT 500
            """))
            .containsExactly(new SubjectRef("ASSET", "source:" + SOURCE + "/schema:public/table:biz_dwd_project_node_v2"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"分系统/分任务", "任务进度 (%)", "完成率：百分比", "节点 [类型]", "负责人\"姓名"})
    void acceptsQuotedDisplayNamesWithoutChangingTheReadSet(String label) {
        String sql = "SELECT project_no AS \"" + label.replace("\"", "\"\"") + "\" FROM " + TABLE;

        assertThat(QualitySqlScopeValidator.modelingReadTables(sql)).containsExactly(TABLE);
    }

    @Test
    void stillCollectsSubquerySourcesWhenTheDisplayNameContainsPunctuation() {
        assertThat(QualitySqlScopeValidator.modelingReadTables(
            "SELECT (SELECT max(secret) FROM private.customer_secret) AS \"进度/目标\" FROM " + TABLE
        )).containsExactlyInAnyOrder(TABLE, "private.customer_secret");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "SELECT id AS \"分系统/分任务\" FROM public.biz_dwd_project_node_v2; DELETE FROM public.biz_dwd_project_node_v2",
        "SELECT pg_read_file('/etc/passwd') AS \"进度/目标\" FROM public.biz_dwd_project_node_v2",
        "SELECT private.custom_type 'payload' AS \"进度/目标\" FROM public.biz_dwd_project_node_v2",
        "SELECT id AS \"进度/目标\" INTO leaked_rows FROM public.biz_dwd_project_node_v2",
        "SELECT id AS \"进度/目标\" FROM public.biz_dwd_project_node_v2 FOR UPDATE",
        "SELECT id AS \"进度\n目标\" FROM public.biz_dwd_project_node_v2"
    })
    void rejectsUnsafeQueriesAndControlCharacters(String sql) {
        assertThatThrownBy(() -> QualitySqlScopeValidator.modelingReadTables(sql))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void keepsQualityDetectionAliasAndBoundAssetRules() {
        assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(
            "SELECT id AS \"进度/目标\" FROM " + TABLE, "public", "biz_dwd_project_node_v2", "POSTGRESQL"
        )).isFalse();
        assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(
            "SELECT id AS \"progress\" FROM " + TABLE, "public", "biz_dwd_project_node_v2", "POSTGRESQL"
        )).isTrue();
        assertThat(QualitySqlScopeValidator.referencesOnlyBoundTable(
            "SELECT id AS \"progress\" FROM private.customer_secret", "public", "biz_dwd_project_node_v2", "POSTGRESQL"
        )).isFalse();
    }
}
