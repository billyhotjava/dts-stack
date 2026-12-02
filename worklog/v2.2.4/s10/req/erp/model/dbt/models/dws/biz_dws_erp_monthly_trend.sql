{{ config(materialized='table', tags=['erp', 'biz', 'dws', 'finance']) }}

-- 月度入库与领用趋势汇总（L3-08 月度入库趋势、L3-09 月度领用趋势）：
-- 粒度：event_month × pk_org × budget_code × expense_type_code；单据数按月内去重计数。

WITH in_m AS (
  SELECT
    in_month AS event_month,
    pk_org,
    budget_code,
    max(budget_name) AS budget_name,
    expense_type_code,
    max(expense_type_label) AS expense_type_label,
    sum(coalesce(in_mny, 0)) AS in_mny,
    count(DISTINCT in_code)::bigint AS in_bill_cnt,
    count(*)::bigint AS in_line_cnt
  FROM {{ ref('biz_dwd_erp_in_line') }}
  WHERE in_month IS NOT NULL
  GROUP BY in_month, pk_org, budget_code, expense_type_code
),
out_m AS (
  SELECT
    out_month AS event_month,
    pk_org,
    budget_code,
    max(budget_name) AS budget_name,
    expense_type_code,
    max(expense_type_label) AS expense_type_label,
    sum(coalesce(out_mny, 0)) AS out_mny,
    count(DISTINCT out_code)::bigint AS out_bill_cnt,
    count(*)::bigint AS out_line_cnt
  FROM {{ ref('biz_dwd_erp_out_line') }}
  WHERE out_month IS NOT NULL
  GROUP BY out_month, pk_org, budget_code, expense_type_code
),
keys AS (
  SELECT event_month, pk_org, budget_code, expense_type_code FROM in_m
  UNION
  SELECT event_month, pk_org, budget_code, expense_type_code FROM out_m
)

SELECT
  md5(concat_ws('|', k.event_month, k.pk_org, k.budget_code, k.expense_type_code)) AS trend_row_id,
  k.event_month,
  cast(substr(k.event_month, 1, 4) AS integer) AS event_year,
  k.pk_org,
  k.budget_code,
  coalesce(i.budget_name, o.budget_name, b.budget_name) AS budget_name,
  coalesce(b.project_busi_code, 'UNCLASSIFIED') AS project_busi_code,
  coalesce(b.project_busi_name, '未分类') AS project_busi_name,
  k.expense_type_code,
  coalesce(i.expense_type_label, o.expense_type_label, '未分类') AS expense_type_label,

  coalesce(i.in_mny, 0) AS in_mny,
  round(coalesce(i.in_mny, 0) / 10000.0, 4) AS in_mny_wan,
  coalesce(i.in_bill_cnt, 0) AS in_bill_cnt,
  coalesce(i.in_line_cnt, 0) AS in_line_cnt,

  coalesce(o.out_mny, 0) AS out_mny,
  round(coalesce(o.out_mny, 0) / 10000.0, 4) AS out_mny_wan,
  coalesce(o.out_bill_cnt, 0) AS out_bill_cnt,
  coalesce(o.out_line_cnt, 0) AS out_line_cnt,

  cast(now() AT TIME ZONE 'Asia/Shanghai' AS timestamp) AS etl_time
FROM keys k
LEFT JOIN in_m i
  ON i.event_month = k.event_month AND i.pk_org = k.pk_org AND i.budget_code = k.budget_code AND i.expense_type_code = k.expense_type_code
LEFT JOIN out_m o
  ON o.event_month = k.event_month AND o.pk_org = k.pk_org AND o.budget_code = k.budget_code AND o.expense_type_code = k.expense_type_code
LEFT JOIN {{ ref('biz_dwd_erp_budget') }} b
  ON b.pk_org = k.pk_org AND b.budget_code = k.budget_code
