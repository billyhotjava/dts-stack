{{ config(materialized='table', tags=['project-management-v3', 'biz', 'ads', 'derived']) }}

-- 按时完成率包含周期外完成分母；缺少任一健康度子指标时不评分。
SELECT k.plan_year,k.plan_month,
ROUND((k.on_time_cnt+k.overdue_completed_cnt+k.outside_completed_cnt)::numeric
 /NULLIF(k.due_cnt+k.outside_completed_cnt,0)*100,2) AS pjm_prog_completion_rate,
ROUND((k.overdue_completed_cnt+k.outside_completed_cnt)::numeric
 /NULLIF(k.total_cnt+k.outside_completed_cnt,0)*100,2) AS pjm_prog_overdue_completion_rate,
ROUND((k.milestone_on_time_cnt+k.milestone_overdue_completed_cnt)::numeric
 /NULLIF(k.incomplete_milestone_cnt+k.milestone_on_time_cnt+k.milestone_overdue_completed_cnt,0)*100,2) AS pjm_prog_milestone_completion_rate,
ROUND((k.on_time_cnt)::numeric / NULLIF((k.due_cnt+k.outside_completed_cnt),0) * 100,2) AS pjm_prog_on_time_rate,
ROUND((k.overdue_incomplete_unchanged_non_general_cnt+k.overdue_incomplete_changed_non_general_cnt)::numeric / NULLIF((k.due_cnt),0) * 100,2) AS pjm_prog_overdue_rate,
ROUND((k.abnormal_pending_non_general_cnt+k.overdue_incomplete_unchanged_non_general_cnt)::numeric / NULLIF((k.due_cnt),0) * 100,2) AS pjm_prog_abnormal_rate,
ROUND((k.milestone_on_time_cnt)::numeric / NULLIF((k.milestone_total_cnt),0) * 100,2) AS pjm_prog_milestone_on_time_rate,
ROUND((k.incomplete_high_risk_cnt)::numeric / NULLIF((k.incomplete_cnt),0) * 100,2) AS pjm_prog_high_risk_incomplete_ratio,
CASE WHEN k.due_cnt=0 OR k.milestone_total_cnt=0 THEN NULL ELSE ROUND(
 k.on_time_cnt::numeric / NULLIF(k.due_cnt+k.outside_completed_cnt,0)*100*0.4
 + k.milestone_on_time_cnt::numeric / NULLIF(k.milestone_total_cnt,0)*100*0.3
 + (100-(k.abnormal_pending_non_general_cnt+k.overdue_incomplete_unchanged_non_general_cnt)::numeric/NULLIF(k.due_cnt,0)*100)*0.3,2) END AS pjm_prog_health_score,
CASE WHEN k.due_cnt+k.outside_completed_cnt>0 AND k.on_time_cnt::numeric/(k.due_cnt+k.outside_completed_cnt)*100<80 THEN true ELSE false END AS warn_on_time_rate,
CASE WHEN k.due_cnt>0 AND (k.overdue_incomplete_unchanged_non_general_cnt+k.overdue_incomplete_changed_non_general_cnt)::numeric/k.due_cnt*100>15 THEN true ELSE false END AS warn_overdue_rate,
CASE WHEN k.milestone_total_cnt>0 AND k.milestone_on_time_cnt::numeric/k.milestone_total_cnt*100<90 THEN true ELSE false END AS warn_milestone_rate
FROM {{ ref('biz_ads_progress_kpi_v2') }} k
ORDER BY k.plan_year,k.plan_month
