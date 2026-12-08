with source_rows as (
    select
        o.*,
        coalesce(
            nullif(btrim(o._dts_execution_id), ''),
            nullif(btrim(o._dts_batch_id), ''),
            cast(o._dts_import_time as text)
        ) as batch_key
    from {{ ref('ods_om_security_log') }} o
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
    upper(nullif(btrim(o.record_no), '')) as record_no,
    nullif(btrim(o.stat_month), '') as stat_month,
    cast(substr(nullif(btrim(o.stat_month), ''), 6, 2) as integer) as month_no,
    upper(nullif(btrim(o.log_domain_code), '')) as log_domain_code,
    upper(nullif(btrim(o.category_code), '')) as category_code,
    cast(nullif(btrim(o.record_count), '') as integer) as record_count,
    nullif(btrim(o.source_device), '') as source_device
from source_rows o
join latest_batch b on o.batch_key = b.batch_key
