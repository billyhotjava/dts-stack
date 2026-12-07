select
    t.snapshot_date,
    t.ticket_no,
    t.title,
    t.workstream_code,
    w.workstream_name,
    t.system_code,
    t.system_name,
    t.project_code,
    t.project_name,
    t.ticket_type_code,
    k.ticket_type_name,
    t.priority_code,
    t.status_code,
    s.status_name,
    t.owner_team,
    t.created_date,
    t.due_date,
    t.closed_date,
    s.is_open,
    s.is_closed,
    s.is_open and t.due_date is not null and t.due_date < t.snapshot_date as is_overdue,
    t.priority_code in ('P1', 'P2') as is_high_priority,
    t.created_date between t.snapshot_date - 29 and t.snapshot_date as is_created_last_30_days,
    s.is_closed and t.closed_date is not null
        and t.closed_date between t.snapshot_date - 29 and t.snapshot_date as is_closed_last_30_days
from {{ ref('stg_om__ticket') }} t
left join {{ ref('dim_om_workstream') }} w on t.workstream_code = w.workstream_code
left join {{ ref('dim_om_ticket_status') }} s on t.status_code = s.status_code
left join {{ ref('dim_om_ticket_type') }} k on t.ticket_type_code = k.ticket_type_code
    and t.workstream_code = k.workstream_code
