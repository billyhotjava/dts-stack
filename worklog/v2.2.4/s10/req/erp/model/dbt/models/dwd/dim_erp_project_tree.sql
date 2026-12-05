{{ config(materialized='table', tags=['erp', 'dim', 'dwd', 'finance']) }}

-- 项目预算维度树（来源于 /nccloud/api/pim/bi/queryProject）：
-- 1) 以 project_code 为唯一节点键，递归展开层级、根节点、路径与末级标记；
-- 2) 起点兼容全量树（parent_project_code IS NULL）与局部截断子树（父节点未出现在当前集合中）；
-- 3) 通过文本路径 LIKE 防环，保证最大深度 20 内安全收敛。

WITH RECURSIVE dedup AS (
  SELECT
    project_code,
    project_name,
    parent_project_code,
    parent_project_name,
    busi_code,
    busi_name,
    source_row_id,
    imported_at,
    count(*) OVER (PARTITION BY project_code) AS source_dup_cnt,
    row_number() OVER (PARTITION BY project_code ORDER BY source_row_id) AS rn
  FROM {{ ref('stg_erp__project') }}
),
base AS (
  SELECT
    project_code,
    project_name,
    parent_project_code,
    parent_project_name,
    busi_code,
    busi_name,
    source_row_id,
    imported_at,
    source_dup_cnt
  FROM dedup
  WHERE rn = 1
),
tree AS (
  SELECT
    b.project_code,
    b.project_name,
    b.parent_project_code,
    b.parent_project_name,
    b.busi_code,
    b.busi_name,
    b.project_code AS root_project_code,
    b.project_name AS root_project_name,
    1 AS tree_level,
    '/' || b.project_code || '/' AS tree_path,
    coalesce(b.project_name, b.project_code) AS tree_name_path,
    (b.parent_project_code IS NOT NULL) AS has_missing_parent,
    b.source_row_id,
    b.imported_at,
    b.source_dup_cnt
  FROM base b
  WHERE b.parent_project_code IS NULL
     OR NOT EXISTS (SELECT 1 FROM base p WHERE p.project_code = b.parent_project_code)

  UNION ALL

  SELECT
    c.project_code,
    c.project_name,
    c.parent_project_code,
    c.parent_project_name,
    coalesce(c.busi_code, t.busi_code) AS busi_code,
    coalesce(c.busi_name, t.busi_name) AS busi_name,
    t.root_project_code,
    t.root_project_name,
    t.tree_level + 1 AS tree_level,
    t.tree_path || c.project_code || '/' AS tree_path,
    t.tree_name_path || ' / ' || coalesce(c.project_name, c.project_code) AS tree_name_path,
    false AS has_missing_parent,
    c.source_row_id,
    c.imported_at,
    c.source_dup_cnt
  FROM base c
  JOIN tree t ON c.parent_project_code = t.project_code
  WHERE t.tree_level < 20
    AND NOT (t.tree_path LIKE '%/' || c.project_code || '/%')
),
child_counts AS (
  SELECT
    parent_project_code AS project_code,
    count(*)::integer AS child_cnt
  FROM base
  WHERE parent_project_code IS NOT NULL
  GROUP BY parent_project_code
)

SELECT
  t.project_code,
  t.project_name,
  t.parent_project_code,
  t.parent_project_name,
  coalesce(t.busi_code, 'UNCLASSIFIED') AS busi_code,
  coalesce(t.busi_name, '未分类') AS busi_name,
  t.root_project_code,
  t.root_project_name,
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
LEFT JOIN child_counts cc ON cc.project_code = t.project_code
