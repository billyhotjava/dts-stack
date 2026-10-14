{{ config(materialized='table', tags=['project-management-v3', 'biz', 'ads', 'eqp']) }}

-- 设备采购跟踪台账（应用表）：每行一个设备，覆盖 一 / （一） / 1 / 4.1 全部层级，按原表顺序排列。
-- 叶子设备：金额取自身；上级行：金额与节点计数为下属叶子设备合计。
-- 7 个节点各给出计划/实际时间和状态，直接支撑大屏"跟踪明细"表与客户原始表对照。
-- 健康状态：有逾期未完成节点或已过后墙时间未验收 → 红；有临期或逾期完成节点 → 黄；其余 → 绿。

WITH d AS (
  SELECT * FROM {{ ref('biz_dwd_eqp_device') }}
),
ms AS (
  SELECT
    m.device_no,
    count(CASE WHEN m.status_code <> 'UNPLANNED' THEN 1 END) AS planned_milestone_cnt,
    sum(CASE WHEN m.is_completed THEN 1 ELSE 0 END) AS completed_milestone_cnt,
    sum(CASE WHEN m.status_code = 'OVERDUE' THEN 1 ELSE 0 END) AS overdue_milestone_cnt,
    sum(CASE WHEN m.status_code = 'DUE_SOON' THEN 1 ELSE 0 END) AS due_soon_milestone_cnt,
    sum(CASE WHEN m.status_code = 'DONE_LATE' THEN 1 ELSE 0 END) AS done_late_milestone_cnt,
    max(CASE WHEN m.is_completed THEN m.milestone_seq END) AS last_done_seq,
    max(CASE WHEN m.is_next_milestone THEN m.milestone_label END) AS next_milestone_label,
    max(CASE WHEN m.is_next_milestone THEN m.plan_date END) AS next_milestone_plan_date,
    max(CASE WHEN m.milestone_code = 'ACCEPT' AND m.is_completed THEN 1 ELSE 0 END) AS is_accepted_flag,
    max(CASE WHEN m.milestone_code = 'PUBLISH' THEN m.plan_date END) AS publish_plan_date,
    max(CASE WHEN m.milestone_code = 'PUBLISH' THEN m.actual_date END) AS publish_actual_date,
    max(CASE WHEN m.milestone_code = 'PUBLISH' THEN m.status_label END) AS publish_status,
    max(CASE WHEN m.milestone_code = 'BID' THEN m.plan_date END) AS bid_plan_date,
    max(CASE WHEN m.milestone_code = 'BID' THEN m.actual_date END) AS bid_actual_date,
    max(CASE WHEN m.milestone_code = 'BID' THEN m.status_label END) AS bid_status,
    max(CASE WHEN m.milestone_code = 'CONTRACT' THEN m.plan_date END) AS contract_plan_date,
    max(CASE WHEN m.milestone_code = 'CONTRACT' THEN m.actual_date END) AS contract_actual_date,
    max(CASE WHEN m.milestone_code = 'CONTRACT' THEN m.status_label END) AS contract_status,
    max(CASE WHEN m.milestone_code = 'ARRIVAL' THEN m.plan_date END) AS arrival_plan_date,
    max(CASE WHEN m.milestone_code = 'ARRIVAL' THEN m.actual_date END) AS arrival_actual_date,
    max(CASE WHEN m.milestone_code = 'ARRIVAL' THEN m.status_label END) AS arrival_status,
    max(CASE WHEN m.milestone_code = 'TEST' THEN m.plan_date END) AS test_plan_date,
    max(CASE WHEN m.milestone_code = 'TEST' THEN m.actual_date END) AS test_actual_date,
    max(CASE WHEN m.milestone_code = 'TEST' THEN m.status_label END) AS test_status,
    max(CASE WHEN m.milestone_code = 'ACCEPT' THEN m.plan_date END) AS accept_plan_date,
    max(CASE WHEN m.milestone_code = 'ACCEPT' THEN m.actual_date END) AS accept_actual_date,
    max(CASE WHEN m.milestone_code = 'ACCEPT' THEN m.status_label END) AS accept_status,
    max(CASE WHEN m.milestone_code = 'ARCHIVE' THEN m.plan_date END) AS archive_plan_date,
    max(CASE WHEN m.milestone_code = 'ARCHIVE' THEN m.actual_date END) AS archive_actual_date,
    max(CASE WHEN m.milestone_code = 'ARCHIVE' THEN m.status_label END) AS archive_status
  FROM {{ ref('biz_dwd_eqp_milestone') }} m
  GROUP BY m.device_no
),
leaf AS (
  SELECT d.*, ms.planned_milestone_cnt, ms.completed_milestone_cnt, ms.overdue_milestone_cnt,
         ms.due_soon_milestone_cnt, ms.done_late_milestone_cnt
  FROM d
  LEFT JOIN ms ON ms.device_no = d.device_no
  WHERE d.is_leaf
),
rollup AS (
  SELECT
    p.device_no,
    count(l.device_no) AS leaf_device_cnt,
    sum(l.approved_amount) AS approved_amount,
    sum(l.contract_amount) AS contract_amount,
    sum(l.paid_amount) AS paid_amount,
    sum(l.unpaid_amount) AS unpaid_amount,
    sum(l.deduction_amount) AS deduction_amount,
    sum(COALESCE(l.planned_milestone_cnt, 0)) AS planned_milestone_cnt,
    sum(COALESCE(l.completed_milestone_cnt, 0)) AS completed_milestone_cnt,
    sum(COALESCE(l.overdue_milestone_cnt, 0)) AS overdue_milestone_cnt,
    sum(COALESCE(l.due_soon_milestone_cnt, 0)) AS due_soon_milestone_cnt,
    sum(COALESCE(l.done_late_milestone_cnt, 0)) AS done_late_milestone_cnt
  FROM d p
  JOIN leaf l
    ON l.device_no = p.device_no
    OR (NOT p.is_leaf AND (l.root_device_no = p.device_no OR l.subsystem_no = p.device_no OR l.parent_device_no = p.device_no))
  GROUP BY p.device_no
),
stage AS (
  SELECT ms.device_no, md.label AS last_done_milestone_label
  FROM ms
  JOIN {{ ref('dim_eqp_milestone') }} md ON md.milestone_seq = ms.last_done_seq
)

