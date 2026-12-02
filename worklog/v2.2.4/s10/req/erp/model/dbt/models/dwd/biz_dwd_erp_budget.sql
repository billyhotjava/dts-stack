{{ config(materialized='table', tags=['erp', 'biz', 'dwd', 'finance']) }}

-- 项目预算节点事实表（粒度：pk_org × budget_code）：
-- 1) 消除宽表按请购/订单/出入库展开引起的 budget_mny 重复累计（example.json 实测原始求和虚高 18.7%）；
-- 2) 分别左连接 dim_erp_project_tree（budget_code = project_code）与 dim_erp_pbs_tree（budget_code = pbs_code），
--    通过 tree_scope_code 显式标记节点归属，防止两棵树被误合并求和；
-- 3) 风险声明：当前 budget_mny 仅来自 queryData（请购驱动），尚未发起请购的项目预算不在此表；
--    待用友在 queryProject 补充 budget_mny 后可扩展为全项目预算口径。

WITH agg AS (
  SELECT
    coalesce(s.pk_group, '') AS pk_group,
    coalesce(s.pk_org, '') AS pk_org,
    s.budget_code,
    max(s.budget_name) AS budget_name,
    max(s.budget_mny) AS budget_mny,
    min(s.budget_mny) AS budget_mny_min,
    count(*)::bigint AS source_exec_row_cnt,
    min(s.source_row_id) AS first_source_row_id,
    max(s.imported_at) AS imported_at
  FROM {{ ref('stg_erp__budget_exec') }} s
  WHERE s.budget_code IS NOT NULL
  GROUP BY coalesce(s.pk_group, ''), coalesce(s.pk_org, ''), s.budget_code
),
typed AS (
  SELECT
    a.*,
    p.project_code,
    p.project_name,
    p.busi_code AS project_busi_code,
    p.busi_name AS project_busi_name,
    p.root_project_code,
    p.root_project_name,
    p.tree_level AS project_tree_level,
    p.is_leaf AS is_project_leaf,
    pb.pbs_code,
    pb.pbs_name,
    pb.root_pbs_code,
    pb.root_pbs_name,
    pb.tree_level AS pbs_tree_level,
    pb.is_leaf AS is_pbs_leaf,
    CASE
      WHEN p.project_code IS NOT NULL AND pb.pbs_code IS NOT NULL THEN 'BOTH'
      WHEN p.project_code IS NOT NULL THEN 'PROJECT'
      WHEN pb.pbs_code IS NOT NULL THEN 'PBS'
      ELSE 'UNMAPPED'
    END AS raw_tree_scope
  FROM agg a
  LEFT JOIN {{ ref('dim_erp_project_tree') }} p ON p.project_code = a.budget_code
  LEFT JOIN {{ ref('dim_erp_pbs_tree') }} pb ON pb.pbs_code = a.budget_code
)

SELECT
  md5(concat_ws('|', t.pk_org, t.budget_code)) AS budget_node_id,
  t.pk_group,
  t.pk_org,
  t.budget_code,
  coalesce(t.budget_name, t.project_name, t.pbs_name) AS budget_name,
  t.budget_mny,
  round(coalesce(t.budget_mny, 0) / 10000.0, 4) AS budget_mny_wan,
  (t.budget_mny IS NOT NULL AND t.budget_mny_min IS NOT NULL AND t.budget_mny <> t.budget_mny_min) AS has_budget_mny_conflict,

  coalesce(ts.standard_code, 'TS-UNMAPPED') AS tree_scope_code,
  coalesce(ts.label, '未匹配档案树') AS tree_scope_label,
  (t.project_code IS NOT NULL AND t.budget_name IS NOT NULL AND t.project_name IS NOT NULL AND t.budget_name <> t.project_name) AS is_project_name_mismatch,
  (t.pbs_code IS NOT NULL AND t.budget_name IS NOT NULL AND t.pbs_name IS NOT NULL AND t.budget_name <> t.pbs_name) AS is_pbs_name_mismatch,

  coalesce(t.project_busi_code, 'UNCLASSIFIED') AS project_busi_code,
  coalesce(t.project_busi_name, '未分类') AS project_busi_name,
  t.root_project_code,
  t.root_project_name,
  t.project_tree_level,
  t.is_project_leaf,
  t.root_pbs_code,
  t.root_pbs_name,
  t.pbs_tree_level,
  t.is_pbs_leaf,

  t.source_exec_row_cnt,
  t.first_source_row_id,
  t.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM typed t
LEFT JOIN {{ ref('dim_erp_tree_scope') }} ts ON ts.code = t.raw_tree_scope
