{{ config(materialized='table', tags=['project-management-v3', 'biz', 'dwd', 'eqp']) }}

-- 设备采购节点事实表：节点计划宽表转为"设备 × 节点"长表，每台设备 7 行。
-- 状态口径（基准日 = 当天）：
--   有实际完成时间：实际 ≤ 计划 → 按期完成，否则逾期完成；
--   无实际完成时间：计划已过 → 逾期未完成；30 天内到期 → 临期未完成；否则未到期；计划与实际都为空 → 未排计划。
-- 甘特图区段：本节点计划开始 = 上一节点计划完成时间（首节点无开始时间）。

-- 物化时 ODS 源定义由平台按计划源绑定生成（models/_dts_import_sources.yml）；包内 eqp_sources.yml 只作字段契约。
-- 设备层级（eqp_dev_*）：biz_dwd_eqp_device / _milestone / _payment 三处内联同一段 CTE，修改时三处同步。
WITH stg AS (
  SELECT * FROM {{ ref('stg_eqp__node_plan') }}
  WHERE device_no IS NOT NULL
),
eqp_dev_base AS (
  SELECT * FROM {{ ref('stg_eqp__project_info') }}
  WHERE device_no IS NOT NULL
),
eqp_dev_children AS (
  SELECT parent_device_no, count(*) AS child_cnt
  FROM eqp_dev_base
  WHERE parent_device_no IS NOT NULL
  GROUP BY parent_device_no
),
eqp_dev_levels AS (
  SELECT
    d.*,
    p1.device_no AS p1_no, p1.device_name AS p1_name,
    p2.device_no AS p2_no, p2.device_name AS p2_name,
    p3.device_no AS p3_no, p3.device_name AS p3_name,
    CASE
      WHEN d.parent_device_no IS NULL THEN 1
      WHEN p1.parent_device_no IS NULL THEN 2
      WHEN p2.parent_device_no IS NULL THEN 3
      WHEN p3.parent_device_no IS NULL THEN 4
    END AS level_no,
    COALESCE(ch.child_cnt, 0) AS child_cnt
  FROM eqp_dev_base d
  LEFT JOIN eqp_dev_children ch ON ch.parent_device_no = d.device_no
  LEFT JOIN eqp_dev_base p1 ON p1.device_no = d.parent_device_no
  LEFT JOIN eqp_dev_base p2 ON p2.device_no = p1.parent_device_no
  LEFT JOIN eqp_dev_base p3 ON p3.device_no = p2.parent_device_no
),
eqp_dev_tree AS (
  SELECT
    l.*,
    CASE l.level_no WHEN 1 THEN l.device_no WHEN 2 THEN l.p1_no WHEN 3 THEN l.p2_no WHEN 4 THEN l.p3_no END AS root_device_no,
    CASE l.level_no WHEN 1 THEN l.device_name WHEN 2 THEN l.p1_name WHEN 3 THEN l.p2_name WHEN 4 THEN l.p3_name END AS root_device_name,
    CASE l.level_no WHEN 1 THEN NULL WHEN 2 THEN l.device_no WHEN 3 THEN l.p1_no WHEN 4 THEN l.p2_no END AS subsystem_no,
    CASE l.level_no WHEN 1 THEN NULL WHEN 2 THEN l.device_name WHEN 3 THEN l.p1_name WHEN 4 THEN l.p2_name END AS subsystem_name,
    CASE WHEN l.child_cnt = 0 THEN l.contract_amount END AS leaf_contract_amount
  FROM eqp_dev_levels l
),
unpivoted AS (
  SELECT source_row_id, source_table, source_system, imported_at, device_no, device_name, 'PUBLISH' AS milestone_code, publish_plan_date AS plan_date, publish_actual_date AS actual_date FROM stg
  UNION ALL
  SELECT source_row_id, source_table, source_system, imported_at, device_no, device_name, 'BID' AS milestone_code, bid_plan_date AS plan_date, bid_actual_date AS actual_date FROM stg
  UNION ALL
  SELECT source_row_id, source_table, source_system, imported_at, device_no, device_name, 'CONTRACT' AS milestone_code, contract_plan_date AS plan_date, contract_actual_date AS actual_date FROM stg
  UNION ALL
  SELECT source_row_id, source_table, source_system, imported_at, device_no, device_name, 'ARRIVAL' AS milestone_code, arrival_plan_date AS plan_date, arrival_actual_date AS actual_date FROM stg
  UNION ALL
  SELECT source_row_id, source_table, source_system, imported_at, device_no, device_name, 'TEST' AS milestone_code, test_plan_date AS plan_date, test_actual_date AS actual_date FROM stg
  UNION ALL
  SELECT source_row_id, source_table, source_system, imported_at, device_no, device_name, 'ACCEPT' AS milestone_code, accept_plan_date AS plan_date, accept_actual_date AS actual_date FROM stg
  UNION ALL
  SELECT source_row_id, source_table, source_system, imported_at, device_no, device_name, 'ARCHIVE' AS milestone_code, archive_plan_date AS plan_date, archive_actual_date AS actual_date FROM stg
),
judged AS (
  SELECT
    u.*,
    current_date AS as_of_date,
    CASE
      WHEN u.actual_date IS NOT NULL AND (u.plan_date IS NULL OR u.actual_date <= u.plan_date) THEN 'DONE_ON_TIME'
      WHEN u.actual_date IS NOT NULL THEN 'DONE_LATE'
      WHEN u.plan_date IS NULL THEN 'UNPLANNED'
      WHEN u.plan_date < current_date THEN 'OVERDUE'
      WHEN u.plan_date <= current_date + 30 THEN 'DUE_SOON'
      ELSE 'PENDING'
    END AS status_code
  FROM unpivoted u
),
sequenced AS (
  SELECT
    j.*,
    m.milestone_id,
    m.label AS milestone_label,
    m.milestone_seq,
    m.stage_code,
    m.stage_label,
    lag(j.plan_date) OVER (PARTITION BY j.device_no ORDER BY m.milestone_seq) AS segment_start_date,
    min(CASE WHEN j.actual_date IS NULL AND j.plan_date IS NOT NULL THEN m.milestone_seq END)
      OVER (PARTITION BY j.device_no) AS next_milestone_seq
  FROM judged j
  JOIN {{ ref('dim_eqp_milestone') }} m ON m.code = j.milestone_code
)

