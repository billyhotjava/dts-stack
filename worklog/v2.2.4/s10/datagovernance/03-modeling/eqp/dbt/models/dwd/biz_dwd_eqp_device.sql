{{ config(materialized='table', tags=['equipment-v1', 'biz', 'dwd', 'eqp']) }}

-- 设备采购任务台账：每行一个任务（设备编号即任务编号），含 一 / （一） / 1 / 4.1 各层级，层级取自 stg_eqp__project_info。
-- 金额（万元）为各任务自己的填报值，上级行没填就是空；逐级汇总（从最小节点累加到上级）在 biz_dws_eqp_task_rollup。
-- 未付款金额：已填按填报值；未填但有合同金额时按 合同金额 − 已付款金额 补算（客户样例中扣款不冲减未付款）。
-- 后墙时间不可加总，各层保留自己的填报值；下级晚于上级时标记 is_deadline_after_parent，由测试告警。

WITH t AS (
  SELECT * FROM {{ ref('stg_eqp__project_info') }}
  WHERE task_no IS NOT NULL
)

SELECT
  concat('eqp_task:', t.task_no) AS task_id,
  t.task_no,
  t.parent_task_no,
  t.seq_no,
  t.task_name,
  t.level_no,
  CASE t.level_no WHEN 1 THEN '设备类别' WHEN 2 THEN '分系统' WHEN 3 THEN '设备' ELSE '子设备' END AS level_label,
  t.is_leaf,
  t.child_cnt,
  t.task_path,
  t.task_name_path,
  -- 一级（重大项目）与二级（分系统）归属，供分层甘特与筛选使用
  t.root_task_no,
  t.root_task_name,
  t.subsystem_no,
  t.subsystem_name,
  t.parent_task_name,
  t.source_row_num AS display_order,

  t.resp_unit,
  t.resp_person,
  t.capability_deadline,
  CASE WHEN t.capability_deadline IS NULL THEN NULL ELSE (t.capability_deadline - current_date)::int END AS days_to_deadline,
  p.capability_deadline AS parent_capability_deadline,
  COALESCE(t.capability_deadline > p.capability_deadline, false) AS is_deadline_after_parent,

  t.approved_amount,
  t.contract_amount,
  t.paid_amount,
  CASE WHEN t.unpaid_amount IS NOT NULL THEN t.unpaid_amount
       WHEN t.contract_amount IS NOT NULL THEN t.contract_amount - COALESCE(t.paid_amount, 0) END AS unpaid_amount,
  t.deduction_amount,
  (t.unpaid_amount IS NULL AND t.contract_amount IS NOT NULL) AS is_unpaid_derived,
  CASE WHEN COALESCE(t.contract_amount, 0) = 0 THEN NULL
       ELSE round(COALESCE(t.paid_amount, 0) / t.contract_amount * 100, 2) END AS payment_rate,
  CASE WHEN COALESCE(t.approved_amount, 0) = 0 OR t.contract_amount IS NULL THEN NULL
       ELSE round(t.contract_amount / t.approved_amount * 100, 2) END AS contract_to_approved_rate,

  t.source_row_id,
  t.source_table,
  t.source_system,
  t.imported_at AS source_imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM t
LEFT JOIN t p ON p.task_no = t.parent_task_no
