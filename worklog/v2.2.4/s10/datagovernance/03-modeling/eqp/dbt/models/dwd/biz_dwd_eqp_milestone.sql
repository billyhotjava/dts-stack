{{ config(materialized='table', tags=['equipment-v1', 'biz', 'dwd', 'eqp']) }}

-- 设备采购节点事实表：每个任务固定 7 个标准节点（任务 × 节点维度补齐），左连"项目节点计划-导入"长表。
-- 节点是否需要：有计划完成时间才需要；没有计划完成时间 = 该任务不需要此节点（NOT_REQUIRED），不参与链条、统计和甘特；
--   没有计划完成时间却有实际完成时间 = 客户 Excel 数据异常（DATA_ERROR），单独标出。
-- 计划开始（只在需要的节点之间首尾相接）：第一个需要的节点 = 计划完成 − 30 天；其余 = 上一个需要节点的计划完成。
-- 实际开始（推算，客户只给实际完成）：第一个需要的节点 = 计划开始（已完成或已到计划开始日）；
--   其余 = 上一个需要节点的实际完成；上一节点未完成而本节点已完成时取计划开始，并标记顺序异常。
-- 状态口径（基准日 = 当天）：有实际：实际 ≤ 计划 → 按期完成，否则逾期完成；
--   无实际：计划已过 → 逾期未完成；30 天内到期 → 临期未完成；否则未到期。
-- 同一任务同一节点导入多行时取最后一行（源行号最大），重复由测试报出。
-- 物化时 ODS 源定义由平台按计划源绑定生成（models/_dts_import_sources.yml）；包内 eqp_sources.yml 只作字段契约。

WITH task AS (
  SELECT * FROM {{ ref('stg_eqp__project_info') }}
  WHERE task_no IS NOT NULL
),
ms AS (
  SELECT * FROM {{ ref('dim_eqp_milestone') }}
),
imported AS (
  SELECT
    n.*,
    m.code AS milestone_code,
    row_number() OVER (PARTITION BY n.task_no, m.code ORDER BY n.source_row_id DESC) AS pick_rank,
    count(*) OVER (PARTITION BY n.task_no, m.code) AS import_row_cnt
  FROM {{ ref('stg_eqp__node_plan') }} n
  JOIN ms m ON regexp_replace(m.label, '\s', '', 'g') = n.node_name
  WHERE n.task_no IS NOT NULL
),
frame AS (
  SELECT
    t.task_no,
    t.task_name,
    t.seq_no,
    t.level_no,
    t.is_leaf,
    t.task_path,
    t.root_task_no,
    t.root_task_name,
    t.subsystem_no,
    t.subsystem_name,
    t.parent_task_name,
    t.source_row_num AS display_order,
    t.resp_unit,
    t.resp_person,
    m.milestone_id,
    m.code AS milestone_code,
    m.label AS milestone_label,
    m.milestone_seq,
    m.stage_code,
    m.stage_label,
    i.plan_finish_date,
    i.actual_finish_date,
    COALESCE(i.import_row_cnt, 0) AS import_row_cnt,
    i.source_row_id,
    i.source_table,
    i.source_system,
    i.imported_at
  FROM task t
  CROSS JOIN ms m
  LEFT JOIN imported i ON i.task_no = t.task_no AND i.milestone_code = m.code AND i.pick_rank = 1
),
required_chain AS (
  SELECT
    f.task_no,
    f.milestone_code,
    row_number() OVER (PARTITION BY f.task_no ORDER BY f.milestone_seq) AS required_seq,
    lag(f.plan_finish_date) OVER (PARTITION BY f.task_no ORDER BY f.milestone_seq) AS prev_plan_finish_date,
    lag(f.actual_finish_date) OVER (PARTITION BY f.task_no ORDER BY f.milestone_seq) AS prev_actual_finish_date
  FROM frame f
  WHERE f.plan_finish_date IS NOT NULL
),
chained AS (
  SELECT
    f.*,
    current_date AS as_of_date,
    (f.plan_finish_date IS NOT NULL) AS is_required,
    rc.required_seq,
    CASE
      WHEN f.plan_finish_date IS NULL THEN NULL
      WHEN rc.required_seq = 1 THEN f.plan_finish_date - 30
      ELSE rc.prev_plan_finish_date
    END AS plan_start_date,
    rc.prev_actual_finish_date,
    CASE
      WHEN f.plan_finish_date IS NULL AND f.actual_finish_date IS NOT NULL THEN 'DATA_ERROR'
      WHEN f.plan_finish_date IS NULL THEN 'NOT_REQUIRED'
      WHEN f.actual_finish_date IS NOT NULL AND f.actual_finish_date <= f.plan_finish_date THEN 'DONE_ON_TIME'
      WHEN f.actual_finish_date IS NOT NULL THEN 'DONE_LATE'
      WHEN f.plan_finish_date < current_date THEN 'OVERDUE'
      WHEN f.plan_finish_date <= current_date + 30 THEN 'DUE_SOON'
      ELSE 'PENDING'
    END AS status_code
  FROM frame f
  LEFT JOIN required_chain rc ON rc.task_no = f.task_no AND rc.milestone_code = f.milestone_code
),
started AS (
  SELECT
    c.*,
    CASE
      WHEN NOT c.is_required THEN NULL
      WHEN c.required_seq = 1 AND (c.actual_finish_date IS NOT NULL OR c.plan_start_date <= c.as_of_date) THEN c.plan_start_date
      WHEN c.required_seq = 1 THEN NULL
      WHEN c.prev_actual_finish_date IS NOT NULL THEN c.prev_actual_finish_date
      WHEN c.actual_finish_date IS NOT NULL THEN c.plan_start_date
    END AS actual_start_raw,
    (c.is_required AND c.required_seq > 1 AND c.actual_finish_date IS NOT NULL AND c.prev_actual_finish_date IS NULL) AS is_sequence_anomaly,
    (c.is_required AND c.plan_start_date > c.plan_finish_date) AS is_plan_order_anomaly,
    min(CASE WHEN c.is_required AND c.actual_finish_date IS NULL THEN c.milestone_seq END)
      OVER (PARTITION BY c.task_no) AS next_milestone_seq
  FROM chained c
)

