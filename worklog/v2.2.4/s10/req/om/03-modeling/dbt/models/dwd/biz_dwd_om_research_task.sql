select
    r.snapshot_date,
    r.task_no,
    r.major_project_code,
    r.major_project_name,
    r.subtopic_code,
    r.subtopic_short_name,
    r.subtopic_full_name,
    case r.subtopic_code
        when 'SUB1' then 1
        when 'SUB2' then 2
        when 'SUB3' then 3
        else 9
    end as subtopic_order,
    r.module_name,
    r.task_name,
    c.standard_code as task_category_std_code,
    r.task_category_code,
    c.category_label as task_category_name,
    c.sort_order as category_order,
    r.is_key_gantt,
    r.plan_start_date,
    r.plan_end_date,
    r.actual_start_date,
    r.actual_end_date,
    cast(extract(month from r.actual_end_date) as integer) as completed_month,
    cast(r.actual_end_date - r.plan_end_date as integer) as deviation_days,
    r.deliverable_code,
    r.deliverable_name,
    r.deliverable_review_date,
    case
        when r.deliverable_review_date is not null
        then cast(extract(month from r.deliverable_review_date) as integer)
    end as deliverable_month,
    r.deliverable_code is not null as has_deliverable,
    r.joint_test_nodes,
    r.owner_role,
    r.task_status
from {{ ref('stg_om__research_task') }} r
left join {{ ref('dim_om_work_category') }} c on r.task_category_code = c.category_code
