{{ config(materialized='table', tags=['equipment-v1', 'biz', 'dwd', 'eqp']) }}

-- 设备风险事实表（S10DC-191）：每行一条风险，按项目编号（设备编号）挂到设备台账，取层级、一级设备和责任单位。
-- 完成状态以当日为基准：有实际完成时间算已完成，不晚于管控完成时间为按期完成、晚于为逾期完成、没有管控完成时间单列；
-- 没有实际完成时间时，管控完成时间已过为逾期未完成，30 天内到期为临期未完成，其余为未到期，没填管控完成时间为未定管控时间。
-- 逾期天数：逾期未完成 = 基准日 − 管控完成时间；逾期完成 = 实际完成时间 − 管控完成时间；其余为 0。
-- 项目编号在设备台账里找不到时仍保留这条风险，设备层级字段为空，is_device_matched 为 false 并由测试告警。

WITH r AS (
  SELECT
    s.*,
    current_date AS as_of_date,
    CASE
      WHEN s.actual_finish_date IS NOT NULL AND s.control_finish_date IS NULL THEN 'DONE_UNPLANNED'
      WHEN s.actual_finish_date IS NOT NULL AND s.actual_finish_date <= s.control_finish_date THEN 'DONE_ON_TIME'
      WHEN s.actual_finish_date IS NOT NULL THEN 'DONE_LATE'
      WHEN s.control_finish_date IS NULL THEN 'NO_PLAN'
      WHEN s.control_finish_date < current_date THEN 'OVERDUE'
      WHEN s.control_finish_date <= current_date + 30 THEN 'DUE_SOON'
      ELSE 'PENDING'
    END AS status_code
  FROM {{ ref('stg_eqp__risk') }} s
)

SELECT
  concat('eqp_risk:', r.source_row_id) AS risk_record_id,
  r.seq_no,
  r.device_no,
  r.project_name,
  d.task_name AS device_name,
  (d.task_no IS NOT NULL) AS is_device_matched,
  d.level_no,
  d.is_leaf,
  d.task_path,
  d.root_task_no,
  d.root_task_name,
  d.subsystem_name,
  d.resp_unit AS device_resp_unit,
  d.display_order AS device_display_order,
  r.risk_name,
  r.risk_desc,
  r.risk_category,
  r.risk_category_raw,
  r.risk_level,
  r.risk_level_raw,
  CASE r.risk_level WHEN '高' THEN 3 WHEN '中' THEN 2 WHEN '低' THEN 1 ELSE 0 END AS risk_level_rank,
  r.control_finish_date,
  r.actual_finish_date,
  to_char(r.control_finish_date, 'YYYY-MM') AS control_month,
  to_char(r.actual_finish_date, 'YYYY-MM') AS actual_month,
  r.as_of_date,
  r.status_code,
  st.status_id,
  st.label AS status_label,
  st.status_group,
  st.status_rank,
  st.is_completed,
  st.is_overdue,
  (r.status_code = 'OVERDUE') AS is_overdue_open,
  (r.status_code = 'DONE_LATE') AS is_overdue_completed,
  CASE
    WHEN r.status_code = 'OVERDUE' THEN (r.as_of_date - r.control_finish_date)::int
    WHEN r.status_code = 'DONE_LATE' THEN (r.actual_finish_date - r.control_finish_date)::int
    ELSE 0
  END AS overdue_days,
  CASE WHEN r.actual_finish_date IS NULL AND r.control_finish_date IS NOT NULL THEN (r.control_finish_date - r.as_of_date)::int END AS days_to_control,
  r.lead_leader,
  r.lead_dept,
  r.resp_person,
  r.source_row_id,
  r.source_row_num,
  r.source_table,
  r.source_system,
  r.imported_at AS source_imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM r
JOIN {{ ref('dim_eqp_risk_status') }} st ON st.code = r.status_code
LEFT JOIN {{ ref('biz_dwd_eqp_device') }} d ON d.task_no = r.device_no
