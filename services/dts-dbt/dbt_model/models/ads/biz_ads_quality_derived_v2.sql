{{ config(materialized='table', tags=['project-management-v3', 'biz', 'ads', 'derived', 'quality']) }}
-- 全量现存质量问题不按问题发生月份截断；当期新增量仍按月。
-- 现存/新增比率可超过 100，保持指标定义原式，不作截断。
WITH stock AS (
 SELECT COUNT(*) FILTER(WHERE NOT is_zero_completed) AS open_cnt,
 COUNT(*) FILTER(WHERE NOT is_zero_completed AND cat_design) AS design_cnt
 FROM {{ ref('biz_dwd_quality_issue_v2') }}
)
SELECT k.period_year,k.period_month,
ROUND((k.zero_completed_cnt)::numeric / NULLIF((k.new_issue_cnt),0) * 100,2) AS pjm_qual_zero_rate,
ROUND((s.open_cnt)::numeric / NULLIF((k.new_issue_cnt),0) * 100,2) AS pjm_qual_remaining_ratio,
ROUND((k.new_issue_cnt-k.no_zero_plan_cnt)::numeric / NULLIF((k.new_issue_cnt),0) * 100,2) AS pjm_qual_plan_submit_rate,
ROUND((s.design_cnt)::numeric / NULLIF((s.open_cnt),0) * 100,2) AS pjm_qual_design_defect_ratio,
ROUND(
 k.zero_completed_cnt::numeric/NULLIF(k.new_issue_cnt,0)*100*0.5
 +(k.new_issue_cnt-k.no_zero_plan_cnt)::numeric/NULLIF(k.new_issue_cnt,0)*100*0.3
 +(100-s.open_cnt::numeric/NULLIF(k.new_issue_cnt,0)*100)*0.2,2) AS pjm_qual_health_score,
CASE WHEN k.new_issue_cnt>0 AND k.zero_completed_cnt::numeric/k.new_issue_cnt*100<60 THEN true ELSE false END AS warn_zero_rate,
CASE WHEN s.open_cnt>0 AND s.design_cnt::numeric/s.open_cnt*100>40 THEN true ELSE false END AS warn_design_ratio
FROM {{ ref('biz_ads_quality_kpi_v2') }} k CROSS JOIN stock s
ORDER BY k.period_year,k.period_month
