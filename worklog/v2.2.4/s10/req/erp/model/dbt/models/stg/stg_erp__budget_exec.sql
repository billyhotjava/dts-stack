{{ config(materialized='view', tags=['erp', 'stg', 'finance']) }}

-- 用友 ERP 项目预算执行明细 STG：
-- 1) 拆解 API 原始层 _dts_raw_record (JSONB) 全部 39 个业务字段；
-- 2) 金额与数量保留原始元/原计量单位精度（numeric(20,4)），不做汇总或跨环节去重；
-- 3) 显式标记并隔离样件实测的源端异常：未出库行的幽灵 out_price、ct_code 缺失、跨项目领料。

WITH raw_extracted AS (
  SELECT
    o.id::bigint AS source_row_id,
    'ods_api_erp_budget_exec'::text AS source_table,
    cast(o._dts_import_time AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS imported_at,
    o._dts_batch_id AS batch_id,
    o._dts_record_hash AS record_hash,

    {{ nullif_placeholder("(o._dts_raw_record->>'pk_group')") }} AS pk_group,
    {{ nullif_placeholder("(o._dts_raw_record->>'pk_org')") }} AS pk_org,

    {{ nullif_placeholder("(o._dts_raw_record->>'budget_code')") }} AS budget_code,
    {{ nullif_placeholder("(o._dts_raw_record->>'budget_name')") }} AS budget_name,
    {{ parse_numeric_safe("(o._dts_raw_record->>'budget_mny')") }}::numeric(20,4) AS budget_mny,
    {{ nullif_placeholder("(o._dts_raw_record->>'expense_type')") }} AS expense_type_raw,

    {{ nullif_placeholder("(o._dts_raw_record->>'material_code')") }} AS material_code,
    {{ nullif_placeholder("(o._dts_raw_record->>'material_name')") }} AS material_name,
    {{ nullif_placeholder("(o._dts_raw_record->>'material_spec')") }} AS material_spec,
    {{ nullif_placeholder("(o._dts_raw_record->>'material_type')") }} AS material_type,
    {{ nullif_placeholder("(o._dts_raw_record->>'meas_name')") }} AS meas_name,

    {{ nullif_placeholder("(o._dts_raw_record->>'praybill_code')") }} AS praybill_code,
    {{ nullif_placeholder("(o._dts_raw_record->>'req_dept')") }} AS req_dept,
    {{ nullif_placeholder("(o._dts_raw_record->>'req_person')") }} AS req_person,
    {{ parse_numeric_safe("(o._dts_raw_record->>'pray_qty')") }}::numeric(20,4) AS pray_qty,
    {{ parse_numeric_safe("(o._dts_raw_record->>'pray_price')") }}::numeric(20,4) AS pray_price,
    {{ parse_numeric_safe("(o._dts_raw_record->>'pray_mny')") }}::numeric(20,4) AS pray_mny,

    {{ nullif_placeholder("(o._dts_raw_record->>'ct_code')") }} AS ct_code,
    {{ parse_numeric_safe("(o._dts_raw_record->>'ct_mny')") }}::numeric(20,4) AS ct_mny,
    {{ nullif_placeholder("(o._dts_raw_record->>'supplier_name')") }} AS supplier_name,

    {{ nullif_placeholder("(o._dts_raw_record->>'po_code')") }} AS po_code,
    {{ parse_numeric_safe("(o._dts_raw_record->>'po_qty')") }}::numeric(20,4) AS po_qty,
    {{ parse_numeric_safe("(o._dts_raw_record->>'po_price')") }}::numeric(20,4) AS po_price,
    {{ parse_numeric_safe("(o._dts_raw_record->>'po_mny')") }}::numeric(20,4) AS po_mny,

    {{ nullif_placeholder("(o._dts_raw_record->>'in_code')") }} AS in_code,
    {{ nullif_placeholder("(o._dts_raw_record->>'in_date')") }} AS in_date_text,
    {{ nullif_placeholder("(o._dts_raw_record->>'warehouse_name')") }} AS warehouse_name,
    {{ parse_numeric_safe("(o._dts_raw_record->>'in_qty')") }}::numeric(20,4) AS in_qty,
    {{ parse_numeric_safe("(o._dts_raw_record->>'in_price')") }}::numeric(20,4) AS in_price,
    {{ parse_numeric_safe("(o._dts_raw_record->>'in_mny')") }}::numeric(20,4) AS in_mny,

    {{ nullif_placeholder("(o._dts_raw_record->>'out_code')") }} AS out_code,
    {{ nullif_placeholder("(o._dts_raw_record->>'out_date')") }} AS out_date_text,
    {{ nullif_placeholder("(o._dts_raw_record->>'out_dept')") }} AS out_dept,
    {{ nullif_placeholder("(o._dts_raw_record->>'out_person')") }} AS out_person,
    {{ nullif_placeholder("(o._dts_raw_record->>'out_project_code')") }} AS out_project_code,
    {{ nullif_placeholder("(o._dts_raw_record->>'out_project_name')") }} AS out_project_name,
    {{ parse_numeric_safe("(o._dts_raw_record->>'out_qty')") }}::numeric(20,4) AS out_qty,
    {{ parse_numeric_safe("(o._dts_raw_record->>'out_price')") }}::numeric(20,4) AS out_price_raw,
    {{ parse_numeric_safe("(o._dts_raw_record->>'out_mny')") }}::numeric(20,4) AS out_mny
  FROM {{ ref('ods_api_erp_budget_exec') }} o
)

SELECT
  r.source_row_id,
  r.source_table,
  r.imported_at,
  r.batch_id,
  r.record_hash,

  r.pk_group,
  r.pk_org,
  r.budget_code,
  r.budget_name,
  r.budget_mny,
  r.expense_type_raw,
  upper(btrim(coalesce(r.expense_type_raw, ''))) AS expense_type_norm,

  r.material_code,
  r.material_name,
  r.material_spec,
  r.material_type,
  r.meas_name,

  r.praybill_code,
  r.req_dept,
  r.req_person,
  r.pray_qty,
  r.pray_price,
  r.pray_mny,

  r.ct_code,
  r.ct_mny,
  r.supplier_name,

  r.po_code,
  r.po_qty,
  r.po_price,
  r.po_mny,

  r.in_code,
  r.in_date_text,
  CASE
    WHEN r.in_date_text ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}' THEN cast(substr(r.in_date_text, 1, 10) AS date)
    ELSE NULL
  END AS in_date,
  CASE
    WHEN r.in_date_text ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}' THEN substr(r.in_date_text, 1, 7)
    ELSE NULL
  END AS in_month,
  r.warehouse_name,
  r.in_qty,
  r.in_price,
  r.in_mny,

  r.out_code,
  r.out_date_text,
  CASE
    WHEN r.out_date_text ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}' THEN cast(substr(r.out_date_text, 1, 10) AS date)
    ELSE NULL
  END AS out_date,
  CASE
    WHEN r.out_date_text ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}' THEN substr(r.out_date_text, 1, 7)
    ELSE NULL
  END AS out_month,
  r.out_dept,
  r.out_person,
  r.out_project_code,
  r.out_project_name,
  r.out_qty,
  r.out_price_raw,
  -- 仅当存在出库单号时保留出库单价，屏蔽未出库行的幽灵 out_price
  CASE WHEN r.out_code IS NOT NULL THEN r.out_price_raw ELSE NULL END AS out_price,
  r.out_mny,

  -- 源数据异常诊断标记
  (r.out_code IS NULL AND r.out_price_raw IS NOT NULL) AS is_out_ghost_price,
  (r.ct_mny IS NOT NULL AND r.ct_code IS NULL) AS is_ct_code_missing,
  (r.out_code IS NOT NULL AND r.out_project_code IS NOT NULL AND r.out_project_code <> coalesce(r.budget_code, '')) AS is_cross_project_out
FROM raw_extracted r
WHERE r.budget_code IS NOT NULL
   OR r.praybill_code IS NOT NULL
