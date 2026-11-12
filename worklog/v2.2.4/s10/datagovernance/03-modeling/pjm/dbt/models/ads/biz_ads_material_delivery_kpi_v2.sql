{{ config(materialized='table', tags=['project-management-v3', 'biz', 'ads', 'material']) }}

-- 延期天数按正延期明细样本求平均，保留原 numeric 计数类型。
SELECT d.contract_delivery_year AS period_year,d.contract_delivery_month AS period_month,d.dept_owner,
COUNT(*) FILTER(WHERE true)::numeric AS material_cnt,
COUNT(*) FILTER(WHERE d.is_delivered)::numeric AS delivered_cnt,
COUNT(*) FILTER(WHERE d.is_on_time_delivery)::numeric AS on_time_delivery_cnt,
COUNT(*) FILTER(WHERE d.is_overdue_undelivered)::numeric AS overdue_undelivered_cnt,
COUNT(*) FILTER(WHERE d.is_long_cycle)::numeric AS long_cycle_cnt,
COUNT(*) FILTER(WHERE d.is_high_risk)::numeric AS high_risk_cnt,
COUNT(*) FILTER(WHERE d.is_long_cycle AND d.is_high_risk)::numeric AS long_cycle_high_risk_cnt,
COUNT(*) FILTER(WHERE d.affects_major_node)::numeric AS affects_major_node_cnt,
 ROUND(COUNT(*) FILTER(WHERE d.is_delivered)::numeric/NULLIF(COUNT(*),0)*100,2) AS delivery_rate,
 CASE WHEN COUNT(*) FILTER(WHERE d.is_delivered)=0 THEN 0 ELSE
 ROUND(COUNT(*) FILTER(WHERE d.is_on_time_delivery)::numeric/COUNT(*) FILTER(WHERE d.is_delivered)*100,2) END AS on_time_delivery_rate,
 ROUND(AVG(d.delivery_delay_days) FILTER(WHERE d.delivery_delay_days>0),2) AS avg_delay_days,
 MAX(d.delivery_delay_days) AS max_delay_days
FROM {{ ref('biz_dwd_material_delivery_v2') }} d
WHERE d.contract_delivery_month IS NOT NULL
GROUP BY d.contract_delivery_year,d.contract_delivery_month,d.dept_owner
