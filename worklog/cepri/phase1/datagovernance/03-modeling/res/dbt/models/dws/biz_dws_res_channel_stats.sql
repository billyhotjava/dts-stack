with points as (
    select case_id, revision_id, time_s, source_line,
           wind1velx, genpwr, rtspeed, twrbsmyt, twrbsmxt, rootmyb1, rootmyb2, rootmyb3, lsshftmxa, gentq
    from {{ ref('biz_dwd_res_series') }}
), channel_values as (
    select case_id, revision_id, time_s, source_line, 'Wind1VelX' as channel_code, 'm/s' as unit, wind1velx as value
    from points
    union all
    select case_id, revision_id, time_s, source_line, 'GenPwr' as channel_code, 'kW' as unit, genpwr as value
    from points
    union all
    select case_id, revision_id, time_s, source_line, 'RtSpeed' as channel_code, 'rpm' as unit, rtspeed as value
    from points
    union all
    select case_id, revision_id, time_s, source_line, 'TwrBsMyt' as channel_code, 'kN-m' as unit, twrbsmyt as value
    from points
    union all
    select case_id, revision_id, time_s, source_line, 'TwrBsMxt' as channel_code, 'kN-m' as unit, twrbsmxt as value
    from points
    union all
    select case_id, revision_id, time_s, source_line, 'RootMyb1' as channel_code, 'kN-m' as unit, rootmyb1 as value
    from points
    union all
    select case_id, revision_id, time_s, source_line, 'RootMyb2' as channel_code, 'kN-m' as unit, rootmyb2 as value
    from points
    union all
    select case_id, revision_id, time_s, source_line, 'RootMyb3' as channel_code, 'kN-m' as unit, rootmyb3 as value
    from points
    union all
    select case_id, revision_id, time_s, source_line, 'LSShftMxa' as channel_code, 'kN-m' as unit, lsshftmxa as value
    from points
    union all
    select case_id, revision_id, time_s, source_line, 'GenTq' as channel_code, 'kN-m' as unit, gentq as value
    from points
), channel_points as (
    select case_id, revision_id, time_s, source_line, channel_code, unit, value,
           row_number() over (
               partition by revision_id, channel_code
               order by abs(value) desc, time_s, source_line
           ) as peak_order
    from channel_values
    where value is not null
)
select
    case_id, revision_id, channel_code, unit,
    count(*) as point_count,
    count(*) filter (where value = 0) as zero_count,
    avg(value) as mean_value,
    min(value) as min_value,
    max(value) as max_value,
    max(abs(value)) as absolute_peak,
    max(value) filter (where peak_order = 1) as peak_value,
    max(time_s) filter (where peak_order = 1) as peak_time_s,
    max(source_line) filter (where peak_order = 1) as peak_source_line
from channel_points
group by case_id, revision_id, channel_code, unit
