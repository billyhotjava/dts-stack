{{ config(materialized='table', tags=['finance', 'biz', 'dwd', 'aux-balance-personal']) }}

-- 个人往来余额明细事实：一行 = 科目 × 职工的一条余额。
-- 源数据只有带符号余额：借方余额 = 正余额，贷方余额 = 负余额的绝对值，净余额 = 原值。
-- 财务关注按 dim_personal_attention_level 的规则判定。

WITH classified AS (
  SELECT
    s.*,
    substr(s.subject_code, 1, 4) AS subject_code_prefix,
    coalesce(p.subject_category_code, 'OTHER') AS subject_category_code
  FROM {{ ref('stg_fin__aux_balance_personal') }} s
  LEFT JOIN {{ ref('dim_personal_subject_code_prefix') }} p
    ON p.prefix = substr(s.subject_code, 1, 4)
),
large_loan AS (
  SELECT threshold_amount FROM {{ ref('dim_personal_attention_level') }} WHERE code = 'LARGE_LOAN'
),
judged AS (
  SELECT
    c.*,
    CASE
      WHEN c.balance IS NULL THEN 'UNKNOWN'
      WHEN c.balance = 0 THEN 'SETTLED'
      WHEN c.balance < 0 THEN 'CREDIT'
      WHEN c.subject_category_code = 'RECEIVABLE_LOAN' AND c.balance >= (SELECT threshold_amount FROM large_loan) THEN 'LARGE_LOAN'
      WHEN c.subject_category_code = 'RECEIVABLE_LOAN' THEN 'OUTSTANDING'
      ELSE 'DEBIT_REVIEW'
    END AS attention_code,
    CASE WHEN c.balance > 0 THEN 'debit' WHEN c.balance < 0 THEN 'credit' WHEN c.balance = 0 THEN 'zero' ELSE 'unknown' END AS balance_direction
  FROM classified c
)

SELECT
  j.source_row_id AS personal_balance_id,
  j.source_row_id,
  j.source_table,

  j.subject_code,
  j.subject_code_prefix,
  j.subject_name,
  j.subject_category_code,
  sc.label AS subject_category_label,
  sc.short_label AS subject_category_short_label,

  j.employee_dept,
  j.employee_name,

  j.balance,
  CASE WHEN j.balance IS NOT NULL THEN greatest(j.balance, 0) END AS debit_balance,
  CASE WHEN j.balance IS NOT NULL THEN greatest(-j.balance, 0) END AS credit_balance,
  j.balance_direction,
  bd.label AS balance_direction_label,

  j.attention_code,
  al.label AS attention_label,
  al.sort_order AS attention_sort,

  j.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM judged j
LEFT JOIN {{ ref('dim_personal_subject_category') }} sc ON sc.code = j.subject_category_code
LEFT JOIN {{ ref('dim_balance_direction') }} bd ON bd.code = j.balance_direction
LEFT JOIN {{ ref('dim_personal_attention_level') }} al ON al.code = j.attention_code
