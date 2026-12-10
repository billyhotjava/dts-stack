select
    l.snapshot_date,
    l.record_no,
    l.stat_month,
    l.month_no,
    'Q' || cast(((l.month_no - 1) / 3) + 1 as text) as quarter_code,
    l.log_domain_code,
    c.standard_code as category_std_code,
    l.category_code,
    c.category_label as category_name,
    c.sort_order,
    l.record_count,
    l.source_device
from {{ ref('stg_om__security_log') }} l
left join {{ ref('dim_om_work_category') }} c on l.category_code = c.category_code
