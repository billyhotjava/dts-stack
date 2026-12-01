{{ config(severity='error') }}
-- F5/S4/T03 (TC11): 校验 PJM 部门编码精确对照表与各事实表映射完整性。
-- 任何非法编码、重复映射、LOCAL_DTS 缺 DTS- 前缀或未映射业务部门均在构建期报错。

WITH mapping AS (
  SELECT * FROM {{ ref('pjm_dept_code_mapping') }}
),

invalid_format AS (
  SELECT
    'INVALID_DEPT_CODE_FORMAT'::text AS failure_type,
    COALESCE(biz_dept_name, '<NULL>') AS biz_dept_name,
    COALESCE(dept_code, '<NULL>') AS dept_code,
    'dept_code 必须为全局唯一标准 ASCII 编码，禁止空值/通配符/层级路径'::text AS detail
  FROM mapping
  WHERE biz_dept_name IS NULL
     OR btrim(biz_dept_name) = ''
     OR dept_code IS NULL
     OR btrim(dept_code) = ''
     OR dept_code !~ '^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$'
),

invalid_source AS (
  SELECT
    'INVALID_DEPT_SOURCE'::text AS failure_type,
    COALESCE(biz_dept_name, '<NULL>') AS biz_dept_name,
    COALESCE(dept_code, '<NULL>') AS dept_code,
    'dept_source 仅允许 MDM 或 LOCAL_DTS，且 LOCAL_DTS 必须以 DTS- 开头'::text AS detail
  FROM mapping
  WHERE dept_source IS NULL
     OR dept_source NOT IN ('MDM', 'LOCAL_DTS')
     OR (dept_source = 'LOCAL_DTS' AND dept_code NOT LIKE 'DTS-%')
),

duplicate_biz_name AS (
  SELECT
    'DUPLICATE_BIZ_DEPT_NAME'::text AS failure_type,
    biz_dept_name,
    string_agg(dept_code, ',') AS dept_code,
    '同一业务部门名称禁止映射到多个 dept_code（仅允许精确 1:1 对照）'::text AS detail
  FROM mapping
  GROUP BY biz_dept_name
  HAVING COUNT(*) > 1
),

duplicate_active_code AS (
  SELECT
    'DUPLICATE_ACTIVE_DEPT_CODE'::text AS failure_type,
    string_agg(biz_dept_name, ',') AS biz_dept_name,
    dept_code,
    '启用的 dept_code 在 PJM 精确对照表中必须唯一（不做上下级递归合并）'::text AS detail
  FROM mapping
  WHERE is_active = true
  GROUP BY dept_code
  HAVING COUNT(*) > 1
),

unmapped_project_nodes AS (
  SELECT
    'UNMAPPED_PROJECT_NODE_DEPT'::text AS failure_type,
    d.dept AS biz_dept_name,
    '<UNMAPPED>'::text AS dept_code,
    concat('biz_dwd_project_node_v2 未映射记录数=', COUNT(*))::text AS detail
  FROM {{ ref('biz_dwd_project_node_v2') }} d
  WHERE d.dept IS NOT NULL
    AND d.resp_dept_code IS NULL
  GROUP BY d.dept
),

unmapped_quality AS (
  SELECT
    'UNMAPPED_QUALITY_DEPT'::text AS failure_type,
    d.dept AS biz_dept_name,
    '<UNMAPPED>'::text AS dept_code,
    concat('biz_dwd_quality_issue_v2 未映射记录数=', COUNT(*))::text AS detail
  FROM {{ ref('biz_dwd_quality_issue_v2') }} d
  WHERE d.dept IS NOT NULL
    AND d.resp_dept_code IS NULL
  GROUP BY d.dept
),

unmapped_risk AS (
  SELECT
    'UNMAPPED_RISK_DEPT'::text AS failure_type,
    d.dept AS biz_dept_name,
    '<UNMAPPED>'::text AS dept_code,
    concat('biz_dwd_risk_info_v2 未映射记录数=', COUNT(*))::text AS detail
  FROM {{ ref('biz_dwd_risk_info_v2') }} d
  WHERE d.dept IS NOT NULL
    AND d.resp_dept_code IS NULL
  GROUP BY d.dept
),

unmapped_tech_state AS (
  SELECT
    'UNMAPPED_TECH_STATE_DEPT'::text AS failure_type,
    d.dept AS biz_dept_name,
    '<UNMAPPED>'::text AS dept_code,
    concat('biz_dwd_tech_state_v2 未映射记录数=', COUNT(*))::text AS detail
  FROM {{ ref('biz_dwd_tech_state_v2') }} d
  WHERE d.dept IS NOT NULL
    AND d.resp_dept_code IS NULL
  GROUP BY d.dept
),

unmapped_budget AS (
  SELECT
    'UNMAPPED_BUDGET_LAB'::text AS failure_type,
    d.research_lab AS biz_dept_name,
    '<UNMAPPED>'::text AS dept_code,
    concat('biz_dwd_budget_v2 未映射记录数=', COUNT(*))::text AS detail
  FROM {{ ref('biz_dwd_budget_v2') }} d
  WHERE d.research_lab IS NOT NULL
    AND d.resp_dept_code IS NULL
  GROUP BY d.research_lab
)

SELECT * FROM invalid_format
UNION ALL SELECT * FROM invalid_source
UNION ALL SELECT * FROM duplicate_biz_name
UNION ALL SELECT * FROM duplicate_active_code
UNION ALL SELECT * FROM unmapped_project_nodes
UNION ALL SELECT * FROM unmapped_quality
UNION ALL SELECT * FROM unmapped_risk
UNION ALL SELECT * FROM unmapped_tech_state
UNION ALL SELECT * FROM unmapped_budget
