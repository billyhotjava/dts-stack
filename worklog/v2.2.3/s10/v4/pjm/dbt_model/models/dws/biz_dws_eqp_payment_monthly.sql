{{ config(materialized='table', tags=['project-management-v3', 'biz', 'dws', 'eqp']) }}

-- 付款月度汇总：一级设备 × 责任单位 × 月份。计划金额按计划付款月归集，实付金额按实际付款月归集。

WITH flows AS (
  SELECT plan_payment_month AS period_month, root_device_no, root_device_name, resp_unit,
         plan_payment_amount AS plan_amount, 0::numeric AS actual_amount, 1 AS plan_item_cnt, 0 AS paid_item_cnt
  FROM {{ ref('biz_dwd_eqp_payment') }}
  WHERE plan_payment_month IS NOT NULL
  UNION ALL
  SELECT actual_payment_month, root_device_no, root_device_name, resp_unit,
         0::numeric, actual_payment_amount, 0, 1
  FROM {{ ref('biz_dwd_eqp_payment') }}
  WHERE actual_payment_month IS NOT NULL
)

SELECT
  f.period_month,
  f.root_device_no,
  max(f.root_device_name) AS root_device_name,
  COALESCE(f.resp_unit, '未填写') AS resp_unit,
  COALESCE(sum(f.plan_amount), 0) AS plan_amount,
  COALESCE(sum(f.actual_amount), 0) AS actual_amount,
  sum(f.plan_item_cnt) AS plan_item_cnt,
  sum(f.paid_item_cnt) AS paid_item_cnt
FROM flows f
GROUP BY f.period_month, f.root_device_no, COALESCE(f.resp_unit, '未填写')
