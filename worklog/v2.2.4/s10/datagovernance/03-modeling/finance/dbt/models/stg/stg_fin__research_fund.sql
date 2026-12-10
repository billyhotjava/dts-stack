{{ config(materialized='view', tags=['finance', 'stg', 'research-fund']) }}

-- 按科研事业型号取最近一次完整台账。先做清洗与类型转换，同一批次除科室外业务字段相同的行共享一个经费记录键。
-- 金额单位为万元，保留原始十进制精度。
-- 研制周期、研制开始、研制结束保留原文，日期解析在 DWD。

WITH cleaned AS (
  SELECT
    o.id::bigint AS source_row_id,
    'ods_finance_research_fund'::text AS source_table,
    o._dts_import_time AS imported_at,

    {{ nullif_placeholder("o.project_model") }} AS project_model,
    {{ nullif_placeholder("o.channel") }} AS channel,
    {{ nullif_placeholder("regexp_replace(o.dept_name, '[、，,；;\r\n]+', '、', 'g')") }} AS dept_name,
    {{ nullif_placeholder("o.client_unit") }} AS client_unit,

    {{ nullif_placeholder("o.cycle") }} AS cycle_raw,
    {{ nullif_placeholder("o.cycle_start") }} AS cycle_start_raw,
    {{ nullif_placeholder("o.cycle_end") }} AS cycle_end_raw,

    {{ fin_parse_numeric_safe("o.total_fund", "万元") }} AS total_fund,
    {{ fin_parse_numeric_safe("o.received_fund", "万元") }} AS received_fund,
    {{ fin_parse_numeric_safe("o.arrears_fund", "万元") }} AS arrears_fund,
    {{ fin_parse_numeric_safe("o.total_spent", "万元") }} AS total_spent,
    {{ fin_parse_bool("o.is_major_project") }} AS is_major_project
  FROM ({{ dts_latest_snapshot(ref('ods_finance_research_fund'), ['project_model']) }}) o
  WHERE {{ nullif_placeholder("o.project_model") }} IS NOT NULL
    AND {{ nullif_placeholder("o.project_model") }} NOT IN ('合计', '总计', '小计')
)

SELECT
  c.source_row_id,
  c.source_table,
  min(c.source_row_id) OVER (
    PARTITION BY c.project_model, c.channel, c.client_unit,
                 c.cycle_raw, c.cycle_start_raw, c.cycle_end_raw,
                 c.total_fund, c.received_fund, c.arrears_fund, c.total_spent, c.is_major_project
  ) AS research_fund_id,
  c.imported_at,

  c.project_model,
  c.channel,
  c.dept_name,
  c.client_unit,

  c.cycle_raw,
  c.cycle_start_raw,
  c.cycle_end_raw,

  c.total_fund,
  c.received_fund,
  c.arrears_fund,
  c.total_spent,
  c.is_major_project
FROM cleaned c
