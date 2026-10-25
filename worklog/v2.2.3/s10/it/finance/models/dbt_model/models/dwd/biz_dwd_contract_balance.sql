{{ config(materialized='table', tags=['finance', 'biz', 'dwd', 'contract-balance']) }}

-- 合同辅助余额明细事实：一行 = 科目 × 部门 × 合同的一条余额。
-- 款项类型按科目首位（1 预付 / 2 应付）；费用类别取科目名称“一级科目-明细”中的明细部分。

SELECT
  s.source_row_id AS contract_balance_id,
  s.source_row_id,
  s.source_table,

  s.subject_code,
  s.subject_name,
  substring(s.subject_code from 1 for 1) AS subject_first_digit,
  bt.code AS balance_type_code,
  bt.label AS balance_type_label,
  coalesce(nullif(btrim(substring(s.subject_name from '^[^-－—]+[-－—](.+)$')), ''), s.subject_name) AS expense_category,

  s.dept_name,
  s.contract_name,
  s.contract_name IS NOT NULL AS has_contract,
  coalesce(s.contract_status, '未填写') AS contract_status,

  s.balance,

  s.imported_at,
  now() AS etl_time
FROM {{ ref('stg_fin__contract_balance') }} s
LEFT JOIN {{ ref('dim_contract_balance_type') }} bt
  ON bt.subject_first_digit = substring(s.subject_code from 1 for 1)
  OR (bt.code = 'OTHER' AND substring(s.subject_code from 1 for 1) NOT IN ('1', '2'))
