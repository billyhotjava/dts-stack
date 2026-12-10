select
    l.snapshot_date,
    l.ledger_no,
    l.ledger_domain_code,
    c.standard_code as category_std_code,
    l.category_code,
    c.category_label as category_name,
    c.sort_order,
    l.asset_code,
    l.system_code,
    l.completed_date,
    cast(extract(month from l.completed_date) as integer) as completed_month,
    'Q' || cast(extract(quarter from l.completed_date) as text) as quarter_code,
    l.owner_team
from {{ ref('stg_om__ops_ledger') }} l
left join {{ ref('dim_om_work_category') }} c on l.category_code = c.category_code
