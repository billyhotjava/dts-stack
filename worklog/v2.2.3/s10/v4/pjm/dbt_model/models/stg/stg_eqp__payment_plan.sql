{{ config(materialized='view', tags=['project-management-v3', 'stg', 'eqp']) }}

-- 设备采购付款计划 STG：付款比例统一为百分数（30% / 0.3 → 30），日期解析。
-- 设备编号即任务编号。计划付款金额 = 所属任务的合同金额 × 比例，在 DWD 关联任务后派生。

SELECT
  o.id::bigint AS source_row_id,
  'ods_eqp_payment_plan'::text AS source_table,
  COALESCE({{ nullif_placeholder("o._dts_source_system") }}, 'excel') AS source_system,
  o._dts_import_time AS imported_at,

  {{ nullif_placeholder("o.seq_no") }} AS seq_no,
  {{ nullif_placeholder("o.device_no") }} AS task_no,
  {{ nullif_placeholder("o.device_name") }} AS task_name,
  {{ nullif_placeholder("o.payment_node_name") }} AS payment_node_name,
  {{ nullif_placeholder("o.payment_condition") }} AS payment_condition,
  {{ eqp_parse_ratio("o.payment_ratio") }}::numeric AS payment_ratio_pct,
  {{ eqp_parse_date("o.plan_payment_date") }} AS plan_payment_date,
  {{ eqp_parse_date("o.actual_payment_date") }} AS actual_payment_date
FROM {{ source('pm_ods_eqp', 'eqp_payment_plan') }} o
