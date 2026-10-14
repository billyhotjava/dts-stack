{{ config(materialized='table', tags=['project-management-v3', 'biz', 'ads', 'eqp']) }}

-- 设备采购 KPI（应用表）：全部（ALL）与每个一级设备各一行。
-- 设备数只计叶子设备；金额单位万元；节点完成率 = 已完成节点 ÷ 已排计划节点。

WITH leaf AS (
  SELECT * FROM {{ ref('biz_ads_eqp_tracking_board') }}
  WHERE is_leaf
),
scoped AS (
  SELECT 'ALL' AS scope_code, '全部设备' AS scope_label, l.* FROM leaf l
  UNION ALL
  SELECT l.root_device_no, l.root_device_name, l.* FROM leaf l
)

SELECT
  s.scope_code,
  max(s.scope_label) AS scope_label,
  count(*) AS device_cnt,
  sum(CASE WHEN s.contract_actual_date IS NOT NULL THEN 1 ELSE 0 END) AS contract_signed_cnt,
  sum(CASE WHEN s.arrival_actual_date IS NOT NULL THEN 1 ELSE 0 END) AS arrived_cnt,
  sum(CASE WHEN s.accept_actual_date IS NOT NULL THEN 1 ELSE 0 END) AS accepted_cnt,
  sum(CASE WHEN s.archive_actual_date IS NOT NULL THEN 1 ELSE 0 END) AS archived_cnt,
  sum(CASE WHEN s.health_code = 'RED' THEN 1 ELSE 0 END) AS lagging_device_cnt,
  sum(CASE WHEN s.health_code = 'AMBER' THEN 1 ELSE 0 END) AS watch_device_cnt,
  sum(s.planned_milestone_cnt) AS planned_milestone_cnt,
  sum(s.completed_milestone_cnt) AS completed_milestone_cnt,
  sum(s.overdue_milestone_cnt) AS overdue_milestone_cnt,
  sum(s.due_soon_milestone_cnt) AS due_soon_milestone_cnt,
  COALESCE(sum(s.approved_amount), 0) AS approved_amount,
  COALESCE(sum(s.contract_amount), 0) AS contract_amount,
  COALESCE(sum(s.paid_amount), 0) AS paid_amount,
  COALESCE(sum(s.unpaid_amount), 0) AS unpaid_amount,
  COALESCE(sum(s.deduction_amount), 0) AS deduction_amount,
  CASE WHEN COALESCE(sum(s.contract_amount), 0) = 0 THEN NULL
       ELSE round(sum(s.paid_amount) / sum(s.contract_amount) * 100, 2) END AS payment_rate,
  round(sum(CASE WHEN s.contract_actual_date IS NOT NULL THEN 1 ELSE 0 END)::numeric / count(*) * 100, 1) AS contract_sign_rate,
  CASE WHEN sum(s.planned_milestone_cnt) = 0 THEN NULL
       ELSE round(sum(s.completed_milestone_cnt)::numeric / sum(s.planned_milestone_cnt) * 100, 1) END AS milestone_progress_rate,
  CASE WHEN sum(s.completed_milestone_cnt) = 0 THEN NULL
       ELSE round((sum(s.completed_milestone_cnt) - sum(s.done_late_milestone_cnt))::numeric / sum(s.completed_milestone_cnt) * 100, 1) END AS on_time_completion_rate,
  current_date AS as_of_date
FROM scoped s
GROUP BY s.scope_code
