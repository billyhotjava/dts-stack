select ticket_no
from {{ ref('biz_dwd_om_ticket') }}
where workstream_name is null
    or status_name is null
    or ticket_type_name is null
    or specialty_name is null
    or priority_code not in ('P1', 'P2', 'P3', 'P4')
