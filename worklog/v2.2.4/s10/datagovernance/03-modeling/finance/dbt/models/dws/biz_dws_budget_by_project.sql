{{ config(materialized='table', tags=['finance', 'biz', 'dws', 'budget']) }}

-- 预算执行项目汇总：一行 = 一个项目号。研制开始取最早、结束取最晚；dept_name 取首个科室，dept_count 为涉及的科室数。

SELECT
  d.project_no,
  min(d.dept_name) AS dept_name,
  count(DISTINCT d.dept_name) AS dept_count,
  max(CASE WHEN d.is_major_project THEN 1 ELSE 0 END) = 1 AS is_major_project,
  min(d.cycle_start_date) AS cycle_start_date,
  max(d.cycle_end_date) AS cycle_end_date,
  count(*) AS budget_line_count,
  sum(d.total_budget) AS total_budget,
  sum(d.book_cost) AS book_cost,
  sum(d.remaining_budget) AS remaining_budget,
  greatest(sum(d.book_cost) - sum(d.total_budget), 0) AS overrun_amount,
  CASE WHEN coalesce(sum(d.total_budget), 0) = 0 THEN NULL
       ELSE round(coalesce(sum(d.book_cost), 0) / sum(d.total_budget) * 100, 2) END AS execution_rate,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_budget') }} d
GROUP BY d.project_no
