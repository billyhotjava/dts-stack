{{ config(materialized='table', tags=['equipment-v1', 'biz', 'dwd', 'eqp']) }}

-- 设备采购付款事实表：每行一个任务（设备编号即任务编号）的一个付款节点。
-- 计划付款金额 = 所属任务自己的合同金额 × 付款比例（付款计划挂在哪个任务上，就按哪个任务的合同算）；
-- 合同未签（合同金额为空）时金额为空、仅保留比例与日期。
-- 状态：已付 / 逾期未付（计划日期已过）/ 待付。

-- 物化时 ODS 源定义由平台按计划源绑定生成（models/_dts_import_sources.yml）；包内 eqp_sources.yml 只作字段契约。
WITH stg AS (
  SELECT * FROM {{ ref('stg_eqp__payment_plan') }}
  WHERE task_no IS NOT NULL
),
d AS (
  SELECT * FROM {{ ref('stg_eqp__project_info') }}
  WHERE task_no IS NOT NULL
)

SELECT
  concat('eqp_payment:', s.task_no, ':', COALESCE(s.seq_no, s.source_row_id::text)) AS payment_id,
  s.task_no,
  COALESCE(d.task_name, s.task_name) AS task_name,
  d.root_task_no,
  d.root_task_name,
  d.subsystem_name,
  d.resp_unit,
  d.resp_person,

  s.seq_no AS payment_seq,
  s.payment_node_name,
  s.payment_condition,
  s.payment_ratio_pct,
  d.contract_amount AS contract_amount,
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
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM stg s
LEFT JOIN d ON d.task_no = s.task_no
