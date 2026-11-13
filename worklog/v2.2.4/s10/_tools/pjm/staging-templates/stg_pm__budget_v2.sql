{{ config(materialized='view', tags=['project-management-v3', 'stg', 'budget']) }}

-- 预算 STG 结构化层：仅做类型转换与占位符收敛。
-- 已执行/剩余/超支等派生口径下沉 DWD。金额按源值解析，不做单位换算。

SELECT
  o.id::bigint AS source_row_id,
  'ods_budget_v2'::text AS source_table,
  COALESCE({{ nullif_placeholder("o._dts_source_system") }}, 'excel') AS source_system,
  o._dts_import_time AS imported_at,
  -- 源库定义为 date，经平台接入落地为 varchar；统一按日期解析，两种来源类型都能处理。
  {{ pjm_parse_date("o.snapshot_date") }} AS snapshot_date,

  {{ nullif_placeholder("o.project_no") }} AS project_no,
  {{ nullif_placeholder("o.budget_no") }} AS budget_no,
  {{ nullif_placeholder("o.subtopic") }} AS subtopic,
  {{ nullif_placeholder("o.research_lab") }} AS research_lab,

  {{ parse_numeric_safe("o.budget_amount_adjusted", "万元") }}::numeric AS budget_amount,
  {{ parse_numeric_safe("o.prepaid_amount", "万元") }}::numeric        AS prepaid_amount,
  {{ parse_numeric_safe("o.book_cost_amount", "万元") }}::numeric      AS book_cost_amount,
  {{ parse_numeric_safe("o.payable_amount", "万元") }}::numeric        AS payable_amount
FROM ({{ dts_latest_snapshot(ref('ods_budget_v2'), ['project_no', 'research_lab', 'snapshot_date'], date_columns=['snapshot_date']) }}) o
