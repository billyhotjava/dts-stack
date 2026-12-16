select p.revision_id, p.channel_code, p.peak_source_line
from {{ ref('biz_ads_res_load_peak') }} p
left join {{ ref('biz_dwd_res_series') }} d
    on d.revision_id = p.revision_id and d.source_line = p.peak_source_line
where d.time_s is distinct from p.peak_time_s
   or p.absolute_peak is distinct from abs(p.peak_value)
   or p.peak_value is distinct from (case p.channel_code
       when 'TwrBsMyt' then d.twrbsmyt when 'TwrBsMxt' then d.twrbsmxt
       when 'RootMyb1' then d.rootmyb1 when 'RootMyb2' then d.rootmyb2 when 'RootMyb3' then d.rootmyb3
       when 'LSShftMxa' then d.lsshftmxa when 'GenTq' then d.gentq end)
