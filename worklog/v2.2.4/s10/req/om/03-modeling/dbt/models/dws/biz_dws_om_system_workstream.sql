select
    snapshot_date,
    workstream_code,
    system_code,
    count(*) as ticket_count,
    count(*) filter (where is_open) as open_count,
    count(*) filter (where is_closed) as closed_count,
    count(*) filter (where is_overdue) as overdue_count,
    count(*) filter (where is_open and is_high_priority) as open_high_priority_count,
    count(*) filter (where is_created_last_30_days) as created_30d_count,
    count(*) filter (where is_closed_last_30_days) as closed_30d_count
from {{ ref('biz_dwd_om_ticket') }}
group by snapshot_date, workstream_code, system_code
