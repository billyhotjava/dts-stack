{{ config(materialized='table', tags=['finance', 'biz', 'dwd', 'research-fund']) }}

-- 科研项目经费明细事实：每笔原始经费记录一行，可关联多个科室。
-- 剩余经费 = 总经费 − 总支出（可为负，表示超支）；待收经费 = 总经费 − 累计收款，不小于 0；欠拨费用取 Excel 原值。
-- 研制开始/结束优先取单独字段，为空时从“项目研制周期”文本解析（macros/fin_parse.sql）。

WITH cycle_parts AS (
  SELECT
    t.*,
    {{ fin_cycle_part("t.cycle_raw", "1") }} AS cycle_text_start,
    {{ fin_cycle_part("t.cycle_raw", "2") }} AS cycle_text_end
  FROM {{ ref('stg_fin__research_fund') }} t
  WHERE t.source_row_id = t.research_fund_id
)

SELECT
  s.research_fund_id,
  s.source_row_id,
  s.source_table,

  s.project_model,
  s.channel,
  s.dept_name,
  s.client_unit,
  coalesce(s.is_major_project, false) AS is_major_project,
  CASE WHEN coalesce(s.is_major_project, false) THEN '重大项目' ELSE '一般项目' END AS project_attribute,

  s.cycle_raw,
  {{ fin_cycle_start("s.cycle_text_start", "s.cycle_start_raw") }} AS cycle_start_date,
  {{ fin_cycle_end("s.cycle_text_end", "s.cycle_end_raw") }} AS cycle_end_date,

  s.total_fund,
  s.total_spent,
  s.received_fund,
  s.arrears_fund,
  s.total_fund - coalesce(s.total_spent, 0) AS remaining_fund,
  greatest(coalesce(s.total_fund, 0) - coalesce(s.received_fund, 0), 0) AS pending_receipt,
  coalesce(s.total_spent, 0) > coalesce(s.total_fund, 0) AS is_overspent,

  s.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM cycle_parts s
