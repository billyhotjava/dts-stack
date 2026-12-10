select
    snapshot_date,
    ledger_no,
    ledger_domain_code,
    category_std_code,
    category_code,
    category_name,
    sort_order,
    asset_code,
    system_code,
    completed_date,
    completed_month,
    quarter_code,
    owner_team
from {{ ref('biz_dwd_om_ops_ledger') }}
