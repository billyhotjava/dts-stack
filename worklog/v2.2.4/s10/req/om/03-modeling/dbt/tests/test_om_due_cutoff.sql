select ticket_no
from {{ ref('biz_ads_om_ticket') }}
where is_overdue is distinct from (is_open and due_date is not null and due_date < snapshot_date)
    or is_created_last_30_days is distinct from (created_date between snapshot_date - 29 and snapshot_date)
    or is_closed_last_30_days is distinct from
        (is_closed and closed_date is not null and closed_date between snapshot_date - 29 and snapshot_date)
