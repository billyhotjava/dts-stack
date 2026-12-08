-- 最新一次非空文件接入保存为一份完整工单快照，保留 ODS 历次接入记录。
with source_rows as (
    select
        o.*,
        coalesce(
            nullif(btrim(o._dts_execution_id), ''),
            nullif(btrim(o._dts_batch_id), ''),
            cast(o._dts_import_time as text)
        ) as batch_key
    from {{ ref('ods_om_ticket') }} o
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
    upper(nullif(btrim(o.ticket_no), '')) as ticket_no,
    nullif(btrim(o.title), '') as title,
    upper(nullif(btrim(o.workstream_code), '')) as workstream_code,
    upper(nullif(btrim(o.system_code), '')) as system_code,
    nullif(btrim(o.system_name), '') as system_name,
    upper(nullif(btrim(o.project_code), '')) as project_code,
    nullif(btrim(o.project_name), '') as project_name,
    upper(nullif(btrim(o.ticket_type_code), '')) as ticket_type_code,
    coalesce(upper(nullif(btrim(o.specialty_code), '')), 'OPS_SUPPORT') as specialty_code,
    upper(nullif(btrim(o.priority_code), '')) as priority_code,
    upper(nullif(btrim(o.status_code), '')) as status_code,
    coalesce(upper(nullif(btrim(o.is_major_recovery), '')), 'N') = 'Y' as is_major_recovery,
    nullif(btrim(o.owner_team), '') as owner_team,
    cast(nullif(btrim(o.created_date), '') as date) as created_date,
    cast(nullif(btrim(o.due_date), '') as date) as due_date,
    cast(nullif(btrim(o.closed_date), '') as date) as closed_date
from source_rows o
join latest_batch b on o.batch_key = b.batch_key
