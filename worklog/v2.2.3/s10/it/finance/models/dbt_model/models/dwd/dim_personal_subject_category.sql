{{ config(materialized='table', tags=['finance', 'dim', 'dwd']) }}

-- short_label 用于大屏“科目”筛选（借款 / 应付薪酬）。
SELECT subject_category_id, code, label, short_label, sort_order
FROM (
  VALUES
    ('personal_subject_borrow', 'RECEIVABLE_LOAN', '其他应收-借款', '借款', 1),
    ('personal_subject_payroll', 'PAYROLL_PAYABLE', '应付职工薪酬', '应付薪酬', 2),
    ('personal_subject_other', 'OTHER', '其他', '其他', 3)
) AS t(subject_category_id, code, label, short_label, sort_order)
