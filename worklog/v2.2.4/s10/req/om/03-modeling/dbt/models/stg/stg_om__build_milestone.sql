with source_rows as (
    select
        o.*,
        coalesce(
            nullif(btrim(o._dts_execution_id), ''),
            nullif(btrim(o._dts_batch_id), ''),
            cast(o._dts_import_time as text)
        ) as batch_key
    from {{ ref('ods_om_build_milestone') }} o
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
    upper(nullif(btrim(o.milestone_no), '')) as milestone_no,
    upper(nullif(btrim(o.system_code), '')) as system_code,
    nullif(btrim(o.system_name), '') as system_name,
    nullif(btrim(o.module_name), '') as module_name,
    nullif(btrim(o.milestone_name), '') as milestone_name,
    upper(nullif(btrim(o.work_category_code), '')) as work_category_code,
    coalesce(upper(nullif(btrim(o.is_key_gantt), '')), 'N') = 'Y' as is_key_gantt,
    cast(nullif(btrim(o.plan_start_date), '') as date) as plan_start_date,
    cast(nullif(btrim(o.plan_end_date), '') as date) as plan_end_date,
    cast(nullif(btrim(o.actual_start_date), '') as date) as actual_start_date,
    cast(nullif(btrim(o.actual_end_date), '') as date) as actual_end_date,
    nullif(btrim(o.owner_role), '') as owner_role,
    nullif(btrim(o.owner_team), '') as owner_team,
    upper(nullif(btrim(o.acceptance_status), '')) as acceptance_status,
    nullif(btrim(o.deliverable_summary), '') as deliverable_summary
from source_rows o
join latest_batch b on o.batch_key = b.batch_key
