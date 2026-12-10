with source_rows as (
    select
        o.*,
        coalesce(
            nullif(btrim(o._dts_execution_id), ''),
            nullif(btrim(o._dts_batch_id), ''),
            cast(o._dts_import_time as text)
        ) as batch_key
    from {{ ref('ods_om_team_governance') }} o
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
    upper(nullif(btrim(o.record_code), '')) as record_code,
    upper(nullif(btrim(o.record_type_code), '')) as record_type_code,
    upper(nullif(btrim(o.item_code), '')) as item_code,
    nullif(btrim(o.item_name), '') as item_name,
    nullif(btrim(o.short_name), '') as short_name,
    nullif(btrim(o.owner_team), '') as owner_team,
    cast(coalesce(nullif(btrim(o.sort_order), ''), '1') as integer) as sort_order,
    cast(coalesce(nullif(btrim(o.headcount), ''), '0') as integer) as headcount,
    cast(coalesce(nullif(btrim(o.managed_system_count), ''), '0') as integer) as managed_system_count,
    cast(coalesce(nullif(btrim(o.key_work_count), ''), '0') as integer) as key_work_count,
    cast(coalesce(nullif(btrim(o.empowered_dept_count), ''), '0') as integer) as empowered_dept_count,
    coalesce(upper(nullif(btrim(o.is_core_sla), '')), 'N') = 'Y' as is_core_sla,
    cast(coalesce(nullif(btrim(o.service_window_minutes), ''), '0') as bigint) as service_window_minutes,
    cast(coalesce(nullif(btrim(o.available_minutes), ''), '0') as bigint) as available_minutes,
    cast(coalesce(nullif(btrim(o.backup_task_count), ''), '0') as integer) as backup_task_count,
    cast(coalesce(nullif(btrim(o.prod_release_count), ''), '0') as integer) as prod_release_count,
    cast(coalesce(nullif(btrim(o.dr_drill_pass_pct), ''), '100') as numeric(6, 2)) as dr_drill_pass_pct,
    coalesce(upper(nullif(btrim(o.ab_dual_role_flag), '')), 'Y') = 'Y' as is_ab_covered,
    nullif(btrim(o.ab_badge_label), '') as ab_badge_label,
    cast(coalesce(nullif(btrim(o.metric_score), ''), '0') as numeric(10, 2)) as metric_score,
    cast(coalesce(nullif(btrim(o.max_score), ''), '100') as numeric(10, 2)) as max_score,
    nullif(btrim(o.primary_duty), '') as primary_duty,
    nullif(btrim(o.backup_mechanism), '') as backup_mechanism,
    nullif(btrim(o.annual_achievement), '') as annual_achievement
from source_rows o
join latest_batch b on o.batch_key = b.batch_key
