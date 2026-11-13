{{ config(materialized='table', tags=['finance', 'biz', 'dws', 'contract-balance']) }}

-- 合同余额科室汇总：一行 = 一个部门，分预付、应付、其他三类余额。

SELECT
  coalesce(d.dept_name, '未分配') AS dept_name,
  coalesce(sum(d.balance) FILTER (WHERE d.balance_type_code = 'PREPAID'), 0) AS prepaid_balance,
  coalesce(sum(d.balance) FILTER (WHERE d.balance_type_code = 'PAYABLE'), 0) AS payable_balance,
  coalesce(sum(d.balance) FILTER (WHERE d.balance_type_code = 'OTHER'), 0) AS other_balance,
  count(DISTINCT d.contract_name) AS contract_count,
  count(*) AS record_count,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_contract_balance') }} d
GROUP BY coalesce(d.dept_name, '未分配')
