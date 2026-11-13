{{ config(materialized='view', tags=['finance', 'stg', 'budget']) }}

-- 预算执行 STG：一行 = Excel 一条预算明细。只做类型转换和占位符收敛，金额单位为万元。
-- 研制周期、研制开始、研制结束保留原文，日期解析在 DWD。

SELECT
  o.id::bigint AS source_row_id,
  'ods_finance_budget'::text AS source_table,
  o._dts_import_time AS imported_at,

  {{ nullif_placeholder("o.project_no") }} AS project_no,
  {{ nullif_placeholder("o.budget_no") }} AS budget_no,
  {{ nullif_placeholder("o.dept_name") }} AS dept_name,
  {{ nullif_placeholder("o.budget_content") }} AS budget_content,

  {{ nullif_placeholder("o.cycle") }} AS cycle_raw,
  {{ nullif_placeholder("o.cycle_start") }} AS cycle_start_raw,
  {{ nullif_placeholder("o.cycle_end") }} AS cycle_end_raw,

  {{ fin_parse_numeric_safe("o.total_budget", "万元") }}::numeric(22,6) AS total_budget,
  {{ fin_parse_numeric_safe("o.book_cost", "万元") }}::numeric(22,6) AS book_cost,
  {{ fin_parse_bool("o.is_major_project") }} AS is_major_project
FROM ({{ dts_latest_snapshot(ref('ods_finance_budget'), ['project_no', 'dept_name']) }}) o
WHERE {{ nullif_placeholder("o.project_no") }} IS NOT NULL
  AND coalesce({{ nullif_placeholder("o.project_no") }}, '') NOT IN ('合计', '总计', '小计')
  AND coalesce({{ nullif_placeholder("o.budget_no") }}, '') NOT IN ('合计', '总计', '小计')
