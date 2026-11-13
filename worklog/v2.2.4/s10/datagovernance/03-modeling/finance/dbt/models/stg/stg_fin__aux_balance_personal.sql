{{ config(materialized='view', tags=['finance', 'stg', 'aux-balance-personal']) }}

-- 个人辅助余额 STG：一行 = 科目 × 职工的一条余额，金额单位为元。正数为借方余额，负数为贷方余额。

SELECT
  o.id::bigint AS source_row_id,
  'ods_finance_aux_balance_personal'::text AS source_table,
  o._dts_import_time AS imported_at,

  {{ nullif_placeholder("o.subject_code") }} AS subject_code,
  {{ nullif_placeholder("o.subject_name") }} AS subject_name,
  {{ nullif_placeholder("o.employee_dept") }} AS employee_dept,
  {{ nullif_placeholder("o.employee_name") }} AS employee_name,
  {{ parse_numeric_safe("o.balance", "元") }}::numeric(18,2) AS balance
FROM ({{ dts_latest_snapshot(ref('ods_finance_aux_balance_personal'), ['employee_dept']) }}) o
WHERE {{ nullif_placeholder("o.subject_code") }} IS NOT NULL
  AND coalesce({{ nullif_placeholder("o.subject_code") }}, '') NOT IN ('合计', '总计', '小计')
  AND coalesce({{ nullif_placeholder("o.employee_name") }}, '') NOT IN ('合计', '总计', '小计')
