select
    o.case_id, o.case_key, o.revision_id, o.revision_no, o.task_id, o.confirmed_condition,
    c.channel_code, c.unit, c.absolute_peak, c.peak_value, c.peak_time_s, c.peak_source_line
from {{ ref('biz_dws_res_channel_stats') }} c
join {{ ref('biz_ads_res_case_overview') }} o on o.revision_id = c.revision_id
where c.channel_code in ('TwrBsMyt', 'TwrBsMxt', 'RootMyb1', 'RootMyb2', 'RootMyb3', 'LSShftMxa', 'GenTq')
