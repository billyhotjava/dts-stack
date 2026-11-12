{{ config(materialized='table', tags=['project-management-v3', 'biz', 'ads', 'derived', 'tech-state']) }}
-- 截至本月结束已提出的变更，按台账当前状态统计存量；没有状态历史时不声称还原历史状态。
-- 当期新增分母仍是本月，签署/整改分母使用截至月末存量。
WITH stock AS (
 SELECT k.period_year,k.period_month,
 COUNT(*) FILTER(WHERE d.is_signature_completed) AS signed_cnt,
 COUNT(*) FILTER(WHERE (d.is_cat_i OR d.is_cat_ii OR d.is_cat_iii) AND NOT d.is_signature_completed) AS unsigned_cnt,
 COUNT(*) FILTER(WHERE (d.is_cat_i OR d.is_cat_ii) AND d.is_reform_done) AS reform_done,
 COUNT(*) FILTER(WHERE (d.is_cat_i OR d.is_cat_ii) AND d.is_reform_pending) AS reform_pending
 FROM {{ ref('biz_ads_tech_state_kpi_v2') }} k
 LEFT JOIN {{ ref('biz_dwd_tech_state_v2') }} d
 ON d.change_submit_time < to_date(k.period_month||'-01','YYYY-MM-DD')+interval '1 month'
 GROUP BY k.period_year,k.period_month
)
SELECT k.period_year,k.period_month,
ROUND((s.signed_cnt)::numeric / NULLIF((s.signed_cnt+s.unsigned_cnt),0) * 100,2) AS pjm_tech_signature_rate,
ROUND((s.reform_done)::numeric / NULLIF((s.reform_done+s.reform_pending),0) * 100,2) AS pjm_tech_reform_rate,
ROUND((k.new_cat_i)::numeric / NULLIF((k.total_change_cnt),0) * 100,2) AS pjm_tech_type1_ratio,
ROUND((s.unsigned_cnt)::numeric / NULLIF((k.total_change_cnt),0) * 100,2) AS pjm_tech_unsigned_ratio,
ROUND(
 s.signed_cnt::numeric/NULLIF(s.signed_cnt+s.unsigned_cnt,0)*100*0.4
 +s.reform_done::numeric/NULLIF(s.reform_done+s.reform_pending,0)*100*0.4
 +(100-s.unsigned_cnt::numeric/NULLIF(k.total_change_cnt,0)*100)*0.2,2) AS pjm_tech_health_score,
CASE WHEN s.signed_cnt+s.unsigned_cnt>0 AND s.signed_cnt::numeric/(s.signed_cnt+s.unsigned_cnt)*100<80 THEN true ELSE false END AS warn_signature_rate,
CASE WHEN s.reform_done+s.reform_pending>0 AND s.reform_done::numeric/(s.reform_done+s.reform_pending)*100<80 THEN true ELSE false END AS warn_reform_rate
FROM {{ ref('biz_ads_tech_state_kpi_v2') }} k
JOIN stock s ON s.period_year=k.period_year AND s.period_month=k.period_month
ORDER BY k.period_year,k.period_month
