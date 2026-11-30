{{ config(tags=['DWS','quality','domain:QUALITY']) }}
with department as (
  {{ quality_goal_period_summary(ref('biz_dwd_quality_goal_period'), by_department=true) }}
)
select d.*,
       case when assessment_count > 0 then
         dense_rank() over (partition by report_year, period_code
                            order by completion_rate_pct desc nulls last)
       end as completion_rank
from department d
