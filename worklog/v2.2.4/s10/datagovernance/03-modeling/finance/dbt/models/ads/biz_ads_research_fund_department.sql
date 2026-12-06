{{ config(materialized='view', tags=['finance', 'biz', 'ads', 'research-fund']) }}

-- 使用同一有效批次的经费记录键，兼容保留在单个单元格中的多个科室。
WITH RECURSIVE department_parts(research_fund_id, dept_part, remaining) AS (
  SELECT s.research_fund_id, NULL::text, s.dept_name
  FROM {{ ref('stg_fin__research_fund') }} s
  WHERE s.dept_name IS NOT NULL

  UNION ALL

  SELECT
    p.research_fund_id,
    regexp_replace(p.remaining, '、.*$', ''),
    regexp_replace(p.remaining, '^[^、]*、?', '')
  FROM department_parts p
  WHERE p.remaining <> ''
), departments AS (
  SELECT p.research_fund_id, {{ nullif_placeholder("p.dept_part") }} AS dept_name
  FROM department_parts p
)
SELECT DISTINCT d.research_fund_id, d.dept_name
FROM departments d
WHERE d.dept_name IS NOT NULL
