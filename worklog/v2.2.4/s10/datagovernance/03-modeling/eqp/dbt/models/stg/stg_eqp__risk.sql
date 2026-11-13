{{ config(materialized='view', tags=['equipment-v1', 'stg', 'eqp']) }}

-- 设备风险台账 STG（S10DC-191）：对应客户《设备风险数据》，每行一条风险。
-- 项目编号就是设备跟踪大屏的设备编号；这里只做类型转换、占位符收敛和分类/级别规范，完成状态在 DWD 判定。
-- 管控完成时间是计划完成时间，实际完成时间为空表示风险还没完成。
-- 风险分类不在 技术/进度/成本/设计/质量/其他 之内（含空）的归入“其他”，风险级别去掉“风险”二字后只认 高/中/低；原值都保留。

WITH snapshot_rows as (
  select r.*, s.project_scope as _dts_project_scope, s.resp_unit as _dts_department_scope
  from {{ ref('ods_eqp_risk') }} r
  left join {{ ref('stg_eqp__snapshot_scope') }} s
    on s.task_no = {{ nullif_placeholder("r.project_no") }}
)

SELECT
  o.id::bigint AS source_row_id,
  'ods_eqp_risk'::text AS source_table,
  COALESCE({{ nullif_placeholder("o._dts_source_system") }}, 'excel') AS source_system,
  o._dts_import_time AS imported_at,
  {{ nullif_placeholder("o._dts_row_number") }}::int AS source_row_num,

  {{ nullif_placeholder("o.seq_no") }} AS seq_no,
  {{ nullif_placeholder("o.project_no") }} AS device_no,
  {{ nullif_placeholder("o.project_name") }} AS project_name,
  {{ nullif_placeholder("o.risk_name") }} AS risk_name,
  {{ nullif_placeholder("o.risk_desc") }} AS risk_desc,
  {{ nullif_placeholder("o.risk_category") }} AS risk_category_raw,
  CASE
    WHEN {{ nullif_placeholder("o.risk_category") }} IN ('技术', '进度', '成本', '设计', '质量', '其他') THEN {{ nullif_placeholder("o.risk_category") }}
    ELSE '其他'
  END AS risk_category,
  {{ eqp_parse_date("o.control_finish_date") }} AS control_finish_date,
  {{ eqp_parse_date("o.actual_finish_date") }} AS actual_finish_date,
  {{ nullif_placeholder("o.lead_leader") }} AS lead_leader,
  {{ nullif_placeholder("o.lead_dept") }} AS lead_dept,
  {{ nullif_placeholder("o.resp_person") }} AS resp_person,
  {{ nullif_placeholder("o.risk_level") }} AS risk_level_raw,
  CASE replace({{ nullif_placeholder("o.risk_level") }}, '风险', '')
    WHEN '高' THEN '高' WHEN '中' THEN '中' WHEN '低' THEN '低'
  END AS risk_level
FROM ({{ dts_latest_snapshot('snapshot_rows', ['_dts_project_scope', '_dts_department_scope']) }}) o
