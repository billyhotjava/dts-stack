{{ config(materialized='view', tags=['equipment-v1', 'biz', 'ads', 'eqp']) }}

-- 设备采购跟踪台账（应用视图）：每行一个任务（设备编号即任务编号），覆盖 一 / （一） / 1 / 4.1 全部层级，按原表顺序排列。
-- 金额与静态节点计数取自 biz_dws_eqp_task_rollup：从最小节点开始逐级累加到上级（本任务 + 全部下级）。
-- 距后墙天数、逾期/临期节点数、健康状态与 7 个节点状态在查询时按数据源当天日期（CURRENT_DATE）实时计算，避免跨天后状态滞后。
-- 7 个节点各给出本任务自己的计划完成/实际完成时间和状态（不需要的节点状态为"不需要"），直接支撑大屏"跟踪明细"表与客户原始表对照。
-- 健康状态：子树有逾期未完成节点或已过后墙时间未验收 → 红；有临期或逾期完成节点 → 黄；其余 → 绿。
-- 数据问题（节点数据异常、上级填报金额与下级汇总不一致、下级后墙晚于上级）单独标出，不影响健康状态。

WITH d AS (
  SELECT * FROM {{ ref('biz_dwd_eqp_device') }}
),
r AS (
  SELECT * FROM {{ ref('biz_dws_eqp_task_rollup') }}
),
ms_scored AS (
  SELECT
    m.task_no,
    m.milestone_code,
    m.milestone_label,
    m.milestone_seq,
    m.plan_finish_date,
    m.actual_finish_date,
    m.is_completed,
    m.is_next_milestone,
    CASE
      WHEN m.plan_finish_date IS NULL AND m.actual_finish_date IS NOT NULL THEN 'DATA_ERROR'
      WHEN m.plan_finish_date IS NULL THEN 'NOT_REQUIRED'
      WHEN m.actual_finish_date IS NOT NULL AND m.actual_finish_date <= m.plan_finish_date THEN 'DONE_ON_TIME'
      WHEN m.actual_finish_date IS NOT NULL THEN 'DONE_LATE'
      WHEN m.plan_finish_date < current_date THEN 'OVERDUE'
      WHEN m.plan_finish_date <= current_date + 30 THEN 'DUE_SOON'
      ELSE 'PENDING'
    END AS status_code
  FROM {{ ref('biz_dwd_eqp_milestone') }} m
),
ms_live AS (
  SELECT
    m.task_no,
    m.milestone_code,
    m.milestone_label,
    m.milestone_seq,
    m.plan_finish_date,
    m.actual_finish_date,
    m.is_completed,
    m.is_next_milestone,
    m.status_code,
    st.label AS status_label
  FROM ms_scored m
  JOIN {{ ref('dim_eqp_milestone_status') }} st ON st.code = m.status_code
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
  FROM ms_live m
  GROUP BY m.task_no
),
ms_task_live AS (
  SELECT
    m.task_no,
    sum(CASE WHEN m.status_code = 'OVERDUE' THEN 1 ELSE 0 END) AS overdue_milestone_cnt,
    sum(CASE WHEN m.status_code = 'DUE_SOON' THEN 1 ELSE 0 END) AS due_soon_milestone_cnt
  FROM ms_live m
  GROUP BY m.task_no
),
subtree_live AS (
  SELECT
    a.task_no,
    sum(COALESCE(ml.overdue_milestone_cnt, 0))::numeric AS overdue_milestone_cnt,
    sum(COALESCE(ml.due_soon_milestone_cnt, 0))::numeric AS due_soon_milestone_cnt
  FROM d a
  JOIN d member ON a.task_path IS NOT NULL
    AND member.task_path IS NOT NULL
    AND substr(member.task_path, 1, length(a.task_path)) = a.task_path
  LEFT JOIN ms_task_live ml ON ml.task_no = member.task_no
  GROUP BY a.task_no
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
  CASE WHEN d.capability_deadline IS NULL THEN NULL ELSE (d.capability_deadline - current_date)::int END AS days_to_deadline,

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
  COALESCE(sl.overdue_milestone_cnt, 0)::numeric AS overdue_milestone_cnt,
  COALESCE(sl.due_soon_milestone_cnt, 0)::numeric AS due_soon_milestone_cnt,
  COALESCE(r.done_late_milestone_cnt, 0) AS done_late_milestone_cnt,
  COALESCE(r.data_error_milestone_cnt, 0) AS data_error_milestone_cnt,
  r.milestone_progress_rate,
  stage.last_done_milestone_label AS current_stage_label,
  ms.next_milestone_label,
  ms.next_milestone_plan_date,
  CASE
    WHEN COALESCE(sl.overdue_milestone_cnt, 0) > 0 THEN 'RED'
    WHEN d.is_leaf AND d.capability_deadline < current_date AND COALESCE(ms.is_accepted_flag, 0) = 0 THEN 'RED'
    WHEN COALESCE(sl.due_soon_milestone_cnt, 0) + COALESCE(r.done_late_milestone_cnt, 0) > 0 THEN 'AMBER'
    ELSE 'GREEN'
  END::text AS health_code,
  CASE
    WHEN COALESCE(sl.overdue_milestone_cnt, 0) > 0 THEN '滞后'
    WHEN d.is_leaf AND d.capability_deadline < current_date AND COALESCE(ms.is_accepted_flag, 0) = 0 THEN '滞后'
    WHEN COALESCE(sl.due_soon_milestone_cnt, 0) + COALESCE(r.done_late_milestone_cnt, 0) > 0 THEN '关注'
    ELSE '正常'
  END::text AS health_label,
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
LEFT JOIN subtree_live sl ON sl.task_no = d.task_no
LEFT JOIN stage ON stage.task_no = d.task_no
