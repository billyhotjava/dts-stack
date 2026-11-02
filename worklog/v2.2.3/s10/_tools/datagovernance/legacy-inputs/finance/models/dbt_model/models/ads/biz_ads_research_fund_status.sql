{{ config(materialized='view', tags=['finance', 'biz', 'ads', 'research-fund']) }}

-- 科研项目经费状态（视图，按查询当天计算）。经费 Excel 没有项目状态，按研制结束日期推算阶段：
--   结束日期早于本年 1 月 1 日 → 截止上一年度已结题；本年内已结束 → 本年度已结题；
--   尚未开始 → 未开始；其余 → 在研；周期缺失 → 研制周期未知。

WITH phased AS (
  SELECT
    d.*,
    CASE
      WHEN d.cycle_end_date IS NULL THEN 'UNKNOWN'
      WHEN d.cycle_end_date < date_trunc('year', current_date)::date THEN 'CLOSED_PRIOR_YEAR'
      WHEN d.cycle_end_date < current_date THEN 'CLOSED_THIS_YEAR'
      WHEN d.cycle_start_date > current_date THEN 'NOT_STARTED'
      ELSE 'ACTIVE'
    END AS project_phase_code
  FROM {{ ref('biz_dwd_research_fund') }} d
)

SELECT
  p.research_fund_id,
  p.project_model,
  p.channel,
  p.dept_name,
  p.client_unit,
  p.is_major_project,
  p.project_attribute,
  p.cycle_start_date,
  p.cycle_end_date,
  p.total_fund,
  p.total_spent,
  p.received_fund,
  p.arrears_fund,
  p.remaining_fund,
  p.pending_receipt,
  p.is_overspent,
  p.project_phase_code,
  ph.label AS project_phase_label,
  current_date AS as_of_date
FROM phased p
LEFT JOIN {{ ref('dim_research_project_phase') }} ph ON ph.code = p.project_phase_code
