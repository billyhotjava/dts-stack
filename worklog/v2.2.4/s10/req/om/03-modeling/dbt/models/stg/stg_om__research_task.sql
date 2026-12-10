with source_rows as (
    select
        o.*,
        coalesce(
            nullif(btrim(o._dts_execution_id), ''),
            nullif(btrim(o._dts_batch_id), ''),
            cast(o._dts_import_time as text)
        ) as batch_key
    from {{ ref('ods_om_research_task') }} o
), latest_batch as (
    select batch_key
    from source_rows
    where batch_key is not null
    group by batch_key
    order by max(_dts_import_time) desc nulls last, max(id) desc
    limit 1
)
select
    o.id as ods_id,
    cast(nullif(btrim(o.snapshot_date), '') as date) as snapshot_date,
    upper(nullif(btrim(o.task_no), '')) as task_no,
    upper(nullif(btrim(o.major_project_code), '')) as major_project_code,
    nullif(btrim(o.major_project_name), '') as major_project_name,
    upper(nullif(btrim(o.subtopic_code), '')) as subtopic_code,
    nullif(btrim(o.subtopic_short_name), '') as subtopic_short_name,
    nullif(btrim(o.subtopic_full_name), '') as subtopic_full_name,
    nullif(btrim(o.module_name), '') as module_name,
    nullif(btrim(o.task_name), '') as task_name,
    upper(nullif(btrim(o.task_category_code), '')) as task_category_code,
    coalesce(upper(nullif(btrim(o.is_key_gantt), '')), 'N') = 'Y' as is_key_gantt,
    cast(nullif(btrim(o.plan_start_date), '') as date) as plan_start_date,
    cast(nullif(btrim(o.plan_end_date), '') as date) as plan_end_date,
    cast(nullif(btrim(o.actual_start_date), '') as date) as actual_start_date,
    cast(nullif(btrim(o.actual_end_date), '') as date) as actual_end_date,
    upper(nullif(btrim(o.deliverable_code), '')) as deliverable_code,
    nullif(btrim(o.deliverable_name), '') as deliverable_name,
    cast(nullif(btrim(o.deliverable_review_date), '') as date) as deliverable_review_date,
    cast(coalesce(nullif(btrim(o.joint_test_nodes), ''), '0') as integer) as joint_test_nodes,
    nullif(btrim(o.owner_role), '') as owner_role,
    upper(nullif(btrim(o.task_status), '')) as task_status
from source_rows o
join latest_batch b on o.batch_key = b.batch_key
