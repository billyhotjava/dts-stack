select report_year, period_code, goal_level
from {{ ref('biz_dws_quality_goal_level_period') }}
where assessment_count <> completed_count + failed_count + unchecked_count + pending_count
   or checked_count <> completed_count + failed_count
   or (assessment_count = 0 and (check_rate_pct is not null or completion_rate_pct is not null))
