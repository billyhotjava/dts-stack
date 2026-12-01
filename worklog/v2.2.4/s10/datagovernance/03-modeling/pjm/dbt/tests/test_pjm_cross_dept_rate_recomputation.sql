{{ config(severity='error') }}
-- F5/S4/T03 (TC12): 校验跨部门合并与全所汇总按分子/分母重算完成率，且共同项目不重复计数。

WITH dws_monthly AS (
  SELECT
    plan_year,
    plan_month,
    COUNT(DISTINCT project_code) AS dws_project_cnt,
    SUM(completed_task_count) AS dws_completed_sum,
    SUM(total_task_count) AS dws_total_sum,
    CASE
      WHEN SUM(total_task_count) = 0 THEN 0::numeric
      ELSE ROUND(SUM(completed_task_count)::numeric / SUM(total_task_count)::numeric * 100, 2)
    END AS dws_recomputed_rate_pct
  FROM {{ ref('biz_dws_progress_monthly_v2') }}
  GROUP BY plan_year, plan_month
),

dwd_period AS (
  SELECT
    plan_year,
    plan_month,
    project_no
  FROM {{ ref('biz_dwd_project_node_v2') }}
  WHERE plan_month IS NOT NULL
  UNION
  SELECT
    actual_year AS plan_year,
    actual_month AS plan_month,
    project_no
  FROM {{ ref('biz_dwd_project_node_v2') }}
  WHERE plan_month IS NOT NULL
    AND is_completed = true
    AND actual_month IS NOT NULL
    AND (plan_year != actual_year OR plan_month != actual_month)
),

dwd_projects AS (
  SELECT
    plan_year,
    plan_month,
    COUNT(DISTINCT project_no) AS dwd_project_cnt
  FROM dwd_period
  GROUP BY plan_year, plan_month
),

ads_monthly AS (
  SELECT
    plan_year,
    plan_month,
    project_total_cnt AS ads_project_cnt,
    completed_total_cnt AS ads_completed_sum,
    (due_cnt + outside_completed_cnt) AS ads_total_sum,
    ROUND(completion_rate * 100, 2) AS ads_rate_pct
  FROM {{ ref('biz_ads_progress_kpi_v2') }}
),

project_dedup_mismatch AS (
  SELECT
    COALESCE(s.plan_month, p.plan_month) AS plan_month,
    'SHARED_PROJECT_DOUBLE_COUNTED'::text AS failure_type,
    concat('dws_projects=', s.dws_project_cnt, ', dwd_projects=', p.dwd_project_cnt, ', ads_projects=', a.ads_project_cnt) AS detail
  FROM dws_monthly s
  FULL OUTER JOIN dwd_projects p
    ON p.plan_year = s.plan_year AND p.plan_month = s.plan_month
  FULL OUTER JOIN ads_monthly a
    ON a.plan_year = COALESCE(s.plan_year, p.plan_year)
   AND a.plan_month = COALESCE(s.plan_month, p.plan_month)
  WHERE s.dws_project_cnt IS DISTINCT FROM p.dwd_project_cnt
     OR s.dws_project_cnt IS DISTINCT FROM a.ads_project_cnt
),

rate_recomputation_mismatch AS (
  SELECT
    s.plan_month,
    'RATE_RECOMPUTATION_MISMATCH'::text AS failure_type,
    concat(
      'dws_completed=', s.dws_completed_sum, '/', s.dws_total_sum, ' (', s.dws_recomputed_rate_pct, '%), ',
      'ads_completed=', a.ads_completed_sum, '/', a.ads_total_sum, ' (', a.ads_rate_pct, '%)'
    ) AS detail
  FROM dws_monthly s
  JOIN ads_monthly a
    ON a.plan_year = s.plan_year AND a.plan_month = s.plan_month
  WHERE s.dws_completed_sum IS DISTINCT FROM a.ads_completed_sum
     OR s.dws_total_sum IS DISTINCT FROM a.ads_total_sum
     OR ABS(s.dws_recomputed_rate_pct - a.ads_rate_pct) > 0.01
),

invalid_numerator_denominator AS (
  SELECT
    plan_month,
    'NUMERATOR_EXCEEDS_DENOMINATOR'::text AS failure_type,
    concat(
      'project=', project_code, ', dept=', COALESCE(resp_dept_code, '<NULL>'),
      ', completed=', completed_task_count, ', total=', total_task_count,
      ', ms_completed=', milestone_completed_count, ', ms_total=', milestone_total_count
    ) AS detail
  FROM {{ ref('biz_dws_progress_monthly_v2') }}
  WHERE completed_task_count > total_task_count
     OR milestone_completed_count > milestone_total_count
     OR completed_task_count < 0
     OR total_task_count < 0
)

SELECT * FROM project_dedup_mismatch
UNION ALL SELECT * FROM rate_recomputation_mismatch
UNION ALL SELECT * FROM invalid_numerator_denominator
