-- 校验项目档案树无孤立闭环节点（去重后的全部 project_code 必须全部进入 dim_erp_project_tree）

WITH src_codes AS (
  SELECT DISTINCT project_code FROM {{ ref('stg_erp__project') }}
)
SELECT s.project_code
FROM src_codes s
LEFT JOIN {{ ref('dim_erp_project_tree') }} t ON t.project_code = s.project_code
WHERE t.project_code IS NULL
