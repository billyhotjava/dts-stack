{{ config(materialized='view', tags=['equipment-v1', 'biz', 'ads', 'eqp']) }}

-- 设备采购 KPI（应用视图，按查询当天实时计算）：全部（ALL）与每个一级任务各一行。
-- 金额与节点计数取一级任务的逐级汇总值（全部 = 各一级任务之和），与跟踪台账上级行口径一致；
-- 任务数只计叶子任务；金额单位万元；节点完成率 = 已完成节点 ÷ 需要的节点。

WITH board AS (
  SELECT * FROM {{ ref('biz_ads_eqp_tracking_board') }}
),
roots AS (
  SELECT 'ALL' AS scope_code, '全部任务' AS scope_label, b.* FROM board b WHERE b.level_no = 1
  UNION ALL
  SELECT b.root_task_no, b.root_task_name, b.* FROM board b WHERE b.level_no = 1
),
leaves AS (
  SELECT 'ALL' AS scope_code, b.* FROM board b WHERE b.is_leaf
  UNION ALL
  SELECT b.root_task_no, b.* FROM board b WHERE b.is_leaf
),
amounts AS (
  SELECT
    r.scope_code,
    max(r.scope_label) AS scope_label,
    sum(r.planned_milestone_cnt) AS planned_milestone_cnt,
    sum(r.completed_milestone_cnt) AS completed_milestone_cnt,
    sum(r.overdue_milestone_cnt) AS overdue_milestone_cnt,
    sum(r.due_soon_milestone_cnt) AS due_soon_milestone_cnt,
    sum(r.done_late_milestone_cnt) AS done_late_milestone_cnt,
    COALESCE(sum(r.approved_amount), 0) AS approved_amount,
    COALESCE(sum(r.contract_amount), 0) AS contract_amount,
    COALESCE(sum(r.paid_amount), 0) AS paid_amount,
    COALESCE(sum(r.unpaid_amount), 0) AS unpaid_amount,
    COALESCE(sum(r.deduction_amount), 0) AS deduction_amount
  FROM roots r
  GROUP BY r.scope_code
),
counts AS (
  SELECT
    l.scope_code,
    count(*) AS task_cnt,
    sum(CASE WHEN l.contract_actual_date IS NOT NULL THEN 1 ELSE 0 END) AS contract_signed_cnt,
    sum(CASE WHEN l.arrival_actual_date IS NOT NULL THEN 1 ELSE 0 END) AS arrived_cnt,
    sum(CASE WHEN l.accept_actual_date IS NOT NULL THEN 1 ELSE 0 END) AS accepted_cnt,
    sum(CASE WHEN l.archive_actual_date IS NOT NULL THEN 1 ELSE 0 END) AS archived_cnt,
    sum(CASE WHEN l.health_code = 'RED' THEN 1 ELSE 0 END) AS lagging_task_cnt,
    sum(CASE WHEN l.health_code = 'AMBER' THEN 1 ELSE 0 END) AS watch_task_cnt
  FROM leaves l
  GROUP BY l.scope_code
)

SELECT
  a.scope_code,
  a.scope_label,
  COALESCE(c.task_cnt, 0) AS task_cnt,
  COALESCE(c.contract_signed_cnt, 0) AS contract_signed_cnt,
  COALESCE(c.arrived_cnt, 0) AS arrived_cnt,
  COALESCE(c.accepted_cnt, 0) AS accepted_cnt,
  COALESCE(c.archived_cnt, 0) AS archived_cnt,
  COALESCE(c.lagging_task_cnt, 0) AS lagging_task_cnt,
  COALESCE(c.watch_task_cnt, 0) AS watch_task_cnt,
  a.planned_milestone_cnt,
  a.completed_milestone_cnt,
  a.overdue_milestone_cnt,
  a.due_soon_milestone_cnt,
  a.approved_amount,
  a.contract_amount,
  a.paid_amount,
  a.unpaid_amount,
  a.deduction_amount,
  CASE WHEN a.contract_amount = 0 THEN NULL
       ELSE round(a.paid_amount / a.contract_amount * 100, 2) END AS payment_rate,
  CASE WHEN COALESCE(c.task_cnt, 0) = 0 THEN NULL
       ELSE round(c.contract_signed_cnt::numeric / c.task_cnt * 100, 1) END AS contract_sign_rate,
  CASE WHEN a.planned_milestone_cnt = 0 THEN NULL
       ELSE round(a.completed_milestone_cnt::numeric / a.planned_milestone_cnt * 100, 1) END AS milestone_progress_rate,
  CASE WHEN a.completed_milestone_cnt = 0 THEN NULL
       ELSE round((a.completed_milestone_cnt - a.done_late_milestone_cnt)::numeric / a.completed_milestone_cnt * 100, 1) END AS on_time_completion_rate,
  current_date AS as_of_date
FROM amounts a
LEFT JOIN counts c ON c.scope_code = a.scope_code