SELECT
  concat('eqp_milestone:', s.task_no, ':', s.milestone_code) AS milestone_record_id,
  s.task_no,
  s.task_name,
  s.seq_no,
  s.level_no,
  s.is_leaf,
  s.task_path,
  s.root_task_no,
  s.root_task_name,
  s.subsystem_no,
  s.subsystem_name,
  s.parent_task_name,
  s.display_order,
  s.resp_unit,
  s.resp_person,
  s.milestone_id,
  s.milestone_code,
  s.milestone_label,
  s.milestone_seq,
  s.stage_code,
  s.stage_label,
  s.is_required,
  s.plan_start_date,
  s.plan_finish_date,
  -- 实际开始晚于实际完成（上一节点完成得比本节点还晚）时收敛到实际完成，避免负长度甘特条
  CASE WHEN s.actual_start_raw IS NOT NULL AND s.actual_finish_date IS NOT NULL AND s.actual_start_raw > s.actual_finish_date
       THEN s.actual_finish_date ELSE s.actual_start_raw END AS actual_start_date,
  s.actual_finish_date,
  to_char(s.plan_finish_date, 'YYYY-MM') AS plan_month,
  to_char(s.actual_finish_date, 'YYYY-MM') AS actual_month,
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
  (s.actual_start_raw IS NOT NULL AND s.actual_finish_date IS NULL) AS is_in_progress,
  (s.milestone_seq = s.next_milestone_seq) AS is_next_milestone,
  (s.status_code = 'DATA_ERROR') AS is_data_error,
  COALESCE(s.is_sequence_anomaly, false) AS is_sequence_anomaly,
  COALESCE(s.is_plan_order_anomaly, false) AS is_plan_order_anomaly,
  s.import_row_cnt,
  CASE
    WHEN s.status_code = 'DONE_LATE' THEN (s.actual_finish_date - s.plan_finish_date)::int
    WHEN s.status_code = 'OVERDUE' THEN (s.as_of_date - s.plan_finish_date)::int
    ELSE 0
  END AS delay_days,
  CASE WHEN s.actual_finish_date IS NULL AND s.plan_finish_date IS NOT NULL THEN (s.plan_finish_date - s.as_of_date)::int END AS days_to_plan,
  s.source_row_id,
  s.source_table,
  s.source_system,
  s.imported_at AS source_imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM started s
JOIN {{ ref('dim_eqp_milestone_status') }} st ON st.code = s.status_code
