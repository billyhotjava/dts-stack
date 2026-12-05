{{ config(materialized='table', tags=['erp', 'biz', 'dws', 'finance']) }}

-- 预算/PBS 节点级采购执行汇总（粒度：pk_org × budget_code）：
-- 各环节分别从去重后的 DWD 事实表预聚合后再关联，杜绝多环节宽表扇出。

WITH bud AS (
  SELECT * FROM {{ ref('biz_dwd_erp_budget') }}
),
pray AS (
  SELECT
    pk_org,
    budget_code,
    count(DISTINCT praybill_code)::bigint AS pray_bill_cnt,
    count(*)::bigint AS pray_line_cnt,
    sum(coalesce(pray_mny, 0)) AS pray_mny,
    min(expense_type_code) AS primary_expense_type_code,
    min(expense_type_label) AS primary_expense_type_label
  FROM {{ ref('biz_dwd_erp_pray_line') }}
  GROUP BY pk_org, budget_code
),
po AS (
  SELECT
    pk_org,
    budget_code,
    count(DISTINCT po_code)::bigint AS po_bill_cnt,
    count(*)::bigint AS po_line_cnt,
    sum(coalesce(po_mny, 0)) AS po_mny,
    count(DISTINCT supplier_name)::bigint AS supplier_cnt
  FROM {{ ref('biz_dwd_erp_po_line') }}
  GROUP BY pk_org, budget_code
),
rec AS (
  SELECT
    pk_org,
    budget_code,
    count(DISTINCT in_code)::bigint AS in_bill_cnt,
    count(*)::bigint AS in_line_cnt,
    sum(coalesce(in_mny, 0)) AS in_mny,
    sum(CASE WHEN is_order_linked THEN coalesce(in_mny, 0) ELSE 0 END) AS linked_in_mny
  FROM {{ ref('biz_dwd_erp_in_line') }}
  GROUP BY pk_org, budget_code
),
iss AS (
  SELECT
    pk_org,
    budget_code,
    count(DISTINCT out_code)::bigint AS out_bill_cnt,
    count(*)::bigint AS out_line_cnt,
    sum(coalesce(out_mny, 0)) AS out_mny,
    sum(CASE WHEN is_cross_project_out THEN 1 ELSE 0 END)::bigint AS cross_project_out_cnt
  FROM {{ ref('biz_dwd_erp_out_line') }}
  GROUP BY pk_org, budget_code
),
mat AS (
  SELECT
    pk_org,
    budget_code,
    count(DISTINCT material_code)::bigint AS material_cnt
  FROM {{ ref('biz_dwd_erp_pray_line') }}
  WHERE material_code IS NOT NULL
  GROUP BY pk_org, budget_code
)

SELECT
  b.budget_node_id,
  b.pk_group,
  b.pk_org,
  b.budget_code,
  b.budget_name,
  b.tree_scope_code,
  b.tree_scope_label,
  b.project_busi_code,
  b.project_busi_name,
  b.root_project_code,
  b.root_project_name,
  b.root_pbs_code,
  b.root_pbs_name,
  coalesce(pr.primary_expense_type_code, 'EXP-UNKNOWN') AS expense_type_code,
  coalesce(pr.primary_expense_type_label, '未分类') AS expense_type_label,

  coalesce(b.budget_mny, 0) AS budget_mny,
  round(coalesce(b.budget_mny, 0) / 10000.0, 4) AS budget_mny_wan,
  coalesce(pr.pray_mny, 0) AS pray_mny,
  round(coalesce(pr.pray_mny, 0) / 10000.0, 4) AS pray_mny_wan,
  coalesce(po.po_mny, 0) AS po_mny,
  round(coalesce(po.po_mny, 0) / 10000.0, 4) AS po_mny_wan,
  coalesce(rec.in_mny, 0) AS in_mny,
  round(coalesce(rec.in_mny, 0) / 10000.0, 4) AS in_mny_wan,
  coalesce(rec.linked_in_mny, 0) AS linked_in_mny,
  round(coalesce(rec.linked_in_mny, 0) / 10000.0, 4) AS linked_in_mny_wan,
  coalesce(iss.out_mny, 0) AS out_mny,
  round(coalesce(iss.out_mny, 0) / 10000.0, 4) AS out_mny_wan,
  -- 期间净收发参考（非正式在库结余，不含期初/调拨）
  coalesce(rec.in_mny, 0) - coalesce(iss.out_mny, 0) AS net_in_out_mny_ref,

  coalesce(pr.pray_bill_cnt, 0) AS pray_bill_cnt,
  coalesce(pr.pray_line_cnt, 0) AS pray_line_cnt,
  coalesce(po.po_bill_cnt, 0) AS po_bill_cnt,
  coalesce(po.po_line_cnt, 0) AS po_line_cnt,
  coalesce(rec.in_bill_cnt, 0) AS in_bill_cnt,
  coalesce(rec.in_line_cnt, 0) AS in_line_cnt,
  coalesce(iss.out_bill_cnt, 0) AS out_bill_cnt,
  coalesce(iss.out_line_cnt, 0) AS out_line_cnt,
  coalesce(iss.cross_project_out_cnt, 0) AS cross_project_out_cnt,
  coalesce(mat.material_cnt, 0) AS material_cnt,
  coalesce(po.supplier_cnt, 0) AS supplier_cnt,

  -- L2-10 订单金额入库率（仅关联订单路径）
  CASE
    WHEN coalesce(po.po_mny, 0) = 0 THEN NULL
    ELSE round(coalesce(rec.linked_in_mny, 0) / po.po_mny * 100.0, 2)
  END AS order_receipt_amount_rate,
  -- 参考执行率（预算口径待确认，仅用于对账参考，不作正式超预算预警）
  CASE
    WHEN coalesce(b.budget_mny, 0) = 0 THEN NULL
    ELSE round(coalesce(po.po_mny, 0) / b.budget_mny * 100.0, 2)
  END AS budget_po_exec_rate_ref,
  CASE
    WHEN coalesce(b.budget_mny, 0) = 0 THEN NULL
    ELSE round(coalesce(rec.in_mny, 0) / b.budget_mny * 100.0, 2)
  END AS budget_in_exec_rate_ref,
  (coalesce(b.budget_mny, 0) > 0 AND coalesce(pr.pray_mny, 0) > b.budget_mny) AS is_pray_over_budget_ref,
  (coalesce(b.budget_mny, 0) > 0 AND coalesce(po.po_mny, 0) > b.budget_mny) AS is_po_over_budget_ref,

  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM bud b
LEFT JOIN pray pr ON pr.pk_org = b.pk_org AND pr.budget_code = b.budget_code
LEFT JOIN po ON po.pk_org = b.pk_org AND po.budget_code = b.budget_code
LEFT JOIN rec ON rec.pk_org = b.pk_org AND rec.budget_code = b.budget_code
LEFT JOIN iss ON iss.pk_org = b.pk_org AND iss.budget_code = b.budget_code
LEFT JOIN mat ON mat.pk_org = b.pk_org AND mat.budget_code = b.budget_code
