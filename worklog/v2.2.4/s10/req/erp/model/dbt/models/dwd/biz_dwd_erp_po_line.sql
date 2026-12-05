{{ config(materialized='table', tags=['erp', 'biz', 'dwd', 'finance']) }}

-- 采购订单明细事实表（L1-04 订单金额、L1-08 订单数、L2-10 分母、L2-11 分子、L2-15 采购价差）：
-- 1) 仅覆盖已生成采购订单的业务行（po_code IS NOT NULL），消除分批入库/多次出库导致的订单行重复；
-- 2) 同步保留同宽行请购单价以计算行级采购价差（L2-15）；
-- 3) 待用友补充源端订单行主键 pk_order_b 后直接替换 PARTITION BY 键。

WITH ranked AS (
  SELECT
    s.*,
    max(CASE WHEN s.ct_mny IS NOT NULL THEN 1 ELSE 0 END) OVER (
      PARTITION BY
        coalesce(s.pk_org, ''),
        s.po_code,
        coalesce(s.praybill_code, ''),
        coalesce(s.budget_code, ''),
        coalesce(s.material_code, ''),
        coalesce(s.po_qty, -1),
        coalesce(s.po_price, -1),
        coalesce(s.po_mny, -1)
    ) AS has_contract_flag,
    max(s.ct_mny) OVER (
      PARTITION BY
        coalesce(s.pk_org, ''),
        s.po_code,
        coalesce(s.praybill_code, ''),
        coalesce(s.budget_code, ''),
        coalesce(s.material_code, ''),
        coalesce(s.po_qty, -1),
        coalesce(s.po_price, -1),
        coalesce(s.po_mny, -1)
    ) AS ct_mny_ref,
    count(*) OVER (
      PARTITION BY
        coalesce(s.pk_org, ''),
        s.po_code,
        coalesce(s.praybill_code, ''),
        coalesce(s.budget_code, ''),
        coalesce(s.material_code, ''),
        coalesce(s.po_qty, -1),
        coalesce(s.po_price, -1),
        coalesce(s.po_mny, -1)
    ) AS fanout_row_cnt,
    row_number() OVER (
      PARTITION BY
        coalesce(s.pk_org, ''),
        s.po_code,
        coalesce(s.praybill_code, ''),
        coalesce(s.budget_code, ''),
        coalesce(s.material_code, ''),
        coalesce(s.po_qty, -1),
        coalesce(s.po_price, -1),
        coalesce(s.po_mny, -1)
      ORDER BY s.source_row_id
    ) AS rn
  FROM {{ ref('stg_erp__budget_exec') }} s
  WHERE s.po_code IS NOT NULL
)

SELECT
  md5(concat_ws('|',
    coalesce(r.pk_org, ''),
    r.po_code,
    coalesce(r.praybill_code, ''),
    coalesce(r.budget_code, ''),
    coalesce(r.material_code, ''),
    coalesce(cast(r.po_qty AS text), ''),
    coalesce(cast(r.po_price AS text), ''),
    coalesce(cast(r.po_mny AS text), '')
  )) AS po_line_id,
  coalesce(r.pk_group, '') AS pk_group,
  coalesce(r.pk_org, '') AS pk_org,
  r.budget_code,
  r.budget_name,
  r.praybill_code,
  r.po_code,
  r.ct_code,
  (r.has_contract_flag = 1) AS has_contract_amount,
  r.ct_mny_ref,
  r.supplier_name,
  coalesce(et.standard_code, 'EXP-UNKNOWN') AS expense_type_code,
  coalesce(et.label, '未分类') AS expense_type_label,
  r.material_code,
  r.material_name,
  r.material_spec,
  r.material_type,
  r.meas_name,

  r.po_qty,
  r.po_price,
  r.po_mny,
  round(coalesce(r.po_mny, 0) / 10000.0, 4) AS po_mny_wan,

  -- 关联请购价格与行级采购价差（L2-15）
  r.pray_qty,
  r.pray_price,
  r.pray_mny,
  CASE
    WHEN r.po_price IS NOT NULL AND r.pray_price IS NOT NULL THEN r.po_price - r.pray_price
    ELSE NULL
  END AS price_diff_unit,
  CASE
    WHEN r.po_price IS NOT NULL AND r.pray_price IS NOT NULL AND r.po_qty IS NOT NULL
      THEN round((r.po_price - r.pray_price) * r.po_qty, 4)
    ELSE NULL
  END AS price_diff_amount,
  CASE
    WHEN coalesce(r.pray_price, 0) = 0 OR r.po_price IS NULL THEN NULL
    ELSE round((r.po_price - r.pray_price) / r.pray_price * 100.0, 2)
  END AS price_diff_rate,

  r.fanout_row_cnt,
  r.source_row_id,
  r.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM ranked r
LEFT JOIN {{ ref('dim_erp_expense_type') }} et ON et.code = r.expense_type_norm
WHERE r.rn = 1
