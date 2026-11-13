{{ config(materialized='table', tags=['finance', 'biz', 'dws', 'budget']) }}

-- 预算执行科室汇总：一行 = 一个科室。

SELECT
  coalesce(d.dept_name, '未分配') AS dept_name,
  count(DISTINCT d.project_no) AS project_count,
  count(*) AS budget_line_count,
  sum(d.total_budget) AS total_budget,
  sum(d.book_cost) AS book_cost,
  sum(d.remaining_budget) AS remaining_budget,
  CASE WHEN coalesce(sum(d.total_budget), 0) = 0 THEN NULL
       ELSE round(coalesce(sum(d.book_cost), 0) / sum(d.total_budget) * 100, 2) END AS execution_rate,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_budget') }} d
GROUP BY coalesce(d.dept_name, '未分配')
