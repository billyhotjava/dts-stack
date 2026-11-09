{{ config(materialized='table', tags=['finance', 'biz', 'dwd', 'research-contract']) }}

-- 科研采购合同执行明细事实：一行 = 一个统计年度的一个合同，金额单位为万元。
-- 年份是统计年度，执行中的合同每年各有一行；跨年度相加会重复计算同一合同，汇总时先限定年度。
-- ODS 按批次追加。同一年度同一合同编号导入多次时，以最近一次导入为准（接入时间最新，其次 ODS 行 id 最大），
-- 旧批次的行不参与汇总；最新批次里没有的合同保留它最后一次导入的值。

WITH ranked AS (
  SELECT
    s.*,
    row_number() OVER (
      PARTITION BY s.contract_year, s.contract_no
      ORDER BY s.imported_at DESC NULLS LAST, s.source_row_id DESC
    ) AS pick_rank
  FROM {{ ref('stg_fin__research_contract') }} s
)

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
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM ranked s
WHERE s.pick_rank = 1
