with source_rows as (
    select
        o.*,
        coalesce(
            nullif(btrim(o._dts_execution_id), ''),
            nullif(btrim(o._dts_batch_id), ''),
            cast(o._dts_import_time as text)
        ) as batch_key
    from {{ ref('ods_om_build_empower') }} o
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
    upper(nullif(btrim(o.dept_code), '')) as dept_code,
    nullif(btrim(o.dept_name), '') as dept_name,
    cast(nullif(btrim(o.sort_order), '') as integer) as sort_order,
    cast(nullif(btrim(o.online_flow_count), '') as integer) as online_flow_count,
    cast(nullif(btrim(o.online_report_count), '') as integer) as online_report_count,
    cast(nullif(btrim(o.interface_count), '') as integer) as interface_count,
    cast(nullif(btrim(o.master_data_count), '') as integer) as master_data_count,
    nullif(btrim(o.empower_summary), '') as empower_summary
from source_rows o
join latest_batch b on o.batch_key = b.batch_key
