with actual as (
    select revision_id, count(*) as rows
    from {{ ref('biz_dwd_res_series') }}
    group by revision_id
)
select e.revision_id, e.row_count, a.rows
from {{ source('res_input', 'res_effective_revision') }} e
left join actual a on a.revision_id = cast(e.revision_id as text)
where a.rows is distinct from e.row_count
