{{ config(severity='warn') }}
-- 原始明细作为期望值，覆盖存量口径及非等量分组平均。
SELECT a.period_month, 'weighted_average_follow_up' AS failure
FROM {{ ref('biz_ads_project_follow_up_kpi_v2') }} a
JOIN (SELECT follow_up_year AS period_year,follow_up_month AS period_month,
  ROUND(AVG(closure_days) FILTER(WHERE closure_days IS NOT NULL),2) AS expected
  FROM {{ ref('biz_dwd_project_follow_up_v2') }} WHERE follow_up_month IS NOT NULL GROUP BY 1,2) e USING(period_year,period_month)
WHERE a.avg_closure_days IS DISTINCT FROM e.expected
UNION ALL
SELECT a.period_month, 'weighted_average_quality_measure' AS failure
FROM {{ ref('biz_ads_quality_measure_kpi_v2') }} a
JOIN (SELECT follow_up_year AS period_year,follow_up_month AS period_month,
  ROUND(AVG(closure_days) FILTER(WHERE closure_days IS NOT NULL),2) AS expected
  FROM {{ ref('biz_dwd_quality_measure_v2') }} WHERE follow_up_month IS NOT NULL GROUP BY 1,2) e USING(period_year,period_month)
WHERE a.avg_closure_days IS DISTINCT FROM e.expected
UNION ALL
SELECT a.period_month, 'weighted_average_risk_measure' AS failure
FROM {{ ref('biz_ads_risk_measure_kpi_v2') }} a
JOIN (SELECT follow_up_year AS period_year,follow_up_month AS period_month,
  ROUND(AVG(closure_days) FILTER(WHERE closure_days IS NOT NULL),2) AS expected
  FROM {{ ref('biz_dwd_risk_measure_v2') }} WHERE follow_up_month IS NOT NULL GROUP BY 1,2) e USING(period_year,period_month)
WHERE a.avg_closure_days IS DISTINCT FROM e.expected
UNION ALL
SELECT a.period_month, 'weighted_average_tech_measure' AS failure
FROM {{ ref('biz_ads_tech_state_measure_kpi_v2') }} a
JOIN (SELECT follow_up_year AS period_year,follow_up_month AS period_month,
  ROUND(AVG(closure_days) FILTER(WHERE closure_days IS NOT NULL),2) AS expected
  FROM {{ ref('biz_dwd_tech_state_measure_v2') }} WHERE follow_up_month IS NOT NULL GROUP BY 1,2) e USING(period_year,period_month)
WHERE a.avg_closure_days IS DISTINCT FROM e.expected
UNION ALL
SELECT a.period_month, 'weighted_average_material' AS failure
FROM {{ ref('biz_ads_material_delivery_kpi_v2') }} a
JOIN (SELECT contract_delivery_year AS period_year,contract_delivery_month AS period_month,dept_owner,
 ROUND(AVG(delivery_delay_days) FILTER(WHERE delivery_delay_days>0),2) AS expected
 FROM {{ ref('biz_dwd_material_delivery_v2') }} WHERE contract_delivery_month IS NOT NULL GROUP BY 1,2,3) e
ON e.period_year=a.period_year AND e.period_month=a.period_month AND e.dept_owner IS NOT DISTINCT FROM a.dept_owner
WHERE a.avg_delay_days IS DISTINCT FROM e.expected
UNION ALL
SELECT q.period_month, 'quality_remaining_uses_global_stock' AS failure
FROM {{ ref('biz_ads_quality_derived_v2') }} q
JOIN {{ ref('biz_ads_quality_kpi_v2') }} k USING(period_year,period_month)
CROSS JOIN (SELECT COUNT(*) FILTER(WHERE NOT is_zero_completed) AS open_cnt
 FROM {{ ref('biz_dwd_quality_issue_v2') }}) s
WHERE q.pjm_qual_remaining_ratio IS DISTINCT FROM
 ROUND(s.open_cnt::numeric/NULLIF(k.new_issue_cnt,0)*100,2)
UNION ALL
SELECT q.period_month, 'tech_signature_uses_stock_through_end' AS failure
FROM {{ ref('biz_ads_tech_state_derived_v2') }} q
JOIN (
 SELECT k.period_year,k.period_month,
 COUNT(*) FILTER(WHERE d.is_signature_completed) AS signed,
 COUNT(*) FILTER(WHERE (d.is_cat_i OR d.is_cat_ii OR d.is_cat_iii) AND NOT d.is_signature_completed) AS unsigned
 FROM {{ ref('biz_ads_tech_state_kpi_v2') }} k
 LEFT JOIN {{ ref('biz_dwd_tech_state_v2') }} d
 ON d.change_submit_time < (to_date(k.period_month||'-01','YYYY-MM-DD')+interval '1 month')
 GROUP BY k.period_year,k.period_month
) s ON s.period_year=q.period_year AND s.period_month=q.period_month
WHERE q.pjm_tech_signature_rate IS DISTINCT FROM
 ROUND(s.signed::numeric/NULLIF(s.signed+s.unsigned,0)*100,2)
