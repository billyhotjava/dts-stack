{{ config(materialized='view', tags=['finance', 'stg', 'research-fund']) }}

-- 科研项目经费 STG：一行 = Excel 一个科研事业型号。只做类型转换和占位符收敛，金额单位为万元，保留原始十进制精度。
-- 研制周期、研制开始、研制结束保留原文，日期解析在 DWD。

SELECT
  o.id::bigint AS source_row_id,
  'ods_finance_research_fund'::text AS source_table,
  o._dts_import_time AS imported_at,

  {{ nullif_placeholder("o.project_model") }} AS project_model,
  {{ nullif_placeholder("o.channel") }} AS channel,
  {{ nullif_placeholder("o.dept_name") }} AS dept_name,
  {{ nullif_placeholder("o.client_unit") }} AS client_unit,

  {{ nullif_placeholder("o.cycle") }} AS cycle_raw,
  {{ nullif_placeholder("o.cycle_start") }} AS cycle_start_raw,
  {{ nullif_placeholder("o.cycle_end") }} AS cycle_end_raw,

  {{ fin_parse_numeric_safe("o.total_fund", "万元") }} AS total_fund,
  {{ fin_parse_numeric_safe("o.received_fund", "万元") }} AS received_fund,
  {{ fin_parse_numeric_safe("o.arrears_fund", "万元") }} AS arrears_fund,
  {{ fin_parse_numeric_safe("o.total_spent", "万元") }} AS total_spent,
  {{ fin_parse_bool("o.is_major_project") }} AS is_major_project
FROM ({{ dts_latest_snapshot(ref('ods_finance_research_fund'), ['project_model', 'dept_name']) }}) o
WHERE {{ nullif_placeholder("o.project_model") }} IS NOT NULL
  AND coalesce({{ nullif_placeholder("o.project_model") }}, '') NOT IN ('合计', '总计', '小计')
