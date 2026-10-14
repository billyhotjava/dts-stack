{{ config(materialized='table', tags=['project-management-v3', 'biz', 'dwd', 'eqp']) }}

-- 设备采购付款事实表：每行一个设备的一个付款节点。
-- 计划付款金额 = 合同金额 × 付款比例；合同未签（合同金额为空）时金额为空、仅保留比例与日期。
-- 状态：已付 / 逾期未付（计划日期已过）/ 待付。

WITH stg AS (
  SELECT * FROM {{ ref('stg_eqp__payment_plan') }}
  WHERE device_no IS NOT NULL
)

SELECT
  concat('eqp_payment:', s.device_no, ':', COALESCE(s.seq_no, s.source_row_id::text)) AS payment_id,
  s.device_no,
  COALESCE(d.device_name, s.device_name) AS device_name,
  d.root_device_no,
  d.root_device_name,
  d.subsystem_name,
  d.resp_unit,
  d.resp_person,

  s.seq_no AS payment_seq,
  s.payment_node_name,
  s.payment_condition,
  s.payment_ratio_pct,
  d.contract_amount,
  CASE WHEN d.contract_amount IS NULL OR s.payment_ratio_pct IS NULL THEN NULL
       ELSE round(d.contract_amount * s.payment_ratio_pct / 100, 2) END AS plan_payment_amount,
  CASE WHEN s.actual_payment_date IS NULL OR d.contract_amount IS NULL OR s.payment_ratio_pct IS NULL THEN 0
       ELSE round(d.contract_amount * s.payment_ratio_pct / 100, 2) END AS actual_payment_amount,

  s.plan_payment_date,
  s.actual_payment_date,
  to_char(s.plan_payment_date, 'YYYY-MM') AS plan_payment_month,
  to_char(s.actual_payment_date, 'YYYY-MM') AS actual_payment_month,
  CASE
    WHEN s.actual_payment_date IS NOT NULL THEN 'PAID'
    WHEN s.plan_payment_date < current_date THEN 'OVERDUE'
    ELSE 'PENDING'
  END AS payment_status_code,
  CASE
    WHEN s.actual_payment_date IS NOT NULL THEN '已付'
    WHEN s.plan_payment_date < current_date THEN '逾期未付'
    ELSE '待付'
  END AS payment_status_label,
  (s.actual_payment_date IS NOT NULL) AS is_paid,
  (s.actual_payment_date IS NULL AND s.plan_payment_date < current_date) AS is_overdue,
  CASE
    WHEN s.actual_payment_date IS NOT NULL AND s.plan_payment_date IS NOT NULL THEN greatest((s.actual_payment_date - s.plan_payment_date)::int, 0)
    WHEN s.actual_payment_date IS NULL AND s.plan_payment_date < current_date THEN (current_date - s.plan_payment_date)::int
    ELSE 0
  END AS delay_days,

  s.source_row_id,
  s.source_table,
  s.source_system,
  s.imported_at AS source_imported_at,
  now() AS etl_time
FROM stg s
LEFT JOIN {{ ref('biz_dwd_eqp_device') }} d ON d.device_no = s.device_no
