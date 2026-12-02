{{ config(materialized='table', tags=['erp', 'biz', 'dwd', 'finance']) }}

-- 采购请购明细事实表（L1-02 请购金额、L1-08 请购单数、L2-11 下单完成率分母）：
-- 1) 按请购行粒度对 queryData 宽表去重，消除下游多合同/多订单/分批出入库扇出造成的重复累计；
-- 2) 当前使用首期过渡去重键（保留同单同物料不同数量的真实多行，如 QG2025030400000185）；
--    待用友在 queryData 补充源端稳定行主键 pk_praybill_b 后，仅需替换下方 PARTITION BY 键，下游零改动。

WITH ranked AS (
  SELECT
    s.*,
    count(*) OVER (
      PARTITION BY
        coalesce(s.pk_org, ''),
        s.praybill_code,
        coalesce(s.budget_code, ''),
        coalesce(s.material_code, ''),
        coalesce(s.pray_qty, -1),
        coalesce(s.pray_price, -1),
        coalesce(s.pray_mny, -1)
    ) AS fanout_row_cnt,
    row_number() OVER (
      PARTITION BY
        coalesce(s.pk_org, ''),
        s.praybill_code,
        coalesce(s.budget_code, ''),
        coalesce(s.material_code, ''),
        coalesce(s.pray_qty, -1),
        coalesce(s.pray_price, -1),
        coalesce(s.pray_mny, -1)
      ORDER BY s.source_row_id
    ) AS rn
  FROM {{ ref('stg_erp__budget_exec') }} s
  WHERE s.praybill_code IS NOT NULL
)

SELECT
  md5(concat_ws('|',
    coalesce(r.pk_org, ''),
    r.praybill_code,
    coalesce(r.budget_code, ''),
    coalesce(r.material_code, ''),
    coalesce(cast(r.pray_qty AS text), ''),
    coalesce(cast(r.pray_price AS text), ''),
    coalesce(cast(r.pray_mny AS text), '')
  )) AS pray_line_id,
  coalesce(r.pk_group, '') AS pk_group,
  coalesce(r.pk_org, '') AS pk_org,
  r.budget_code,
  r.budget_name,
  r.praybill_code,
  coalesce(et.standard_code, 'EXP-UNKNOWN') AS expense_type_code,
  coalesce(et.label, '未分类') AS expense_type_label,
  r.expense_type_raw,
  r.req_dept,
  r.req_person,
  r.material_code,
  r.material_name,
  r.material_spec,
  r.material_type,
  r.meas_name,
  r.pray_qty,
  r.pray_price,
  r.pray_mny,
  round(coalesce(r.pray_mny, 0) / 10000.0, 4) AS pray_mny_wan,
  (r.pray_qty IS NOT NULL AND r.pray_price IS NOT NULL AND r.pray_mny IS NOT NULL
   AND abs(r.pray_qty * r.pray_price - r.pray_mny) > 0.05) AS has_amount_formula_diff,
  r.fanout_row_cnt,
  r.source_row_id,
  r.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM ranked r
LEFT JOIN {{ ref('dim_erp_expense_type') }} et ON et.code = r.expense_type_norm
WHERE r.rn = 1
