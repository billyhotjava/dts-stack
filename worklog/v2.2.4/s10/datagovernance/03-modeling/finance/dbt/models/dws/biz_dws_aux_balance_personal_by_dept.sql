{{ config(materialized='table', tags=['finance', 'biz', 'dws', 'aux-balance-personal']) }}

-- 个人往来科室汇总：一行 = 一个部门。借方合计 = 个人欠单位，贷方合计 = 单位欠个人，净余额 = 借方 − 贷方。

SELECT
  coalesce(d.employee_dept, '未分配') AS employee_dept,
  count(DISTINCT d.employee_name) AS employee_count,
  sum(d.debit_balance) AS debit_total,
  sum(d.credit_balance) AS credit_total,
  sum(d.balance) AS net_balance,
  count(*) FILTER (WHERE d.attention_code IN ('LARGE_LOAN', 'DEBIT_REVIEW')) AS attention_count,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('biz_dwd_aux_balance_personal') }} d
GROUP BY coalesce(d.employee_dept, '未分配')
