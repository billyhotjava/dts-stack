{{ config(materialized='view', tags=['equipment-v1', 'stg', 'eqp']) }}

-- 设备采购节点计划 STG：对应《项目1014》"项目节点计划-导入"长表，每行一个任务 × 一个节点。
-- 只做类型转换与节点名称规范化（去空白）；补齐 7 个标准节点、推算计划/实际开始、判定状态都在 DWD。
-- 日期支持 Excel 序列号与常见写法；只填到月份的计划（2026年9月）按当月最后一天解析，见 eqp_parse_date。
-- 这里的"序号"只是导入行号，不表示任务层级。

WITH snapshot_rows as (
  select r.*, s.project_scope as _dts_project_scope, s.resp_unit as _dts_department_scope
  from {{ ref('ods_eqp_node_plan_import') }} r
  left join {{ ref('stg_eqp__snapshot_scope') }} s
    on s.task_no = {{ nullif_placeholder("r.device_no") }}
)

SELECT
  o.id::bigint AS source_row_id,
  'ods_eqp_node_plan_import'::text AS source_table,
  COALESCE({{ nullif_placeholder("o._dts_source_system") }}, 'excel') AS source_system,
  o._dts_import_time AS imported_at,
  {{ nullif_placeholder("o._dts_row_number") }}::int AS source_row_num,

  {{ nullif_placeholder("o.seq_no") }} AS seq_no,
  {{ nullif_placeholder("o.device_no") }} AS task_no,
  {{ nullif_placeholder("o.device_name") }} AS task_name,
  {{ nullif_placeholder("o.node_name") }} AS node_name_raw,
  regexp_replace({{ nullif_placeholder("o.node_name") }}, '\s', '', 'g') AS node_name,
  {{ eqp_parse_date("o.plan_finish_date") }} AS plan_finish_date,
  {{ eqp_parse_date("o.actual_finish_date") }} AS actual_finish_date
FROM ({{ dts_latest_snapshot('snapshot_rows', ['_dts_project_scope', '_dts_department_scope']) }}) o
