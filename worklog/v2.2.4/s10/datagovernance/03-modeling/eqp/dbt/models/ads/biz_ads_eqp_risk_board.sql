{{ config(materialized='table', tags=['equipment-v1', 'biz', 'ads', 'eqp']) }}

-- 设备风险管控台账（应用表，S10DC-191）：每行一条风险，供风险大屏的指标卡、分布图和明细表。
-- 关注顺序 attention_order：逾期未完成 → 临期未完成 → 未定管控时间 → 未到期 → 已完成；同一状态内高风险、逾期天数长、到期早的在前。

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
  r.status_code,
  r.status_label,
  r.status_group,
  r.status_rank,
  r.is_completed,
  r.is_overdue_open,
  r.overdue_days,
  r.days_to_control,
  r.lead_leader,
  r.lead_dept,
  r.resp_person,
  row_number() OVER (
    ORDER BY r.status_rank DESC, r.risk_level_rank DESC, r.overdue_days DESC, r.control_finish_date, r.source_row_id
  )::int AS attention_order
FROM {{ ref('biz_dwd_eqp_risk') }} r
