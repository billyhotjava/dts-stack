{{ config(materialized='table', tags=['finance', 'dim', 'dwd']) }}

-- 个人往来“财务关注”规则。源数据只有带符号的余额（无借方/贷方发生额），按余额方向和科目类别判定：
--   LARGE_LOAN   借款类余额 >= threshold_amount（元）
--   OUTSTANDING  借款类余额 > 0
--   DEBIT_REVIEW 其他科目出现借方余额（如应付薪酬多付）
--   CREDIT       贷方余额，单位应付个人
--   SETTLED      余额为 0
-- 阈值按单位制度调整 threshold_amount 即可，DWD 不写死金额。
SELECT attention_level_id, code, label, threshold_amount, sort_order
FROM (
  VALUES
    ('attention_unknown', 'UNKNOWN', '金额缺失或格式无效，待核对', NULL::numeric(18,2), 0),
    ('attention_large_loan', 'LARGE_LOAN', '大额借款，督促还款', 20000.00::numeric(18,2), 1),
    ('attention_outstanding', 'OUTSTANDING', '借款未还', NULL::numeric(18,2), 2),
    ('attention_debit_review', 'DEBIT_REVIEW', '借方余额，核实是否多付', NULL::numeric(18,2), 3),
    ('attention_credit', 'CREDIT', '贷方余额，单位应付个人', NULL::numeric(18,2), 4),
    ('attention_settled', 'SETTLED', '已结清', NULL::numeric(18,2), 5)
) AS t(attention_level_id, code, label, threshold_amount, sort_order)
