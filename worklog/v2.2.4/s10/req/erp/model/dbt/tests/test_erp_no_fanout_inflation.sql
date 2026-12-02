-- 校验 DWD 各环节去重汇总金额不超过原始宽表金额，且 DWS 节点汇总与 DWD 事实总额严格对账一致

WITH dwd_totals AS (
  SELECT
    (SELECT coalesce(sum(pray_mny), 0) FROM {{ ref('biz_dwd_erp_pray_line') }}) AS dwd_pray,
    (SELECT coalesce(sum(po_mny), 0) FROM {{ ref('biz_dwd_erp_po_line') }}) AS dwd_po,
    (SELECT coalesce(sum(in_mny), 0) FROM {{ ref('biz_dwd_erp_in_line') }}) AS dwd_in,
    (SELECT coalesce(sum(out_mny), 0) FROM {{ ref('biz_dwd_erp_out_line') }}) AS dwd_out
),
dws_totals AS (
  SELECT
    coalesce(sum(pray_mny), 0) AS dws_pray,
    coalesce(sum(po_mny), 0) AS dws_po,
    coalesce(sum(in_mny), 0) AS dws_in,
    coalesce(sum(out_mny), 0) AS dws_out
  FROM {{ ref('biz_dws_erp_node_exec') }}
),
stg_totals AS (
  SELECT
    coalesce(sum(pray_mny), 0) AS stg_pray,
    coalesce(sum(po_mny), 0) AS stg_po,
    coalesce(sum(in_mny), 0) AS stg_in,
    coalesce(sum(out_mny), 0) AS stg_out
  FROM {{ ref('stg_erp__budget_exec') }}
)

SELECT *
FROM dwd_totals d
CROSS JOIN dws_totals w
CROSS JOIN stg_totals s
WHERE abs(d.dwd_pray - w.dws_pray) > 0.01
   OR abs(d.dwd_po   - w.dws_po)   > 0.01
   OR abs(d.dwd_in   - w.dws_in)   > 0.01
   OR abs(d.dwd_out  - w.dws_out)  > 0.01
   OR d.dwd_pray > s.stg_pray + 0.01
   OR d.dwd_po   > s.stg_po   + 0.01
   OR d.dwd_in   > s.stg_in   + 0.01
   OR d.dwd_out  > s.stg_out  + 0.01
