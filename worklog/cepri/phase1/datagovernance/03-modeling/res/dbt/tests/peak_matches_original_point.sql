select p.revision_id, p.channel_code, p.peak_source_line
from {{ ref('biz_dws_res_channel_stats') }} p
left join {{ ref('biz_dwd_res_series') }} d
    on d.revision_id = p.revision_id and d.time_s = p.peak_time_s and d.source_line = p.peak_source_line
where p.point_count > 0 and (
    d.revision_id is null
    or p.absolute_peak is distinct from abs(p.peak_value)
    or p.peak_value is distinct from cast(to_jsonb(d)->>p.channel_field as double precision)
)
