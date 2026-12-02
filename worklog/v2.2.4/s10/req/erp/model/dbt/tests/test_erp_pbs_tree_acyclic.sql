-- 校验 PBS 树无孤立闭环节点，且顶层节点上卷末级数之和等于全局末级节点总数

WITH src_codes AS (
  SELECT DISTINCT pbs_code FROM {{ ref('stg_erp__pbs') }}
),
missing_nodes AS (
  SELECT s.pbs_code AS detail
  FROM src_codes s
  LEFT JOIN {{ ref('dim_erp_pbs_tree') }} t ON t.pbs_code = s.pbs_code
  WHERE t.pbs_code IS NULL
),
leaf_check AS (
  SELECT 'leaf_sum_mismatch'::text AS detail
  WHERE (SELECT count(*) FROM {{ ref('dim_erp_pbs_tree') }} WHERE is_leaf)
     <> (SELECT coalesce(sum(leaf_node_cnt), 0) FROM {{ ref('biz_dws_erp_pbs_rollup') }} WHERE tree_level = 1)
)
SELECT detail FROM missing_nodes
UNION ALL
SELECT detail FROM leaf_check
