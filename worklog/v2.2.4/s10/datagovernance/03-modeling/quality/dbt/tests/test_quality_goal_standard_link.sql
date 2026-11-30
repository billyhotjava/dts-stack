-- 每个考核格只关联一条年度标准，缺失或一对多均返回失败行。
select p.ods_id, p.period_code
from {{ ref('biz_dwd_quality_goal_period') }} p
left join {{ ref('dim_quality_goal_standard') }} s on p.goal_standard_key = s.goal_standard_key
group by p.ods_id, p.period_code
having count(s.goal_standard_key) <> 1
