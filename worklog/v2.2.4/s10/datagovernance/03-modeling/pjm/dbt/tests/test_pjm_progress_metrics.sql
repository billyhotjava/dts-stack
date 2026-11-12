{{ config(severity='warn') }}
-- 独立业务公式回归；正式交付另核对本测试必须 PASS，不能以 WARN 放行。
WITH k AS (SELECT * FROM {{ ref('biz_ads_progress_kpi_v2') }}),
p AS (SELECT * FROM {{ ref('biz_ads_progress_derived_v2') }}),
c AS (SELECT * FROM {{ ref('biz_ads_composite_derived_v2') }})
SELECT k.plan_month AS period_month, 'on_time_denominator' AS failure
FROM k JOIN p USING(plan_year, plan_month)
WHERE p.pjm_prog_on_time_rate IS DISTINCT FROM
  ROUND(k.on_time_cnt::numeric / NULLIF(k.due_cnt + k.outside_completed_cnt, 0) * 100, 2)
UNION ALL
SELECT k.plan_month, 'risk_index_changed_overdue'
FROM k JOIN c ON c.period_year=k.plan_year AND c.period_month=k.plan_month
WHERE c.pjm_risk_warning_index IS DISTINCT FROM
  (k.incomplete_milestone_cnt*3 + k.incomplete_high_risk_cnt*2
    + k.overdue_incomplete_unchanged_non_general_cnt
    + k.overdue_incomplete_changed_non_general_cnt)
UNION ALL
SELECT k.plan_month, 'progress_health_requires_inputs'
FROM k JOIN p USING(plan_year, plan_month)
WHERE (k.due_cnt=0 OR k.milestone_total_cnt=0) AND p.pjm_prog_health_score IS NOT NULL
UNION ALL
SELECT c.period_month, 'composite_health_requires_three_domains'
FROM c
WHERE (c.pjm_prog_health_score IS NULL OR c.pjm_qual_health_score IS NULL OR c.pjm_tech_health_score IS NULL)
  AND (c.pjm_composite_health IS NOT NULL OR c.health_warning_level IS NOT NULL)
UNION ALL
SELECT c.period_month, 'composite_health_weights'
FROM c
WHERE c.pjm_prog_health_score IS NOT NULL AND c.pjm_qual_health_score IS NOT NULL AND c.pjm_tech_health_score IS NOT NULL
  AND c.pjm_composite_health IS DISTINCT FROM
    ROUND(c.pjm_prog_health_score*0.4+c.pjm_qual_health_score*0.3+c.pjm_tech_health_score*0.3,2)
