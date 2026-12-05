{{ config(materialized='table', tags=['erp', 'dim', 'dwd', 'finance']) }}

-- PBS 维度树（来源于 /nccloud/api/pim/bi/queryPBS）：
-- 1) 以 pbs_code 为唯一节点键，递归展开层级、根节点、路径与末级标记；
-- 2) 末级节点定义：在完整 PBS 树中未被任何 parent_pbs_code 引用的节点（支撑 L1-12、L4-03）。

WITH RECURSIVE dedup AS (
  SELECT
    pbs_code,
    pbs_name,
    parent_pbs_code,
    parent_pbs_name,
    source_row_id,
    imported_at,
    count(*) OVER (PARTITION BY pbs_code) AS source_dup_cnt,
    row_number() OVER (PARTITION BY pbs_code ORDER BY source_row_id) AS rn
  FROM {{ ref('stg_erp__pbs') }}
),
base AS (
  SELECT
    pbs_code,
    pbs_name,
    parent_pbs_code,
    parent_pbs_name,
    source_row_id,
    imported_at,
    source_dup_cnt
  FROM dedup
  WHERE rn = 1
),
tree AS (
  SELECT
    b.pbs_code,
    b.pbs_name,
    b.parent_pbs_code,
    b.parent_pbs_name,
    b.pbs_code AS root_pbs_code,
    b.pbs_name AS root_pbs_name,
    1 AS tree_level,
    '/' || b.pbs_code || '/' AS tree_path,
    coalesce(b.pbs_name, b.pbs_code) AS tree_name_path,
    (b.parent_pbs_code IS NOT NULL) AS has_missing_parent,
    b.source_row_id,
    b.imported_at,
    b.source_dup_cnt
  FROM base b
  WHERE b.parent_pbs_code IS NULL
     OR NOT EXISTS (SELECT 1 FROM base p WHERE p.pbs_code = b.parent_pbs_code)

  UNION ALL

  SELECT
    c.pbs_code,
    c.pbs_name,
    c.parent_pbs_code,
    c.parent_pbs_name,
    t.root_pbs_code,
    t.root_pbs_name,
    t.tree_level + 1 AS tree_level,
    t.tree_path || c.pbs_code || '/' AS tree_path,
    t.tree_name_path || ' / ' || coalesce(c.pbs_name, c.pbs_code) AS tree_name_path,
    false AS has_missing_parent,
    c.source_row_id,
    c.imported_at,
    c.source_dup_cnt
  FROM base c
  JOIN tree t ON c.parent_pbs_code = t.pbs_code
  WHERE t.tree_level < 20
    AND NOT (t.tree_path LIKE '%/' || c.pbs_code || '/%')
),
child_counts AS (
  SELECT
    parent_pbs_code AS pbs_code,
    count(*)::integer AS child_cnt
  FROM base
  WHERE parent_pbs_code IS NOT NULL
  GROUP BY parent_pbs_code
)

SELECT
  t.pbs_code,
  t.pbs_name,
  t.parent_pbs_code,
  t.parent_pbs_name,
  t.root_pbs_code,
  t.root_pbs_name,
  t.tree_level,
  t.tree_path,
  t.tree_name_path,
  coalesce(cc.child_cnt, 0) AS child_cnt,
  (coalesce(cc.child_cnt, 0) = 0) AS is_leaf,
  t.has_missing_parent,
  t.source_dup_cnt,
  t.source_row_id,
  t.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM tree t
LEFT JOIN child_counts cc ON cc.pbs_code = t.pbs_code
