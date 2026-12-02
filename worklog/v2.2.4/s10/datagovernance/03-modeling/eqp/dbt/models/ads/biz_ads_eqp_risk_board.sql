{{ config(materialized='view', tags=['equipment-v1', 'biz', 'ads', 'eqp']) }}

-- 设备风险管控台账（应用视图，S10DC-191 / S10DC-427）：每行一条风险，供风险大屏的指标卡、分布图和明细表。
-- 状态、逾期天数、距管控完成天数与关注顺序在查询时按数据源当天日期（CURRENT_DATE）实时计算，避免跨天后状态滞后。
-- 关注顺序 attention_order：逾期未完成 → 临期未完成 → 未定管控时间 → 未到期 → 已完成；同一状态内高风险、逾期天数长、到期早的在前。

WITH live_code AS (
  SELECT
    r.*,
    CASE
      WHEN r.actual_finish_date IS NOT NULL AND r.control_finish_date IS NULL THEN 'DONE_UNPLANNED'
      WHEN r.actual_finish_date IS NOT NULL AND r.actual_finish_date <= r.control_finish_date THEN 'DONE_ON_TIME'
      WHEN r.actual_finish_date IS NOT NULL THEN 'DONE_LATE'
      WHEN r.control_finish_date IS NULL THEN 'NO_PLAN'
      WHEN r.control_finish_date < current_date THEN 'OVERDUE'
      WHEN r.control_finish_date <= current_date + 30 THEN 'DUE_SOON'
      ELSE 'PENDING'
    END AS live_status_code
  FROM {{ ref('biz_dwd_eqp_risk') }} r
),
scored AS (
  SELECT
    r.risk_record_id,
    r.seq_no,
    r.device_no,
    COALESCE(r.device_name, r.project_name, r.device_no) AS device_name,
    r.is_device_matched,
    r.root_task_no,
    r.root_task_name,
    r.risk_name,
    r.risk_desc,
    r.risk_category,
    r.risk_level,
    r.risk_level_rank,
    r.control_finish_date,
    r.actual_finish_date,
    r.control_month,
    r.live_status_code::text AS status_code,
    st.label AS status_label,
    st.status_group,
    st.status_rank,
    st.is_completed,
    (r.live_status_code = 'OVERDUE') AS is_overdue_open,
    CASE
      WHEN r.live_status_code = 'OVERDUE' THEN (current_date - r.control_finish_date)::int
      WHEN r.live_status_code = 'DONE_LATE' THEN (r.actual_finish_date - r.control_finish_date)::int
      ELSE 0
    END AS overdue_days,
    CASE
      WHEN r.actual_finish_date IS NULL AND r.control_finish_date IS NOT NULL THEN (r.control_finish_date - current_date)::int
    END AS days_to_control,
    r.lead_leader,
    r.lead_dept,
    r.resp_person,
    r.source_row_id
  FROM live_code r
  JOIN {{ ref('dim_eqp_risk_status') }} st ON st.code = r.live_status_code
)

SELECT
  s.risk_record_id,
  s.seq_no,
  s.device_no,
  s.device_name,
  s.is_device_matched,
  s.root_task_no,
  s.root_task_name,
  s.risk_name,
  s.risk_desc,
  s.risk_category,
  s.risk_level,
  s.risk_level_rank,
  s.control_finish_date,
  s.actual_finish_date,
  s.control_month,
  s.status_code,
  s.status_label,
  s.status_group,
  s.status_rank,
  s.is_completed,
  s.is_overdue_open,
  s.overdue_days,
  s.days_to_control,
  s.lead_leader,
  s.lead_dept,
  s.resp_person,
  row_number() OVER (
    ORDER BY s.status_rank DESC, s.risk_level_rank DESC, s.overdue_days DESC, s.control_finish_date, s.source_row_id
  )::int AS attention_order
FROM scored s
