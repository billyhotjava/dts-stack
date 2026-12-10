select
    snapshot_date,
    record_no,
    stat_month,
    month_no,
    quarter_code,
    log_domain_code,
    category_std_code,
    category_code,
    category_name,
    sort_order,
    record_count,
    source_device
from {{ ref('biz_dwd_om_security_log') }}
