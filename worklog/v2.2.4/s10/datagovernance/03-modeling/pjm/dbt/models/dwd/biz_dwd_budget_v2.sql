{{ config(materialized='table', tags=['project-management-v3', 'biz', 'dwd', 'budget']) }}

-- 预算事实表 — 科研经费三本账快照
-- 已执行 = 预付账款 + 账面成本 + 应付账款（口径冻结：三项合计）
-- 无枚举/分类字段，不需要 canonical/alias dim；研究室直接取值（对齐其他域 dept）

WITH stg AS (
  SELECT * FROM {{ ref('stg_pm__budget_v2') }}
  WHERE project_no IS NOT NULL
    AND budget_no IS NOT NULL
    AND snapshot_date IS NOT NULL
),
derived AS (
  SELECT
    s.*,
    COALESCE(s.budget_amount, 0)                                                  AS budget_amount_f,
    (COALESCE(s.prepaid_amount, 0)
      + COALESCE(s.book_cost_amount, 0)
      + COALESCE(s.payable_amount, 0))                                            AS executed_amount,
    dm.dept_code                                                                  AS resp_dept_code
  FROM stg s
  LEFT JOIN {{ ref('pjm_dept_code_mapping') }} dm
    ON dm.biz_dept_name = s.research_lab
   AND dm.is_active = true
)

SELECT
  concat('budget:', d.project_no, ':', to_char(d.snapshot_date, 'YYYYMMDD'), ':', d.budget_no) AS budget_id,

  d.source_row_id,
  d.source_table,
  d.source_system,
  d.imported_at AS source_imported_at,

  d.project_no,
  d.budget_no,
  d.subtopic,
  d.research_lab,

  -- 三本账原始金额（NULL 归 0 便于汇总）
  COALESCE(d.budget_amount, 0)        AS budget_amount,
  COALESCE(d.prepaid_amount, 0)       AS prepaid_amount,
  COALESCE(d.book_cost_amount, 0)     AS book_cost_amount,
  COALESCE(d.payable_amount, 0)       AS payable_amount,

  -- 派生口径
  d.executed_amount,
  (d.budget_amount_f - d.executed_amount)                                         AS remaining_amount,
  GREATEST(0, d.executed_amount - d.budget_amount_f)                              AS overrun_amount,
  CASE WHEN d.executed_amount > d.budget_amount_f THEN true ELSE false END        AS is_overrun,
  CASE WHEN d.budget_amount_f = 0 THEN NULL
       ELSE ROUND(d.executed_amount / d.budget_amount_f * 100, 2)
  END AS execution_rate_line,

  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time,
  d.snapshot_date,
  (d.snapshot_date = MAX(d.snapshot_date) OVER (PARTITION BY d.project_no, d.research_lab)) AS is_latest_snapshot,
  d.resp_dept_code
FROM derived d
