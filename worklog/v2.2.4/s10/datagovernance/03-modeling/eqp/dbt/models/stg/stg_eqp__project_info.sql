{{ config(materialized='view', tags=['equipment-v1', 'stg', 'eqp']) }}

-- 设备采购任务基本信息 STG：类型转换 + 占位符收敛 + 任务层级还原。
-- 客户是做设备的：设备编号 / 设备名称即任务编号 / 任务名称（task_no / task_name）。
-- 层级按"父设备编号"还原，最多 6 级（客户表现状 4 级：一 / （一） / 1 / 4.1）；更深时 level_no 为 NULL 并由测试拦截。
-- task_path = '/一级/二级/…/本任务/'，下游按路径前缀判断子树（不用递归 CTE，平台 SQL 守卫不允许）。
-- 金额单位按客户表头为万元（批复金额表头未写单位，按万元理解）；这里只保留各任务自己的填报值，逐级汇总在 DWS。
-- 三张 DWD 都从这里取层级，不再各自内联一份层级 CTE。

WITH snapshot_rows as (
  select r.*, s.project_scope as _dts_project_scope, s.resp_unit as _dts_department_scope
  from {{ ref('ods_eqp_project_info') }} r
  left join {{ ref('stg_eqp__snapshot_scope') }} s
    on s.task_no = {{ nullif_placeholder("r.device_no") }}
),
base AS (
  SELECT
    o.id::bigint AS source_row_id,
    'ods_eqp_project_info'::text AS source_table,
    COALESCE({{ nullif_placeholder("o._dts_source_system") }}, 'excel') AS source_system,
    o._dts_import_time AS imported_at,
    {{ nullif_placeholder("o._dts_row_number") }}::int AS source_row_num,

    {{ nullif_placeholder("o.seq_no") }} AS seq_no,
    {{ nullif_placeholder("o.parent_device_no") }} AS parent_task_no,
    {{ nullif_placeholder("o.device_no") }} AS task_no,
    {{ nullif_placeholder("o.device_name") }} AS task_name,
    {{ nullif_placeholder("o.resp_unit") }} AS resp_unit,
    {{ nullif_placeholder("o.resp_person") }} AS resp_person,
    {{ eqp_parse_date("o.capability_deadline") }} AS capability_deadline,

    {{ parse_numeric_safe("o.approved_amount", "万元") }}::numeric AS approved_amount,
    {{ parse_numeric_safe("o.contract_amount", "万元") }}::numeric AS contract_amount,
    {{ parse_numeric_safe("o.paid_amount", "万元") }}::numeric AS paid_amount,
    {{ parse_numeric_safe("o.unpaid_amount", "万元") }}::numeric AS unpaid_amount,
    {{ parse_numeric_safe("o.deduction_amount", "万元") }}::numeric AS deduction_amount
  FROM ({{ dts_latest_snapshot('snapshot_rows', ['_dts_project_scope', '_dts_department_scope']) }}) o
),
tasks AS (
  SELECT * FROM base WHERE task_no IS NOT NULL
),
children AS (
  SELECT parent_task_no, count(*) AS child_cnt
  FROM tasks
  WHERE parent_task_no IS NOT NULL
  GROUP BY parent_task_no
),
levels AS (
  SELECT
    t.*,
    p1.task_no AS p1_no, p1.task_name AS p1_name,
    p2.task_no AS p2_no, p2.task_name AS p2_name,
    p3.task_no AS p3_no, p3.task_name AS p3_name,
    p4.task_no AS p4_no, p4.task_name AS p4_name,
    p5.task_no AS p5_no, p5.task_name AS p5_name,
    CASE
      WHEN t.parent_task_no IS NULL THEN 1
      WHEN p1.task_no IS NULL THEN NULL
      WHEN p1.parent_task_no IS NULL THEN 2
      WHEN p2.task_no IS NULL THEN NULL
      WHEN p2.parent_task_no IS NULL THEN 3
      WHEN p3.task_no IS NULL THEN NULL
      WHEN p3.parent_task_no IS NULL THEN 4
      WHEN p4.task_no IS NULL THEN NULL
      WHEN p4.parent_task_no IS NULL THEN 5
      WHEN p5.task_no IS NULL THEN NULL
      WHEN p5.parent_task_no IS NULL THEN 6
    END AS level_no,
    COALESCE(ch.child_cnt, 0) AS child_cnt
  FROM tasks t
  LEFT JOIN children ch ON ch.parent_task_no = t.task_no
  LEFT JOIN tasks p1 ON p1.task_no = t.parent_task_no
  LEFT JOIN tasks p2 ON p2.task_no = p1.parent_task_no
  LEFT JOIN tasks p3 ON p3.task_no = p2.parent_task_no
  LEFT JOIN tasks p4 ON p4.task_no = p3.parent_task_no
  LEFT JOIN tasks p5 ON p5.task_no = p4.parent_task_no
)

SELECT
  l.source_row_id,
  l.source_table,
  l.source_system,
  l.imported_at,
  l.source_row_num,
  l.seq_no,
  l.parent_task_no,
  l.task_no,
  l.task_name,
  l.level_no,
  l.child_cnt,
  (l.child_cnt = 0) AS is_leaf,
  CASE WHEN l.level_no IS NOT NULL THEN concat('/', concat_ws('/', l.p5_no, l.p4_no, l.p3_no, l.p2_no, l.p1_no, l.task_no), '/') END AS task_path,
  concat_ws(' / ', l.p5_name, l.p4_name, l.p3_name, l.p2_name, l.p1_name, l.task_name) AS task_name_path,
  CASE l.level_no WHEN 1 THEN l.task_no WHEN 2 THEN l.p1_no WHEN 3 THEN l.p2_no WHEN 4 THEN l.p3_no WHEN 5 THEN l.p4_no WHEN 6 THEN l.p5_no END AS root_task_no,
  CASE l.level_no WHEN 1 THEN l.task_name WHEN 2 THEN l.p1_name WHEN 3 THEN l.p2_name WHEN 4 THEN l.p3_name WHEN 5 THEN l.p4_name WHEN 6 THEN l.p5_name END AS root_task_name,
  CASE l.level_no WHEN 2 THEN l.task_no WHEN 3 THEN l.p1_no WHEN 4 THEN l.p2_no WHEN 5 THEN l.p3_no WHEN 6 THEN l.p4_no END AS subsystem_no,
  CASE l.level_no WHEN 2 THEN l.task_name WHEN 3 THEN l.p1_name WHEN 4 THEN l.p2_name WHEN 5 THEN l.p3_name WHEN 6 THEN l.p4_name END AS subsystem_name,
  l.p1_name AS parent_task_name,
  l.resp_unit,
  l.resp_person,
  l.capability_deadline,
  l.approved_amount,
  l.contract_amount,
  l.paid_amount,
  l.unpaid_amount,
  l.deduction_amount
FROM levels l
