with source_rows as (
    select
        o.*,
        coalesce(
            nullif(btrim(o._dts_execution_id), ''),
            nullif(btrim(o._dts_batch_id), ''),
            cast(o._dts_import_time as text)
        ) as batch_key
    from {{ ref('ods_om_ops_ledger') }} o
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
    upper(nullif(btrim(o.ledger_no), '')) as ledger_no,
    upper(nullif(btrim(o.ledger_domain_code), '')) as ledger_domain_code,
    upper(nullif(btrim(o.category_code), '')) as category_code,
    upper(nullif(btrim(o.asset_code), '')) as asset_code,
    upper(nullif(btrim(o.system_code), '')) as system_code,
    cast(nullif(btrim(o.completed_date), '') as date) as completed_date,
    nullif(btrim(o.owner_team), '') as owner_team
from source_rows o
join latest_batch b on o.batch_key = b.batch_key
