{{ config(materialized='view', tags=['finance', 'biz', 'ads', 'research-fund']) }}

-- 从已物化的科研项目经费明细表拆分关联科室，与经费状态视图共享同一快照键。
WITH RECURSIVE department_parts(research_fund_id, dept_part, remaining) AS (
  SELECT d.research_fund_id, NULL::text, d.dept_name
  FROM {{ ref('biz_dwd_research_fund') }} d
  WHERE d.dept_name IS NOT NULL

  UNION ALL

  SELECT
    p.research_fund_id,
    regexp_replace(p.remaining, '、.*$', ''),
    regexp_replace(p.remaining, '^[^、]*、?', '')
  FROM department_parts p
  WHERE p.remaining <> ''
)
SELECT DISTINCT p.research_fund_id, btrim(p.dept_part) AS dept_name
FROM department_parts p
WHERE p.dept_part IS NOT NULL
  AND btrim(p.dept_part) <> ''
