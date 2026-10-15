{{ config(materialized='table', tags=['project-management-v3', 'biz', 'dws', 'eqp']) }}

-- 任务 × 计划月份 节点汇总：还原客户原始表"按月份排节点"的格子（一个格子可含多个节点）。
-- 只含需要的节点（有计划完成时间）；不需要的节点和数据异常行没有计划月份，不进格子。
-- 格子标签按 7 个标准节点顺序拼接；格子状态取该月节点中最严重的状态（逾期未完成 > 临期 > 未到期 > 逾期完成 > 按期完成）。

WITH m AS (
  SELECT * FROM {{ ref('biz_dwd_eqp_milestone') }}
  WHERE plan_month IS NOT NULL
),
cell AS (
  SELECT
    m.plan_month AS period_month,
    m.task_no,
    max(m.task_name) AS task_name,
    max(m.root_task_no) AS root_task_no,
    max(m.root_task_name) AS root_task_name,
    max(m.subsystem_name) AS subsystem_name,
    max(m.resp_unit) AS resp_unit,
    max(m.display_order) AS display_order,
    count(*) AS planned_milestone_cnt,
    sum(CASE WHEN m.is_completed THEN 1 ELSE 0 END) AS completed_cnt,
    sum(CASE WHEN m.status_code = 'DONE_LATE' THEN 1 ELSE 0 END) AS done_late_cnt,
    sum(CASE WHEN m.status_code = 'OVERDUE' THEN 1 ELSE 0 END) AS overdue_open_cnt,
    max(m.status_rank) AS worst_status_rank,
    concat_ws('、',
    max(CASE WHEN m.milestone_code = 'PUBLISH' THEN m.milestone_label END),
    max(CASE WHEN m.milestone_code = 'BID' THEN m.milestone_label END),
    max(CASE WHEN m.milestone_code = 'CONTRACT' THEN m.milestone_label END),
    max(CASE WHEN m.milestone_code = 'ARRIVAL' THEN m.milestone_label END),
    max(CASE WHEN m.milestone_code = 'TEST' THEN m.milestone_label END),
    max(CASE WHEN m.milestone_code = 'ACCEPT' THEN m.milestone_label END),
    max(CASE WHEN m.milestone_code = 'ARCHIVE' THEN m.milestone_label END)
    ) AS milestone_labels
  FROM m
  GROUP BY m.plan_month, m.task_no
)

SELECT
  c.period_month,
  c.task_no,
  c.task_name,
  c.root_task_no,
  c.root_task_name,
  c.subsystem_name,
  c.resp_unit,
  c.display_order,
  c.planned_milestone_cnt,
  c.completed_cnt,
  c.done_late_cnt,
  c.overdue_open_cnt,
  c.milestone_labels,
  st.code AS worst_status_code,
  st.label AS worst_status_label
FROM cell c
LEFT JOIN {{ ref('dim_eqp_milestone_status') }} st ON st.status_rank = c.worst_status_rank
