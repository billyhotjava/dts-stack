{{ config(materialized='table', tags=['finance', 'biz', 'dwd', 'budget']) }}

-- 预算执行明细事实：一行 = 一条预算明细。已执行金额取账面成本，执行率 = 账面成本 / 总预算 × 100。
-- 研制开始/结束优先取单独字段，为空时从“研制周期”文本解析（macros/fin_parse.sql）。

WITH cycle_parts AS (
  SELECT
    t.*,
    {{ fin_cycle_part("t.cycle_raw", "1") }} AS cycle_text_start,
    {{ fin_cycle_part("t.cycle_raw", "2") }} AS cycle_text_end
  FROM {{ ref('stg_fin__budget') }} t
)

SELECT
  s.source_row_id AS budget_row_id,
  s.source_row_id,
  s.source_table,

  s.project_no,
  s.budget_no,
  s.dept_name,
  s.budget_content,
  coalesce(s.is_major_project, false) AS is_major_project,

  s.cycle_raw,
  {{ fin_cycle_start("s.cycle_text_start", "s.cycle_start_raw") }} AS cycle_start_date,
  {{ fin_cycle_end("s.cycle_text_end", "s.cycle_end_raw") }} AS cycle_end_date,

  s.total_budget,
  s.book_cost,
  s.total_budget - coalesce(s.book_cost, 0) AS remaining_budget,
  greatest(coalesce(s.book_cost, 0) - coalesce(s.total_budget, 0), 0) AS overrun_amount,
  CASE WHEN coalesce(s.total_budget, 0) = 0 THEN NULL
       ELSE round(coalesce(s.book_cost, 0) / s.total_budget * 100, 2) END AS execution_rate,
  coalesce(s.book_cost, 0) > coalesce(s.total_budget, 0) AS is_overrun,

  s.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM cycle_parts s
