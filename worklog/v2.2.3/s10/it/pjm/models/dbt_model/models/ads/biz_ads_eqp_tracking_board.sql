{{ config(materialized='table', tags=['project-management-v3', 'biz', 'ads', 'eqp']) }}

-- 设备采购跟踪台账（应用表）：每行一个任务（设备编号即任务编号），覆盖 一 / （一） / 1 / 4.1 全部层级，按原表顺序排列。
-- 金额与节点计数取自 biz_dws_eqp_task_rollup：从最小节点开始逐级累加到上级（本任务 + 全部下级）。
-- 7 个节点各给出本任务自己的计划完成/实际完成时间和状态（不需要的节点状态为"不需要"），直接支撑大屏"跟踪明细"表与客户原始表对照。
-- 健康状态：子树有逾期未完成节点或已过后墙时间未验收 → 红；有临期或逾期完成节点 → 黄；其余 → 绿。
-- 数据问题（节点数据异常、上级填报金额与下级汇总不一致、下级后墙晚于上级）单独标出，不影响健康状态。

WITH d AS (
  SELECT * FROM {{ ref('biz_dwd_eqp_device') }}
),
r AS (
  SELECT * FROM {{ ref('biz_dws_eqp_task_rollup') }}
),
ms AS (
  SELECT
    m.task_no,
    max(CASE WHEN m.is_completed THEN m.milestone_seq END) AS last_done_seq,
    max(CASE WHEN m.is_next_milestone THEN m.milestone_label END) AS next_milestone_label,
    max(CASE WHEN m.is_next_milestone THEN m.plan_finish_date END) AS next_milestone_plan_date,
    max(CASE WHEN m.milestone_code = 'ACCEPT' AND m.is_completed THEN 1 ELSE 0 END) AS is_accepted_flag,
    max(CASE WHEN m.milestone_code = 'PUBLISH' THEN m.plan_finish_date END) AS publish_plan_date,
    max(CASE WHEN m.milestone_code = 'PUBLISH' THEN m.actual_finish_date END) AS publish_actual_date,
    max(CASE WHEN m.milestone_code = 'PUBLISH' THEN m.status_label END) AS publish_status,
    max(CASE WHEN m.milestone_code = 'BID' THEN m.plan_finish_date END) AS bid_plan_date,
    max(CASE WHEN m.milestone_code = 'BID' THEN m.actual_finish_date END) AS bid_actual_date,
    max(CASE WHEN m.milestone_code = 'BID' THEN m.status_label END) AS bid_status,
    max(CASE WHEN m.milestone_code = 'CONTRACT' THEN m.plan_finish_date END) AS contract_plan_date,
    max(CASE WHEN m.milestone_code = 'CONTRACT' THEN m.actual_finish_date END) AS contract_actual_date,
    max(CASE WHEN m.milestone_code = 'CONTRACT' THEN m.status_label END) AS contract_status,
    max(CASE WHEN m.milestone_code = 'ARRIVAL' THEN m.plan_finish_date END) AS arrival_plan_date,
    max(CASE WHEN m.milestone_code = 'ARRIVAL' THEN m.actual_finish_date END) AS arrival_actual_date,
    max(CASE WHEN m.milestone_code = 'ARRIVAL' THEN m.status_label END) AS arrival_status,
    max(CASE WHEN m.milestone_code = 'TEST' THEN m.plan_finish_date END) AS test_plan_date,
    max(CASE WHEN m.milestone_code = 'TEST' THEN m.actual_finish_date END) AS test_actual_date,
    max(CASE WHEN m.milestone_code = 'TEST' THEN m.status_label END) AS test_status,
    max(CASE WHEN m.milestone_code = 'ACCEPT' THEN m.plan_finish_date END) AS accept_plan_date,
    max(CASE WHEN m.milestone_code = 'ACCEPT' THEN m.actual_finish_date END) AS accept_actual_date,
    max(CASE WHEN m.milestone_code = 'ACCEPT' THEN m.status_label END) AS accept_status,
    max(CASE WHEN m.milestone_code = 'ARCHIVE' THEN m.plan_finish_date END) AS archive_plan_date,
    max(CASE WHEN m.milestone_code = 'ARCHIVE' THEN m.actual_finish_date END) AS archive_actual_date,
    max(CASE WHEN m.milestone_code = 'ARCHIVE' THEN m.status_label END) AS archive_status
  FROM {{ ref('biz_dwd_eqp_milestone') }} m
  GROUP BY m.task_no
),
stage AS (
  SELECT ms.task_no, md.label AS last_done_milestone_label
  FROM ms
  JOIN {{ ref('dim_eqp_milestone') }} md ON md.milestone_seq = ms.last_done_seq
)