SELECT
  d.device_id,
  d.device_no,
  d.parent_device_no,
  d.seq_no,
  d.device_name,
  d.level_no,
  d.level_label,
  d.is_leaf,
  d.root_device_no,
  d.root_device_name,
  d.subsystem_no,
  d.subsystem_name,
  d.device_path,
  d.display_order,
  d.resp_unit,
  d.resp_person,
  d.capability_deadline,
  d.days_to_deadline,

  COALESCE(r.leaf_device_cnt, 0) AS leaf_device_cnt,
  r.approved_amount,
  r.contract_amount,
  r.paid_amount,
  r.unpaid_amount,
  r.deduction_amount,
  CASE WHEN COALESCE(r.contract_amount, 0) = 0 THEN NULL ELSE round(r.paid_amount / r.contract_amount * 100, 2) END AS payment_rate,

  COALESCE(r.planned_milestone_cnt, 0) AS planned_milestone_cnt,
  COALESCE(r.completed_milestone_cnt, 0) AS completed_milestone_cnt,
  COALESCE(r.overdue_milestone_cnt, 0) AS overdue_milestone_cnt,
  COALESCE(r.due_soon_milestone_cnt, 0) AS due_soon_milestone_cnt,
  COALESCE(r.done_late_milestone_cnt, 0) AS done_late_milestone_cnt,
  CASE WHEN COALESCE(r.planned_milestone_cnt, 0) = 0 THEN NULL
       ELSE round(r.completed_milestone_cnt::numeric / r.planned_milestone_cnt * 100, 1) END AS milestone_progress_rate,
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
LEFT JOIN rollup r ON r.device_no = d.device_no
LEFT JOIN ms ON ms.device_no = d.device_no
LEFT JOIN stage ON stage.device_no = d.device_no
