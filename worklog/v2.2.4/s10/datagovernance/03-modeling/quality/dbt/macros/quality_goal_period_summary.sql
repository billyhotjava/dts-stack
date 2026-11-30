{% macro quality_goal_period_summary(period_relation, by_department=false) %}
with assessments as (
  select * from {{ period_relation }}
  {% if by_department %}where goal_level = '部门级'{% endif %}
), period_rows as (
  select a.*, period_code as report_period from assessments a
  union all
  select a.*, 'QUARTERS' as report_period from assessments a where period_code <> 'FY'
), counts as (
  select report_year, goal_level, report_period as period_code,
         {% if by_department %}department_name,{% endif %}
         count(distinct goal_standard_key) as goal_count,
         count(*) filter (where is_applicable) as assessment_count,
         count(*) filter (where is_checked) as checked_count,
         count(*) filter (where is_completed) as completed_count,
         count(*) filter (where status_code = 'FAILED') as failed_count,
         count(*) filter (where status_code = 'UNCHECKED') as unchecked_count,
         count(*) filter (where status_code = 'PENDING') as pending_count,
         count(*) filter (where status_code = 'REVIEW') as review_count,
         count(*) filter (where status_code = 'NOT_APPLICABLE') as not_applicable_count
  from period_rows
  group by report_year, goal_level, report_period{% if by_department %}, department_name{% endif %}
)
select c.*,
       100.0 * checked_count / nullif(assessment_count, 0) as check_rate_pct,
       100.0 * completed_count / nullif(assessment_count, 0) as completion_rate_pct
from counts c
{% endmacro %}
