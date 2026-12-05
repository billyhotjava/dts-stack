{{ config(materialized='view', tags=['erp', 'stg', 'finance']) }}

-- 用友 ERP PBS 档案 STG（/nccloud/api/pim/bi/queryPBS）：
-- 字段：code、name、fcode、fname；与 queryData 通过 code = budget_code、name = budget_name 关联。

SELECT
  o.id::bigint AS source_row_id,
  'ods_api_erp_pbs'::text AS source_table,
  cast(o._dts_import_time AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS imported_at,
  o._dts_batch_id AS batch_id,

  {{ nullif_placeholder("(o._dts_raw_record->>'code')") }} AS pbs_code,
  {{ nullif_placeholder("(o._dts_raw_record->>'name')") }} AS pbs_name,
  {{ nullif_placeholder("(o._dts_raw_record->>'fcode')") }} AS parent_pbs_code,
  {{ nullif_placeholder("(o._dts_raw_record->>'fname')") }} AS parent_pbs_name
FROM {{ ref('ods_api_erp_pbs') }} o
WHERE {{ nullif_placeholder("(o._dts_raw_record->>'code')") }} IS NOT NULL
