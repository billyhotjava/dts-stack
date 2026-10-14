{{ config(materialized='table', tags=['project-management-v3', 'biz', 'dwd', 'eqp']) }}

-- 设备采购项目台账：每行一个设备（含 一 / （一） / 1 / 4.1 各层级）。
-- 层级按"父设备编号"还原，最多支持 4 级（客户表现状为 3~4 级）；超过 4 级时 level_no 为 NULL 并由测试拦截。
-- 金额（万元）只在叶子设备上统计：上级行即便填写金额也视为汇总值，不参与合计，避免重复计数。
-- 未付款金额：表中已填按填报值；未填按 合同金额 − 已付款金额 补算。

-- 物化时 ODS 源定义由平台按计划源绑定生成（models/_dts_import_sources.yml）；包内 eqp_sources.yml 只作字段契约。
-- 设备层级（eqp_dev_*）：biz_dwd_eqp_device / _milestone / _payment 三处内联同一段 CTE，修改时三处同步。
WITH eqp_dev_base AS (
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
  concat('eqp_device:', t.device_no) AS device_id,
  t.device_no,
  t.parent_device_no,
  t.seq_no,
  t.device_name,
  t.level_no,
  CASE t.level_no WHEN 1 THEN '设备类别' WHEN 2 THEN '分系统' WHEN 3 THEN '设备' WHEN 4 THEN '子设备' END AS level_label,
  (t.child_cnt = 0) AS is_leaf,
  -- 一级（重大项目）与二级（分系统）归属，供分层甘特与筛选使用
  t.root_device_no,
  t.root_device_name,
  t.subsystem_no,
  t.subsystem_name,
  t.p1_name AS parent_device_name,
  concat_ws(' / ', t.p3_name, t.p2_name, t.p1_name, t.device_name) AS device_path,
  t.source_row_num AS display_order,

  t.resp_unit,
  t.resp_person,
  t.capability_deadline,
  CASE WHEN t.capability_deadline IS NULL THEN NULL ELSE (t.capability_deadline - current_date)::int END AS days_to_deadline,

  CASE WHEN t.child_cnt = 0 THEN t.approved_amount END AS approved_amount,
  CASE WHEN t.child_cnt = 0 THEN t.contract_amount END AS contract_amount,
  CASE WHEN t.child_cnt = 0 THEN COALESCE(t.paid_amount, 0) END AS paid_amount,
  CASE WHEN t.child_cnt = 0 THEN COALESCE(t.unpaid_amount, t.contract_amount - COALESCE(t.paid_amount, 0)) END AS unpaid_amount,
  CASE WHEN t.child_cnt = 0 THEN COALESCE(t.deduction_amount, 0) END AS deduction_amount,
  (t.child_cnt = 0 AND t.unpaid_amount IS NULL AND t.contract_amount IS NOT NULL) AS is_unpaid_derived,
  CASE
    WHEN t.child_cnt > 0 OR COALESCE(t.contract_amount, 0) = 0 THEN NULL
    ELSE round(COALESCE(t.paid_amount, 0) / t.contract_amount * 100, 2)
  END AS payment_rate,
  CASE
    WHEN t.child_cnt > 0 OR COALESCE(t.approved_amount, 0) = 0 OR t.contract_amount IS NULL THEN NULL
    ELSE round(t.contract_amount / t.approved_amount * 100, 2)
  END AS contract_to_approved_rate,

  t.source_row_id,
  t.source_table,
  t.source_system,
  t.imported_at AS source_imported_at,
  now() AS etl_time
FROM eqp_dev_tree t
