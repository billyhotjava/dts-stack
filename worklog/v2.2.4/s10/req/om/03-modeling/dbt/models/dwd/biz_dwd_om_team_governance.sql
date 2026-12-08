select
    g.snapshot_date,
    g.record_code,
    g.record_type_code,
    g.item_code,
    g.item_name,
    g.short_name,
    g.owner_team,
    g.sort_order,
    g.headcount,
    g.managed_system_count,
    g.key_work_count,
    g.empowered_dept_count,
    g.is_core_sla,
    g.service_window_minutes,
    g.available_minutes,
    case
        when g.service_window_minutes > 0
        then round(cast(g.available_minutes as numeric) * 100.0 / cast(g.service_window_minutes as numeric), 2)
        else cast(0 as numeric(6, 2))
    end as availability_pct,
    g.backup_task_count,
    g.prod_release_count,
    g.dr_drill_pass_pct,
    g.is_ab_covered,
    g.ab_badge_label,
    g.metric_score,
    g.max_score,
    g.primary_duty,
    g.backup_mechanism,
    g.annual_achievement
from {{ ref('stg_om__team_governance') }} g
