-- 校验未出库行的幽灵 out_price 未流入 biz_dwd_erp_out_line

SELECT out_line_id, budget_code, in_code, out_code, out_price
FROM {{ ref('biz_dwd_erp_out_line') }}
WHERE out_code IS NULL
