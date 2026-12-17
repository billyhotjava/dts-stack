with response as (
    select
        revision_id,
        max(point_count) as point_count,
        max(mean_value) filter (where channel_code = 'Wind1VelX') as mean_wind_ms,
        max(mean_value) filter (where channel_code = 'GenPwr') as mean_power_kw
    from {{ ref('biz_dws_res_channel_stats') }}
    where channel_code in ('Wind1VelX', 'GenPwr')
    group by revision_id
)
select
    cast(e.case_id as text) as case_id, e.case_key,
    cast(e.revision_id as text) as revision_id, e.revision_no, e.source_file_name,
    e.confirmed_condition, e.task_id, e.dictionary_version,
    e.start_time_s, e.end_time_s, e.end_time_s - e.start_time_s as duration_s,
    r.point_count, e.all_zero_channels, e.not_provided_channels, r.mean_wind_ms, r.mean_power_kw
from {{ source('res_input', 'res_effective_revision') }} e
join response r on r.revision_id = cast(e.revision_id as text)
