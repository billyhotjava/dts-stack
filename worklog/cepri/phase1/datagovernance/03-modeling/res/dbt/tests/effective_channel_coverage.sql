with coverage as (
    select revision_id, count(*) as channels, count(distinct channel_code) as distinct_channels,
        min(point_count) as min_points, max(point_count) as max_points,
        count(*) filter (where point_count > 0 and zero_count = point_count) as all_zero_channels
    from {{ ref('biz_dws_res_channel_stats') }}
    group by revision_id
)
select e.revision_id
from {{ source('res_input', 'res_effective_revision') }} e
left join coverage c on c.revision_id = cast(e.revision_id as text)
where c.channels is distinct from 188
   or c.distinct_channels is distinct from c.channels
   or c.min_points is distinct from e.row_count
   or c.max_points is distinct from e.row_count
   or c.all_zero_channels is distinct from e.all_zero_channels