SELECT
  d.task_id,
  d.task_no,
  d.parent_task_no,
  d.seq_no,
  d.task_name,
  d.level_no,
  d.level_label,
  d.is_leaf,
  d.task_path,
  d.task_name_path,
  d.root_task_no,
  d.root_task_name,
  d.subsystem_no,
  d.subsystem_name,
  d.display_order,
  d.resp_unit,
  d.resp_person,
  d.capability_deadline,
  d.days_to_deadline,

  COALESCE(r.leaf_task_cnt, 0) AS leaf_task_cnt,
  r.approved_amount,
  r.contract_amount,
  r.paid_amount,
  r.unpaid_amount,
  r.deduction_amount,
  r.payment_rate,
  r.approved_contrib,
  r.contract_contrib,
  r.paid_contrib,
  r.unpaid_contrib,
  r.deduction_contrib,

  COALESCE(r.planned_milestone_cnt, 0) AS planned_milestone_cnt,
  COALESCE(r.completed_milestone_cnt, 0) AS completed_milestone_cnt,
  COALESCE(r.overdue_milestone_cnt, 0) AS overdue_milestone_cnt,
  COALESCE(r.due_soon_milestone_cnt, 0) AS due_soon_milestone_cnt,
  COALESCE(r.done_late_milestone_cnt, 0) AS done_late_milestone_cnt,
  COALESCE(r.data_error_milestone_cnt, 0) AS data_error_milestone_cnt,
  r.milestone_progress_rate,
  stage.last_done_milestone_label AS current_stage_label,
  ms.next_milestone_label,
  ms.next_milestone_plan_date,
  CASE
    WHEN COALESCE(r.overdue_milestone_cnt, 0) > 0 THEN 'RED'
    WHEN d.is_leaf AND d.days_to_deadline < 0 AND COALESCE(ms.is_accepted_flag, 0) = 0 THEN 'RED'
    WHEN COALESCE(r.due_soon_milestone_cnt, 0) + COALESCE(r.done_late_milestone_cnt, 0) > 0 THEN 'AMBER'
    ELSE 'GREEN'
  END AS health_code,
  CASE
    WHEN COALESCE(r.overdue_milestone_cnt, 0) > 0 THEN '滞后'
    WHEN d.is_leaf AND d.days_to_deadline < 0 AND COALESCE(ms.is_accepted_flag, 0) = 0 THEN '滞后'
    WHEN COALESCE(r.due_soon_milestone_cnt, 0) + COALESCE(r.done_late_milestone_cnt, 0) > 0 THEN '关注'
    ELSE '正常'
  END AS health_label,
  COALESCE(r.has_amount_conflict, false) AS has_amount_conflict,
  d.is_deadline_after_parent,
  (COALESCE(r.data_error_milestone_cnt, 0) > 0 OR COALESCE(r.has_amount_conflict, false) OR d.is_deadline_after_parent) AS has_data_issue,

  ms.publish_plan_date,
  ms.publish_actual_date,
  ms.publish_status,
  ms.bid_plan_date,
  ms.bid_actual_date,
  ms.bid_status,
  ms.contract_plan_date,
  ms.contract_actual_date,
  ms.contract_status,
  ms.arrival_plan_date,
  ms.arrival_actual_date,
  ms.arrival_status,
  ms.test_plan_date,
  ms.test_actual_date,
  ms.test_status,
  ms.accept_plan_date,
  ms.accept_actual_date,
  ms.accept_status,
  ms.archive_plan_date,
  ms.archive_actual_date,
  ms.archive_status,

  current_date AS as_of_date
FROM d
LEFT JOIN r ON r.task_no = d.task_no
LEFT JOIN ms ON ms.task_no = d.task_no
LEFT JOIN stage ON stage.task_no = d.task_no
