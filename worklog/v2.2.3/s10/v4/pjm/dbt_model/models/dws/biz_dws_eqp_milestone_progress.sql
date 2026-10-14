{{ config(materialized='table', tags=['project-management-v3', 'biz', 'dws', 'eqp']) }}

-- 节点进度汇总：一级设备 × 责任单位 × 标准节点。只统计已排计划或已完成的节点。

SELECT
  m.root_device_no,
  max(m.root_device_name) AS root_device_name,
  COALESCE(m.resp_unit, '未填写') AS resp_unit,
  m.milestone_code,
  max(m.milestone_label) AS milestone_label,
  max(m.milestone_seq) AS milestone_seq,
  count(*) AS planned_cnt,
  sum(CASE WHEN m.is_completed THEN 1 ELSE 0 END) AS completed_cnt,
  sum(CASE WHEN m.status_code = 'DONE_ON_TIME' THEN 1 ELSE 0 END) AS on_time_cnt,
  sum(CASE WHEN m.status_code = 'DONE_LATE' THEN 1 ELSE 0 END) AS done_late_cnt,
  sum(CASE WHEN m.status_code = 'OVERDUE' THEN 1 ELSE 0 END) AS overdue_open_cnt,
  sum(CASE WHEN m.status_code = 'DUE_SOON' THEN 1 ELSE 0 END) AS due_soon_cnt,
  sum(CASE WHEN m.status_code = 'PENDING' THEN 1 ELSE 0 END) AS pending_cnt
FROM {{ ref('biz_dwd_eqp_milestone') }} m
WHERE m.status_code <> 'UNPLANNED'
GROUP BY m.root_device_no, COALESCE(m.resp_unit, '未填写'), m.milestone_code
