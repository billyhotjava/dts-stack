select
    snapshot_date,
    dept_code,
    dept_name,
    sort_order,
    online_flow_count,
    online_report_count,
    interface_count,
    master_data_count,
    round(cast(master_data_count as numeric) / 10000.0, 2) as master_data_wan,
    empower_summary
from {{ ref('stg_om__build_empower') }}
