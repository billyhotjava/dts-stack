with snapshot_rule as (
    select count(distinct snapshot_date) as snapshot_dates
    from {{ ref('stg_om__ticket') }}
)
select ticket_no
from {{ ref('stg_om__ticket') }}
cross join snapshot_rule
where snapshot_dates <> 1
    or created_date > snapshot_date
    or due_date < created_date
    or closed_date < created_date
    or closed_date > snapshot_date
    or (status_code in ('RESOLVED', 'CLOSED')) <> (closed_date is not null)
    or (project_code is null) <> (project_name is null)
    or (workstream_code <> 'BUILD' and project_code is not null)
