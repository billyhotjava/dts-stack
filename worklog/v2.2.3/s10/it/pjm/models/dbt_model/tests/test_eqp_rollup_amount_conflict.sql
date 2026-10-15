{{ config(severity='warn') }}
-- 上级行自己填报的金额与下级逐级汇总不一致（模型以下级汇总为准）
SELECT task_no, approved_amount_diff, contract_amount_diff, paid_amount_diff, unpaid_amount_diff, deduction_amount_diff
FROM {{ ref('biz_dws_eqp_task_rollup') }}
WHERE has_amount_conflict
