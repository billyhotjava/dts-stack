{{ config(materialized='table', tags=['finance', 'dim', 'dwd', 'prefix']) }}

-- 个人往来科目首位到科目类别的映射：1 开头为借款（其他应收-借款），2 开头为应付薪酬（应付职工薪酬）。
SELECT prefix, subject_category_code
FROM (
  VALUES
    ('1', 'RECEIVABLE_LOAN'),
    ('2', 'PAYROLL_PAYABLE')
) AS t(prefix, subject_category_code)
