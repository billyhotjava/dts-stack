{{ config(materialized='table', tags=['project-management-v3', 'biz', 'ads', 'tech-state-measure']) }}
-- 按有效明细样本计算平均闭环天数，保留原有列名及 numeric 计数类型。
SELECT d.follow_up_year AS period_year,d.follow_up_month AS period_month,
 COUNT(*)::numeric AS measure_cnt,
 SUM(CASE WHEN d.is_closed THEN 1 ELSE 0 END)::numeric AS closed_cnt,
 SUM(CASE WHEN NOT d.is_closed THEN 1 ELSE 0 END)::numeric AS open_cnt,
 SUM(CASE WHEN d.measure_category = '专项跟进' THEN 1 ELSE 0 END)::numeric AS special_measure_cnt,
 ROUND(COUNT(*) FILTER(WHERE d.is_closed)::numeric/NULLIF(COUNT(*),0)*100,2) AS closure_rate,
 ROUND(AVG(d.closure_days) FILTER(WHERE d.closure_days IS NOT NULL),2) AS avg_closure_days,
 MAX(d.pending_days) FILTER(WHERE NOT d.is_closed) AS max_pending_days
FROM {{ ref('biz_dwd_tech_state_measure_v2') }} d
WHERE d.follow_up_month IS NOT NULL
GROUP BY d.follow_up_year,d.follow_up_month