SELECT
  concat('eqp_milestone:', s.device_no, ':', s.milestone_code) AS milestone_record_id,
  s.device_no,
  COALESCE(d.device_name, s.device_name) AS device_name,
  d.seq_no,
  d.level_no,
  d.root_device_no,
  d.root_device_name,
  d.subsystem_no,
  d.subsystem_name,
  d.p1_name AS parent_device_name,
  d.source_row_num AS display_order,
  d.resp_unit,
  d.resp_person,

  s.milestone_id,
  s.milestone_code,
  s.milestone_label,
  s.milestone_seq,
  s.stage_code,
  s.stage_label,

  s.segment_start_date,
  s.plan_date,
  s.actual_date,
  to_char(s.plan_date, 'YYYY-MM') AS plan_month,
  to_char(s.actual_date, 'YYYY-MM') AS actual_month,
  s.as_of_date,

  s.status_code,
  st.status_id,
  st.label AS status_label,
  st.status_rank,
  st.is_completed,
  st.is_overdue,
  (s.status_code = 'DONE_LATE') AS is_overdue_completed,
  (s.status_code = 'OVERDUE') AS is_overdue_open,
  (s.status_code IN ('OVERDUE', 'DUE_SOON', 'PENDING')) AS is_open,
  (s.milestone_seq = s.next_milestone_seq) AS is_next_milestone,
  CASE
    WHEN s.status_code = 'DONE_LATE' THEN (s.actual_date - s.plan_date)::int
    WHEN s.status_code = 'OVERDUE' THEN (s.as_of_date - s.plan_date)::int
    ELSE 0
  END AS delay_days,
  CASE WHEN s.actual_date IS NULL AND s.plan_date IS NOT NULL THEN (s.plan_date - s.as_of_date)::int END AS days_to_plan,

  s.source_row_id,
  s.source_table,
  s.source_system,
  s.imported_at AS source_imported_at,
  now() AS etl_time
FROM sequenced s
JOIN {{ ref('dim_eqp_milestone_status') }} st ON st.code = s.status_code
LEFT JOIN eqp_dev_tree d ON d.device_no = s.device_no
