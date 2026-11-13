{{ config(materialized='table', tags=['finance', 'biz', 'dwd', 'contract-balance']) }}

-- 合同辅助余额明细事实：一行 = 科目 × 部门 × 合同的一条余额。
-- 款项类型仅识别已约定的 1123 预付、2202 应付；其他科目保留为其他；费用类别取科目名称“一级科目-明细”中的明细部分。

SELECT
  s.source_row_id AS contract_balance_id,
  s.source_row_id,
  s.source_table,

  s.subject_code,
  s.subject_name,
  substr(s.subject_code, 1, 1) AS subject_first_digit,
  bt.code AS balance_type_code,
  bt.label AS balance_type_label,
  coalesce(nullif(btrim(regexp_replace(s.subject_name, '^[^-－—]+[-－—]', '')), ''), s.subject_name) AS expense_category,

  s.dept_name,
  s.contract_name,
  s.contract_name IS NOT NULL AS has_contract,
  coalesce(s.contract_status, '未填写') AS contract_status,

  s.balance,

  s.imported_at,
  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM {{ ref('stg_fin__contract_balance') }} s
LEFT JOIN {{ ref('dim_contract_balance_type') }} bt
  ON bt.code = CASE WHEN s.subject_code LIKE '1123%' THEN 'PREPAID'
                    WHEN s.subject_code LIKE '2202%' THEN 'PAYABLE'
                    ELSE 'OTHER' END
