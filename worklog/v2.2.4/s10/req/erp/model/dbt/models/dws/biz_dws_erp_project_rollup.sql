{{ config(materialized='table', tags=['erp', 'biz', 'dws', 'finance']) }}

-- 项目预算树逐级上卷汇总（粒度：project_code，关联键 budget_code = project_code）：
-- 1) 基于 dim_erp_project_tree.tree_path 前缀匹配子树全部节点；
-- 2) 请购/订单/入库/领用发生额按子树直接累加，不重复；
-- 3) 预算额采用“防父子重复贡献值”算法（若后代节点已有预算额，则父节点不重复累加自身预算额，同时输出 conflict 标记）。

WITH t AS (
  SELECT * FROM {{ ref('dim_erp_project_tree') }}
),
node_direct AS (
  SELECT
    budget_code AS project_code,
    sum(budget_mny) AS direct_budget_mny,
    sum(pray_mny) AS direct_pray_mny,
    sum(po_mny) AS direct_po_mny,
    sum(in_mny) AS direct_in_mny,
    sum(linked_in_mny) AS direct_linked_in_mny,
    sum(out_mny) AS direct_out_mny,
    sum(pray_bill_cnt)::bigint AS direct_pray_bill_cnt,
    sum(po_bill_cnt)::bigint AS direct_po_bill_cnt,
    sum(in_bill_cnt)::bigint AS direct_in_bill_cnt,
    sum(out_bill_cnt)::bigint AS direct_out_bill_cnt
  FROM {{ ref('biz_dws_erp_node_exec') }}
  GROUP BY budget_code
),
pairs AS (
  SELECT
    a.project_code AS anc_code,
    d.project_code AS desc_code,
    (a.project_code = d.project_code) AS is_self
  FROM t a
  JOIN t d ON substr(d.tree_path, 1, length(a.tree_path)) = a.tree_path
),
desc_budget_flag AS (
  SELECT
    p.anc_code AS project_code,
    max(CASE WHEN NOT p.is_self AND coalesce(nd.direct_budget_mny, 0) > 0 THEN 1 ELSE 0 END) AS has_desc_budget
  FROM pairs p
  LEFT JOIN node_direct nd ON nd.project_code = p.desc_code
  GROUP BY p.anc_code
),
contrib AS (
  SELECT
    t.project_code,
    t.is_leaf,
    CASE WHEN f.has_desc_budget = 0 THEN coalesce(nd.direct_budget_mny, 0) ELSE 0 END AS budget_contrib,
    coalesce(nd.direct_budget_mny, 0) AS direct_budget_mny,
    coalesce(nd.direct_pray_mny, 0) AS direct_pray_mny,
    coalesce(nd.direct_po_mny, 0) AS direct_po_mny,
    coalesce(nd.direct_in_mny, 0) AS direct_in_mny,
    coalesce(nd.direct_linked_in_mny, 0) AS direct_linked_in_mny,
    coalesce(nd.direct_out_mny, 0) AS direct_out_mny,
    coalesce(nd.direct_pray_bill_cnt, 0) AS direct_pray_bill_cnt,
    coalesce(nd.direct_po_bill_cnt, 0) AS direct_po_bill_cnt,
    coalesce(nd.direct_in_bill_cnt, 0) AS direct_in_bill_cnt,
    coalesce(nd.direct_out_bill_cnt, 0) AS direct_out_bill_cnt,
    (coalesce(nd.direct_pray_bill_cnt, 0) > 0) AS has_direct_pray
  FROM t
  JOIN desc_budget_flag f ON f.project_code = t.project_code
  LEFT JOIN node_direct nd ON nd.project_code = t.project_code
),
rolled AS (
  SELECT
    p.anc_code AS project_code,
    count(*)::bigint AS subtree_node_cnt,
    sum(CASE WHEN c.is_leaf THEN 1 ELSE 0 END)::bigint AS leaf_node_cnt,
    sum(CASE WHEN c.is_leaf AND c.has_direct_pray THEN 1 ELSE 0 END)::bigint AS covered_leaf_cnt,
    sum(c.budget_contrib) AS budget_mny,
    sum(c.direct_pray_mny) AS pray_mny,
    sum(c.direct_po_mny) AS po_mny,
    sum(c.direct_in_mny) AS in_mny,
    sum(c.direct_linked_in_mny) AS linked_in_mny,
    sum(c.direct_out_mny) AS out_mny,
    sum(c.direct_pray_bill_cnt)::bigint AS pray_bill_cnt,
    sum(c.direct_po_bill_cnt)::bigint AS po_bill_cnt,
    sum(c.direct_in_bill_cnt)::bigint AS in_bill_cnt,
    sum(c.direct_out_bill_cnt)::bigint AS out_bill_cnt
  FROM pairs p
  JOIN contrib c ON c.project_code = p.desc_code
  GROUP BY p.anc_code
)

SELECT
  t.project_code,
  t.project_name,
  t.parent_project_code,
  t.parent_project_name,
  t.busi_code,
  t.busi_name,
  t.root_project_code,
  t.root_project_name,
  t.tree_level,
  t.tree_path,
  t.tree_name_path,
  t.is_leaf,

  r.subtree_node_cnt,
  r.leaf_node_cnt,
  r.covered_leaf_cnt,
  CASE
    WHEN r.leaf_node_cnt = 0 THEN NULL
    ELSE round(cast(r.covered_leaf_cnt AS numeric) / r.leaf_node_cnt * 100.0, 2)
  END AS leaf_coverage_rate,

  r.budget_mny,
  round(r.budget_mny / 10000.0, 4) AS budget_mny_wan,
  c.budget_contrib,
  (f.has_desc_budget = 1 AND c.direct_budget_mny > 0) AS has_budget_conflict,

  r.pray_mny,
  round(r.pray_mny / 10000.0, 4) AS pray_mny_wan,
  r.po_mny,
  round(r.po_mny / 10000.0, 4) AS po_mny_wan,
  r.in_mny,
  round(r.in_mny / 10000.0, 4) AS in_mny_wan,
  r.linked_in_mny,
  round(r.linked_in_mny / 10000.0, 4) AS linked_in_mny_wan,
  r.out_mny,
  round(r.out_mny / 10000.0, 4) AS out_mny_wan,

  r.pray_bill_cnt,
  r.po_bill_cnt,
  r.in_bill_cnt,
  r.out_bill_cnt,

  CASE
    WHEN r.po_mny = 0 THEN NULL
    ELSE round(r.linked_in_mny / r.po_mny * 100.0, 2)
  END AS order_receipt_amount_rate,
  CASE
    WHEN r.budget_mny = 0 THEN NULL
    ELSE round(r.po_mny / r.budget_mny * 100.0, 2)
  END AS budget_po_exec_rate_ref,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM t
JOIN rolled r ON r.project_code = t.project_code
JOIN contrib c ON c.project_code = t.project_code
JOIN desc_budget_flag f ON f.project_code = t.project_code
