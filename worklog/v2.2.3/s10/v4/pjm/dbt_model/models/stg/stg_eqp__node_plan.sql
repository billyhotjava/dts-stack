{{ config(materialized='view', tags=['project-management-v3', 'stg', 'eqp']) }}

-- 设备采购节点计划 STG：7 个节点 × 计划/实际完成时间，保持宽表形态；行转列与状态判断下沉 DWD。
-- 只填到月份的计划（2026年9月）按当月最后一天解析，见 eqp_parse_date。

SELECT
  o.id::bigint AS source_row_id,
  'ods_eqp_node_plan'::text AS source_table,
  COALESCE({{ nullif_placeholder("o._dts_source_system") }}, 'excel') AS source_system,
  o._dts_import_time AS imported_at,

  {{ nullif_placeholder("o.seq_no") }} AS seq_no,
  {{ nullif_placeholder("o.device_no") }} AS device_no,
  {{ nullif_placeholder("o.device_name") }} AS device_name,

  {{ eqp_parse_date("o.publish_plan_date") }} AS publish_plan_date,
  {{ eqp_parse_date("o.publish_actual_date") }} AS publish_actual_date,
  {{ eqp_parse_date("o.bid_plan_date") }} AS bid_plan_date,
  {{ eqp_parse_date("o.bid_actual_date") }} AS bid_actual_date,
  {{ eqp_parse_date("o.contract_plan_date") }} AS contract_plan_date,
  {{ eqp_parse_date("o.contract_actual_date") }} AS contract_actual_date,
  {{ eqp_parse_date("o.arrival_plan_date") }} AS arrival_plan_date,
  {{ eqp_parse_date("o.arrival_actual_date") }} AS arrival_actual_date,
  {{ eqp_parse_date("o.test_plan_date") }} AS test_plan_date,
  {{ eqp_parse_date("o.test_actual_date") }} AS test_actual_date,
  {{ eqp_parse_date("o.accept_plan_date") }} AS accept_plan_date,
  {{ eqp_parse_date("o.accept_actual_date") }} AS accept_actual_date,
  {{ eqp_parse_date("o.archive_plan_date") }} AS archive_plan_date,
  {{ eqp_parse_date("o.archive_actual_date") }} AS archive_actual_date
FROM {{ source('pm_ods_eqp', 'eqp_node_plan') }} o
