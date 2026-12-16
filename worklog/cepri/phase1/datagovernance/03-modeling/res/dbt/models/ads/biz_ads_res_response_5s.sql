with buckets as (
    select
        revision_id, case_key, confirmed_condition, floor(time_s / 5) * 5 as bucket_s,
        wind1velx, genpwr, rtspeed
    from {{ ref('biz_dwd_res_series') }}
)
select
    revision_id, case_key, confirmed_condition, bucket_s, count(*) as point_count,
    avg(wind1velx) as mean_wind_ms,
    avg(genpwr) as mean_power_kw,
    avg(rtspeed) as mean_rotor_rpm
from buckets
group by revision_id, case_key, confirmed_condition, bucket_s
