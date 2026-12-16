select revision_id, time_s
from {{ ref('biz_dwd_res_series') }}
group by revision_id, time_s
having count(*) <> 1
