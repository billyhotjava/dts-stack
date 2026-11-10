{{ config(materialized='view', tags=['finance', 'biz', 'ads', 'budget']) }}

-- 项目序时进度与预算执行率（视图，按查询当天计算）。
-- 序时进度 = (当前日期 − 研制开始) / (研制结束 − 研制开始) × 100，限制在 0–100；周期缺失或结束不晚于开始时为空。

SELECT
  p.project_no,
  p.dept_name,
  p.dept_count,
  p.is_major_project,
  p.cycle_start_date,
  p.cycle_end_date,
  p.total_budget,
  p.book_cost,
  p.remaining_budget,
  p.execution_rate,
  CASE
    WHEN p.cycle_start_date IS NULL OR p.cycle_end_date IS NULL OR p.cycle_end_date <= p.cycle_start_date THEN NULL
    ELSE round(least(100, greatest(0,
      (current_date - p.cycle_start_date)::numeric / (p.cycle_end_date - p.cycle_start_date) * 100)), 2)
  END AS time_progress_rate,
  current_date AS as_of_date
FROM {{ ref('biz_dws_budget_by_project') }} p
