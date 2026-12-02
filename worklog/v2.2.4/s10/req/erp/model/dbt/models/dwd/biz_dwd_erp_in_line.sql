{{ config(materialized='table', tags=['erp', 'biz', 'dwd', 'finance']) }}

-- 采购入库批次事实表（L1-06 入库金额、L1-08 入库单数、L2-10 分子、L2-16 入库价差、L3-08 月度入库趋势）：
-- 1) 仅保留真实入库批次（in_code IS NOT NULL），按入库行去重，彻底消除多次出库扇出（example.json 实测原始求和虚高 56.4%）；
-- 2) 区分有订单关联（is_order_linked）与无订单关联入库批次，避免污染 L2-10 订单入库率与 L2-16 订单→入库价差。

WITH ranked AS (
  SELECT
    s.*,
    count(*) OVER (
      PARTITION BY
        coalesce(s.pk_org, ''),
        s.in_code,
        coalesce(s.po_code, ''),
        coalesce(s.budget_code, ''),
        coalesce(s.material_code, ''),
        coalesce(s.in_date_text, ''),
        coalesce(s.in_qty, -1),
        coalesce(s.in_price, -1),
        coalesce(s.in_mny, -1)
    ) AS fanout_row_cnt,
    row_number() OVER (
      PARTITION BY
        coalesce(s.pk_org, ''),
        s.in_code,
        coalesce(s.po_code, ''),
        coalesce(s.budget_code, ''),
        coalesce(s.material_code, ''),
        coalesce(s.in_date_text, ''),
        coalesce(s.in_qty, -1),
        coalesce(s.in_price, -1),
        coalesce(s.in_mny, -1)
      ORDER BY s.source_row_id
    ) AS rn
  FROM {{ ref('stg_erp__budget_exec') }} s
  WHERE s.in_code IS NOT NULL
)

SELECT
  md5(concat_ws('|',
    coalesce(r.pk_org, ''),
    r.in_code,
    coalesce(r.po_code, ''),
    coalesce(r.budget_code, ''),
    coalesce(r.material_code, ''),
    coalesce(r.in_date_text, ''),
    coalesce(cast(r.in_qty AS text), ''),
    coalesce(cast(r.in_price AS text), ''),
    coalesce(cast(r.in_mny AS text), '')
  )) AS in_line_id,
  coalesce(r.pk_group, '') AS pk_group,
  coalesce(r.pk_org, '') AS pk_org,
  r.budget_code,
  r.budget_name,
  r.praybill_code,
  r.po_code,
  (r.po_code IS NOT NULL) AS is_order_linked,
  r.in_code,
  r.in_date,
  r.in_month,
  r.in_date_text,
  r.warehouse_name,
  r.supplier_name,
  coalesce(et.standard_code, 'EXP-UNKNOWN') AS expense_type_code,
  coalesce(et.label, '未分类') AS expense_type_label,
  r.material_code,
  r.material_name,
  r.material_spec,
  r.material_type,
  r.meas_name,

  r.in_qty,
  r.in_price,
  r.in_mny,
  round(coalesce(r.in_mny, 0) / 10000.0, 4) AS in_mny_wan,

  -- 关联订单单价与批次入库价差（L2-16）
  r.po_price,
  CASE
    WHEN r.po_code IS NOT NULL AND r.in_price IS NOT NULL AND r.po_price IS NOT NULL
      THEN r.in_price - r.po_price
    ELSE NULL
  END AS in_price_diff_unit,
  CASE
    WHEN r.po_code IS NOT NULL AND r.in_price IS NOT NULL AND r.po_price IS NOT NULL AND r.in_qty IS NOT NULL
      THEN round((r.in_price - r.po_price) * r.in_qty, 4)
    ELSE NULL
  END AS in_price_diff_amount,
  CASE
    WHEN r.po_code IS NULL OR coalesce(r.po_price, 0) = 0 OR r.in_price IS NULL THEN NULL
    ELSE round((r.in_price - r.po_price) / r.po_price * 100.0, 2)
  END AS in_price_diff_rate,

  r.fanout_row_cnt,
  r.source_row_id,
  r.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM ranked r
LEFT JOIN {{ ref('dim_erp_expense_type') }} et ON et.code = r.expense_type_norm
WHERE r.rn = 1
