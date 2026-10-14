{{ config(materialized='view', tags=['project-management-v3', 'stg', 'eqp']) }}

-- 设备采购项目基本信息 STG：类型转换 + 占位符收敛。层级、金额口径派生下沉 DWD。
-- 金额单位按客户表头为万元（批复金额表头未写单位，按万元理解）。

SELECT
  o.id::bigint AS source_row_id,
  'ods_eqp_project_info'::text AS source_table,
  COALESCE({{ nullif_placeholder("o._dts_source_system") }}, 'excel') AS source_system,
  o._dts_import_time AS imported_at,
  {{ nullif_placeholder("o._dts_row_number") }}::int AS source_row_num,

  {{ nullif_placeholder("o.seq_no") }} AS seq_no,
  {{ nullif_placeholder("o.parent_device_no") }} AS parent_device_no,
  {{ nullif_placeholder("o.device_no") }} AS device_no,
  {{ nullif_placeholder("o.device_name") }} AS device_name,
  {{ nullif_placeholder("o.resp_unit") }} AS resp_unit,
  {{ nullif_placeholder("o.resp_person") }} AS resp_person,
  {{ eqp_parse_date("o.capability_deadline") }} AS capability_deadline,

  {{ parse_numeric_safe("o.approved_amount") }}::numeric AS approved_amount,
  {{ parse_numeric_safe("o.contract_amount") }}::numeric AS contract_amount,
  {{ parse_numeric_safe("o.paid_amount") }}::numeric AS paid_amount,
  {{ parse_numeric_safe("o.unpaid_amount") }}::numeric AS unpaid_amount,
  {{ parse_numeric_safe("o.deduction_amount") }}::numeric AS deduction_amount
FROM {{ source('pm_ods_eqp', 'eqp_project_info') }} o
