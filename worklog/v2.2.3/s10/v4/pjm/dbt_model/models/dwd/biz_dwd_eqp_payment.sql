{{ config(materialized='table', tags=['project-management-v3', 'biz', 'dwd', 'eqp']) }}

-- 设备采购付款事实表：每行一个设备的一个付款节点。
-- 计划付款金额 = 合同金额 × 付款比例；合同未签（合同金额为空）时金额为空、仅保留比例与日期。
-- 状态：已付 / 逾期未付（计划日期已过）/ 待付。

-- 物化时 ODS 源定义由平台按计划源绑定生成（models/_dts_import_sources.yml）；包内 eqp_sources.yml 只作字段契约。
-- 设备层级（eqp_dev_*）：biz_dwd_eqp_device / _milestone / _payment 三处内联同一段 CTE，修改时三处同步。
WITH stg AS (
  SELECT * FROM {{ ref('stg_eqp__payment_plan') }}
  WHERE device_no IS NOT NULL
),
eqp_dev_base AS (
  SELECT * FROM {{ ref('stg_eqp__project_info') }}
  WHERE device_no IS NOT NULL
),
eqp_dev_children AS (
  SELECT parent_device_no, count(*) AS child_cnt
  FROM eqp_dev_base
  WHERE parent_device_no IS NOT NULL
  GROUP BY parent_device_no
),
eqp_dev_levels AS (
  SELECT
    d.*,
    p1.device_no AS p1_no, p1.device_name AS p1_name,
    p2.device_no AS p2_no, p2.device_name AS p2_name,
    p3.device_no AS p3_no, p3.device_name AS p3_name,
    CASE
      WHEN d.parent_device_no IS NULL THEN 1
      WHEN p1.parent_device_no IS NULL THEN 2
      WHEN p2.parent_device_no IS NULL THEN 3
      WHEN p3.parent_device_no IS NULL THEN 4
    END AS level_no,
    COALESCE(ch.child_cnt, 0) AS child_cnt
  FROM eqp_dev_base d
  LEFT JOIN eqp_dev_children ch ON ch.parent_device_no = d.device_no
  LEFT JOIN eqp_dev_base p1 ON p1.device_no = d.parent_device_no
  LEFT JOIN eqp_dev_base p2 ON p2.device_no = p1.parent_device_no
  LEFT JOIN eqp_dev_base p3 ON p3.device_no = p2.parent_device_no
),
eqp_dev_tree AS (
  SELECT
    l.*,
    CASE l.level_no WHEN 1 THEN l.device_no WHEN 2 THEN l.p1_no WHEN 3 THEN l.p2_no WHEN 4 THEN l.p3_no END AS root_device_no,
    CASE l.level_no WHEN 1 THEN l.device_name WHEN 2 THEN l.p1_name WHEN 3 THEN l.p2_name WHEN 4 THEN l.p3_name END AS root_device_name,
    CASE l.level_no WHEN 1 THEN NULL WHEN 2 THEN l.device_no WHEN 3 THEN l.p1_no WHEN 4 THEN l.p2_no END AS subsystem_no,
    CASE l.level_no WHEN 1 THEN NULL WHEN 2 THEN l.device_name WHEN 3 THEN l.p1_name WHEN 4 THEN l.p2_name END AS subsystem_name,
    CASE WHEN l.child_cnt = 0 THEN l.contract_amount END AS leaf_contract_amount
  FROM eqp_dev_levels l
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
  d.leaf_contract_amount AS contract_amount,
  CASE WHEN d.leaf_contract_amount IS NULL OR s.payment_ratio_pct IS NULL THEN NULL
       ELSE round(d.leaf_contract_amount * s.payment_ratio_pct / 100, 2) END AS plan_payment_amount,
  CASE WHEN s.actual_payment_date IS NULL OR d.leaf_contract_amount IS NULL OR s.payment_ratio_pct IS NULL THEN 0
       ELSE round(d.leaf_contract_amount * s.payment_ratio_pct / 100, 2) END AS actual_payment_amount,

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
LEFT JOIN eqp_dev_tree d ON d.device_no = s.device_no
