select
    cast(e.case_id as text) as case_id, cast(p.revision_id as text) as revision_id,
    p.channel_code, p.channel_field, p.channel_group, p.channel_status, p.channel_name,
    p.unit, p.point_count, p.zero_count, p.mean_value, p.min_value, p.max_value, p.absolute_peak,
    p.peak_value, d.time_s as peak_time_s, d.source_line as peak_source_line
from {{ source('res_input', 'res_channel_profile') }} p
join {{ source('res_input', 'res_effective_revision') }} e on e.revision_id = p.revision_id
left join {{ ref('biz_dwd_res_series') }} d
    on d.revision_id = cast(p.revision_id as text)
    and d.time_s = p.peak_time_s
    and d.source_line = p.peak_source_line
