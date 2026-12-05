{{ config(materialized='table', tags=['erp', 'biz', 'dws', 'finance']) }}

-- 物料同单位数量与金额执行进度汇总（L2-10 订单数量入库率、L2-11 下单完成率）：
-- 严格按 pk_org × budget_code × material_code × meas_name 分组，杜绝跨计量单位（个/千克/米）混加。

WITH pray AS (
  SELECT
    pk_org,
    budget_code,
    max(budget_name) AS budget_name,
    material_code,
    max(material_name) AS material_name,
    coalesce(meas_name, '缺失单位') AS meas_name,
    sum(coalesce(pray_qty, 0)) AS pray_qty,
    sum(coalesce(pray_mny, 0)) AS pray_mny
  FROM {{ ref('biz_dwd_erp_pray_line') }}
  WHERE material_code IS NOT NULL
  GROUP BY pk_org, budget_code, material_code, coalesce(meas_name, '缺失单位')
),
po AS (
  SELECT
    pk_org,
    budget_code,
    material_code,
    coalesce(meas_name, '缺失单位') AS meas_name,
    sum(coalesce(po_qty, 0)) AS po_qty,
    sum(coalesce(po_mny, 0)) AS po_mny
  FROM {{ ref('biz_dwd_erp_po_line') }}
  WHERE material_code IS NOT NULL
  GROUP BY pk_org, budget_code, material_code, coalesce(meas_name, '缺失单位')
),
rec AS (
  SELECT
    pk_org,
    budget_code,
    material_code,
    coalesce(meas_name, '缺失单位') AS meas_name,
    sum(CASE WHEN is_order_linked THEN coalesce(in_qty, 0) ELSE 0 END) AS linked_in_qty,
    sum(CASE WHEN is_order_linked THEN coalesce(in_mny, 0) ELSE 0 END) AS linked_in_mny,
    sum(coalesce(in_qty, 0)) AS total_in_qty,
    sum(coalesce(in_mny, 0)) AS total_in_mny
  FROM {{ ref('biz_dwd_erp_in_line') }}
  WHERE material_code IS NOT NULL
  GROUP BY pk_org, budget_code, material_code, coalesce(meas_name, '缺失单位')
),
iss AS (
  SELECT
    pk_org,
    budget_code,
    material_code,
    coalesce(meas_name, '缺失单位') AS meas_name,
    sum(coalesce(out_qty, 0)) AS out_qty,
    sum(coalesce(out_mny, 0)) AS out_mny
  FROM {{ ref('biz_dwd_erp_out_line') }}
  WHERE material_code IS NOT NULL
  GROUP BY pk_org, budget_code, material_code, coalesce(meas_name, '缺失单位')
)

SELECT
  md5(concat_ws('|', p.pk_org, p.budget_code, p.material_code, p.meas_name)) AS material_progress_id,
  p.pk_org,
  p.budget_code,
  p.budget_name,
  coalesce(b.project_busi_code, 'UNCLASSIFIED') AS project_busi_code,
  coalesce(b.project_busi_name, '未分类') AS project_busi_name,
  p.material_code,
  p.material_name,
  p.meas_name,

  p.pray_qty,
  coalesce(o.po_qty, 0) AS po_qty,
  coalesce(r.linked_in_qty, 0) AS linked_in_qty,
  coalesce(r.total_in_qty, 0) AS total_in_qty,
  coalesce(i.out_qty, 0) AS out_qty,

  p.pray_mny,
  coalesce(o.po_mny, 0) AS po_mny,
  coalesce(r.linked_in_mny, 0) AS linked_in_mny,
  coalesce(r.total_in_mny, 0) AS total_in_mny,
  coalesce(i.out_mny, 0) AS out_mny,

  -- L2-11 下单完成率（同物料同单位）
  CASE
    WHEN p.pray_qty = 0 THEN NULL
    ELSE round(coalesce(o.po_qty, 0) / p.pray_qty * 100.0, 2)
  END AS po_completion_rate,
  -- L2-10 订单数量入库率（同物料同单位、仅关联订单）
  CASE
    WHEN coalesce(o.po_qty, 0) = 0 THEN NULL
    ELSE round(coalesce(r.linked_in_qty, 0) / o.po_qty * 100.0, 2)
  END AS order_receipt_qty_rate,

  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM pray p
LEFT JOIN po o
  ON o.pk_org = p.pk_org AND o.budget_code = p.budget_code AND o.material_code = p.material_code AND o.meas_name = p.meas_name
LEFT JOIN rec r
  ON r.pk_org = p.pk_org AND r.budget_code = p.budget_code AND r.material_code = p.material_code AND r.meas_name = p.meas_name
LEFT JOIN iss i
  ON i.pk_org = p.pk_org AND i.budget_code = p.budget_code AND i.material_code = p.material_code AND i.meas_name = p.meas_name
LEFT JOIN {{ ref('biz_dwd_erp_budget') }} b
  ON b.pk_org = p.pk_org AND b.budget_code = p.budget_code
