{{ config(materialized='table', tags=['project-management-v3', 'biz', 'ads', 'derived', 'composite']) }}

-- 综合域二次指标：对齐二次指标大表 #17-18
-- 依赖: 3 个 derived 表 + progress kpi 表

WITH periods AS (
 SELECT plan_year AS period_year, plan_month AS period_month FROM {{ ref('biz_ads_progress_kpi_v2') }}
 UNION
 SELECT period_year, period_month FROM {{ ref('biz_ads_quality_derived_v2') }}
 UNION
 SELECT period_year, period_month FROM {{ ref('biz_ads_tech_state_derived_v2') }}
)
SELECT
  periods.period_year                                AS period_year,
  periods.period_month                               AS period_month,

  -- 三域健康度评分（来自 derived 表）
  pd.pjm_prog_health_score,
  qd.pjm_qual_health_score,
  td.pjm_tech_health_score,

  -- #17 pjm_composite_health: 项目综合健康度 (<70 红警, <80 黄警)
  -- 公式: 进度×0.4 + 质量×0.3 + 技术状态×0.3
  ROUND(
    pd.pjm_prog_health_score * 0.4
    + qd.pjm_qual_health_score * 0.3
    + td.pjm_tech_health_score * 0.3
  , 2) AS pjm_composite_health,

  -- #18 pjm_risk_warning_index: 风险预警指数 (>10 黄警, >20 红警)
  -- 公式: 里程碑未完成×3 + 高风险未完成×2 + 超期未完成×1
  COALESCE(p.incomplete_milestone_cnt, 0) * 3
    + COALESCE(p.incomplete_high_risk_cnt, 0) * 2
    + COALESCE(p.overdue_incomplete_unchanged_non_general_cnt, 0) * 1
    + COALESCE(p.overdue_incomplete_changed_non_general_cnt, 0) * 1
  AS pjm_risk_warning_index,

  -- 预警标志
  CASE WHEN pd.pjm_prog_health_score IS NULL OR qd.pjm_qual_health_score IS NULL OR td.pjm_tech_health_score IS NULL THEN NULL
       WHEN ROUND(
         pd.pjm_prog_health_score * 0.4
         + qd.pjm_qual_health_score * 0.3
         + td.pjm_tech_health_score * 0.3, 2) < 70
       THEN 'red'
       WHEN ROUND(
         pd.pjm_prog_health_score * 0.4
         + qd.pjm_qual_health_score * 0.3
         + td.pjm_tech_health_score * 0.3, 2) < 80
       THEN 'yellow'
       ELSE 'green'
  END AS health_warning_level,

  CASE WHEN (COALESCE(p.incomplete_milestone_cnt, 0) * 3
           + COALESCE(p.incomplete_high_risk_cnt, 0) * 2
           + COALESCE(p.overdue_incomplete_unchanged_non_general_cnt, 0) * 1
    + COALESCE(p.overdue_incomplete_changed_non_general_cnt, 0) * 1) > 20
       THEN 'red'
       WHEN (COALESCE(p.incomplete_milestone_cnt, 0) * 3
           + COALESCE(p.incomplete_high_risk_cnt, 0) * 2
           + COALESCE(p.overdue_incomplete_unchanged_non_general_cnt, 0) * 1
    + COALESCE(p.overdue_incomplete_changed_non_general_cnt, 0) * 1) > 10
       THEN 'yellow'
       ELSE 'green'
  END AS risk_warning_level

FROM periods
LEFT JOIN {{ ref('biz_ads_progress_kpi_v2') }} p
 ON p.plan_year = periods.period_year AND p.plan_month = periods.period_month
LEFT JOIN {{ ref('biz_ads_progress_derived_v2') }} pd
  ON pd.plan_year = periods.period_year AND pd.plan_month = periods.period_month
LEFT JOIN {{ ref('biz_ads_quality_derived_v2') }} qd
  ON qd.period_year = periods.period_year AND qd.period_month = periods.period_month
LEFT JOIN {{ ref('biz_ads_tech_state_derived_v2') }} td
  ON td.period_year = periods.period_year AND td.period_month = periods.period_month
ORDER BY periods.period_year, periods.period_month
