{{ config(materialized='table', tags=['finance', 'dim', 'dwd']) }}

-- 合同余额款项类型：按科目编号首位划分，1 开头为预付（如 1123 预付账款），2 开头为应付（如 2202 应付账款）。
SELECT balance_type_id, code, subject_first_digit, label, sort_order
FROM (
  VALUES
    ('balance_type_prepaid', 'PREPAID', '1', '预付', 1),
    ('balance_type_payable', 'PAYABLE', '2', '应付', 2),
    ('balance_type_other', 'OTHER', NULL, '其他', 3)
) AS t(balance_type_id, code, subject_first_digit, label, sort_order)
