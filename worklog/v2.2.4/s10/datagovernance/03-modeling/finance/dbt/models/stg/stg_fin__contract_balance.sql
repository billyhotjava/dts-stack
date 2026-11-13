{{ config(materialized='view', tags=['finance', 'stg', 'contract-balance']) }}

-- 合同辅助余额 STG：一行 = 科目 × 部门 × 合同的一条余额，金额单位为元。

SELECT
  o.id::bigint AS source_row_id,
  'ods_finance_contract_balance'::text AS source_table,
  o._dts_import_time AS imported_at,

  {{ nullif_placeholder("o.subject_code") }} AS subject_code,
  {{ nullif_placeholder("o.subject_name") }} AS subject_name,
  {{ nullif_placeholder("o.dept_name") }} AS dept_name,
  nullif({{ nullif_placeholder("o.contract_name") }}, '—') AS contract_name,
  {{ nullif_placeholder("o.contract_status") }} AS contract_status,
  {{ parse_numeric_safe("o.balance", "元") }}::numeric(18,2) AS balance
FROM ({{ dts_latest_snapshot(ref('ods_finance_contract_balance'), ['dept_name']) }}) o
WHERE {{ nullif_placeholder("o.subject_code") }} IS NOT NULL
  AND coalesce({{ nullif_placeholder("o.subject_code") }}, '') NOT IN ('合计', '总计', '小计')
  AND coalesce({{ nullif_placeholder("o.contract_name") }}, '') NOT IN ('合计', '总计', '小计')
