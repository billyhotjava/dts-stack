{{ config(materialized='table', tags=['finance', 'biz', 'dwd', 'research-contract']) }}

-- 科研采购合同执行明细事实：一行 = 一个统计年度的一个合同，金额单位为万元。
-- 年份是统计年度，执行中的合同每年各有一行；跨年度相加会重复计算同一合同，汇总时先限定年度。

SELECT
  s.source_row_id AS research_contract_id,
  s.source_row_id,
  s.source_table,

  s.contract_year::text || '|' || s.contract_no AS contract_year_key,
  s.contract_year,
  s.contract_no,
  s.contract_name,
  s.research_party,

  s.contract_amount,
  s.labor_cost,
  s.prepaid_amount,
  s.payable_amount,

  s.resp_person,
  s.resp_unit,

  s.imported_at,
  now() AS etl_time
FROM {{ ref('stg_fin__research_contract') }} s
