select
    m.snapshot_date,
    m.milestone_no,
    m.system_code,
    m.system_name,
    case m.system_code
        when 'ERP3' then 1
        when 'PLM2' then 2
        when 'BI' then 3
        else 9
    end as system_order,
    m.module_name,
    m.milestone_name,
    c.standard_code as work_category_std_code,
    m.work_category_code,
    c.category_label as work_category_name,
    c.sort_order as category_order,
    m.is_key_gantt,
    m.plan_start_date,
    m.plan_end_date,
    m.actual_start_date,
    m.actual_end_date,
    cast(extract(month from m.actual_end_date) as integer) as accepted_month,
    'Q' || cast(extract(quarter from m.actual_end_date) as text) as accepted_quarter,
    cast(m.actual_end_date - m.plan_end_date as integer) as deviation_days,
    m.owner_role,
    m.owner_team,
    m.acceptance_status,
    m.deliverable_summary
from {{ ref('stg_om__build_milestone') }} m
left join {{ ref('dim_om_work_category') }} c on m.work_category_code = c.category_code
