{{ config(materialized='table', tags=['erp', 'biz', 'dwd', 'finance']) }}

-- 材料出库明细事实表（L1-07 领用金额、L1-08 出库单数、L3-09 月度领用趋势）：
-- 1) 严格过滤 out_code IS NOT NULL，彻底屏蔽未出库行携带的幽灵 out_price；
-- 2) 显式保留采购预算节点（budget_code）与实际领用项目（out_project_code）及 is_cross_project_out 标记，
--    供跨项目领料口径切换与业务核对；
-- 3) in_to_out_days_ref 仅作同行日期差参考，正式 L4-07 须待用友确认批次关联规则。

WITH ranked AS (
  SELECT
    s.*,
    row_number() OVER (
      PARTITION BY
        coalesce(s.pk_org, ''),
        s.out_code,
        coalesce(s.in_code, ''),
        coalesce(s.budget_code, ''),
        coalesce(s.material_code, ''),
        coalesce(s.out_date_text, ''),
        coalesce(s.out_qty, -1),
        coalesce(s.out_mny, -1)
      ORDER BY s.source_row_id
    ) AS rn
  FROM {{ ref('stg_erp__budget_exec') }} s
  WHERE s.out_code IS NOT NULL
)

SELECT
  md5(concat_ws('|',
    coalesce(r.pk_org, ''),
    r.out_code,
    coalesce(r.in_code, ''),
    coalesce(r.budget_code, ''),
    coalesce(r.material_code, ''),
    coalesce(r.out_date_text, ''),
    coalesce(cast(r.out_qty AS text), ''),
    coalesce(cast(r.out_mny AS text), '')
  )) AS out_line_id,
  coalesce(r.pk_group, '') AS pk_group,
  coalesce(r.pk_org, '') AS pk_org,
  r.budget_code,
  r.budget_name,
  r.out_project_code,
  r.out_project_name,
  r.is_cross_project_out,
  r.in_code,
  r.in_date,
  r.out_code,
  r.out_date,
  r.out_month,
  r.out_date_text,
  r.out_dept,
  r.out_person,
  r.warehouse_name,
  coalesce(et.standard_code, 'EXP-UNKNOWN') AS expense_type_code,
  coalesce(et.label, '未分类') AS expense_type_label,
  r.material_code,
  r.material_name,
  r.material_spec,
  r.material_type,
  r.meas_name,

  r.out_qty,
  r.out_price,
  r.out_mny,
  round(coalesce(r.out_mny, 0) / 10000.0, 4) AS out_mny_wan,
  CASE
    WHEN r.in_date IS NOT NULL AND r.out_date IS NOT NULL THEN cast(r.out_date - r.in_date AS integer)
    ELSE NULL
  END AS in_to_out_days_ref,

  r.source_row_id,
  r.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM ranked r
LEFT JOIN {{ ref('dim_erp_expense_type') }} et ON et.code = r.expense_type_norm
WHERE r.rn = 1
