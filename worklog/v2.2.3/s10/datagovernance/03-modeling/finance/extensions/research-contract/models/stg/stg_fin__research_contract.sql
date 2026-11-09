{{ config(materialized='view', tags=['finance', 'stg', 'research-contract']) }}

-- 科研采购合同执行 STG：一行 = Excel 一行（一个统计年度的一个合同）。只做类型转换和占位符收敛，金额单位为万元，保留原始精度。
-- 年份取文本中的四位数字（2026、2026.0、2026年 均为 2026）。

SELECT
  o.id::bigint AS source_row_id,
  'ods_finance_research_contract'::text AS source_table,
  o._dts_import_time AS imported_at,

  substring({{ nullif_placeholder("o.contract_year") }}, '([0-9]{4})')::integer AS contract_year,
  {{ nullif_placeholder("o.contract_no") }} AS contract_no,
  {{ nullif_placeholder("o.contract_name") }} AS contract_name,
  {{ nullif_placeholder("o.research_party") }} AS research_party,

  {{ fin_parse_numeric_safe("o.contract_amount") }}::numeric(22,6) AS contract_amount,
  {{ fin_parse_numeric_safe("o.labor_cost") }}::numeric(22,6) AS labor_cost,
  {{ fin_parse_numeric_safe("o.prepaid_amount") }}::numeric(22,6) AS prepaid_amount,
  {{ fin_parse_numeric_safe("o.payable_amount") }}::numeric(22,6) AS payable_amount,

  {{ nullif_placeholder("o.resp_person") }} AS resp_person,
  {{ nullif_placeholder("o.resp_unit") }} AS resp_unit
FROM {{ ref('ods_finance_research_contract') }} o
WHERE {{ nullif_placeholder("o.contract_no") }} IS NOT NULL
