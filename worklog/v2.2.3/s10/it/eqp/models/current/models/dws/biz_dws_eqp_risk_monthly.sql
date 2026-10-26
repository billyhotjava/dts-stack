{{ config(materialized='table', tags=['equipment-v1', 'biz', 'dws', 'eqp']) }}

-- 设备风险月度汇总（S10DC-191）：按月统计管控到期和实际完成的风险数，保留一级设备、牵头部门、风险级别供大屏筛选。
-- 到期数按管控完成时间所在月；完成数按实际完成时间所在月，按期完成和逾期完成分开计数；
-- 逾期未完成数记在管控完成时间所在月。没有对应日期的风险不进入该月。

WITH events AS (
  SELECT
    control_month AS stat_month, root_task_no, lead_dept, risk_level,
    1 AS due_cnt, 0 AS done_cnt, 0 AS done_on_time_cnt, 0 AS done_late_cnt,
    CASE WHEN status_code = 'OVERDUE' THEN 1 ELSE 0 END AS overdue_open_cnt
  FROM {{ ref('biz_dwd_eqp_risk') }}
  WHERE control_month IS NOT NULL
  UNION ALL
  SELECT
    actual_month, root_task_no, lead_dept, risk_level,
    0, 1,
    CASE WHEN status_code = 'DONE_ON_TIME' THEN 1 ELSE 0 END,
    CASE WHEN status_code = 'DONE_LATE' THEN 1 ELSE 0 END,
    0
  FROM {{ ref('biz_dwd_eqp_risk') }}
  WHERE actual_month IS NOT NULL
)

SELECT
  concat('eqp_risk_month:', stat_month, ':', COALESCE(root_task_no, '-'), ':', COALESCE(lead_dept, '-'), ':', COALESCE(risk_level, '-')) AS risk_month_id,
  stat_month,
  root_task_no,
  lead_dept,
  risk_level,
  sum(due_cnt)::int AS due_cnt,
  sum(done_cnt)::int AS done_cnt,
  sum(done_on_time_cnt)::int AS done_on_time_cnt,
  sum(done_late_cnt)::int AS done_late_cnt,
  sum(overdue_open_cnt)::int AS overdue_open_cnt
FROM events
GROUP BY stat_month, root_task_no, lead_dept, risk_level
