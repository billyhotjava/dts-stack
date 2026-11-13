{{ config(materialized='table', tags=['finance', 'biz', 'dws', 'research-contract']) }}

-- 科研采购合同责任单位汇总：一行 = 一个统计年度 × 一个责任单位，金额单位为万元。缺少年份的行不进入汇总。

SELECT
  d.contract_year,
  coalesce(d.resp_unit, '未分配') AS resp_unit,
  count(DISTINCT d.contract_no) AS contract_count,
  coalesce(sum(d.contract_amount), 0) AS contract_amount,
  coalesce(sum(d.labor_cost), 0) AS labor_cost,
  coalesce(sum(d.prepaid_amount), 0) AS prepaid_amount,
  coalesce(sum(d.payable_amount), 0) AS payable_amount,
  count(*) AS record_count,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_research_contract') }} d
WHERE d.contract_year IS NOT NULL
GROUP BY d.contract_year, coalesce(d.resp_unit, '未分配')
