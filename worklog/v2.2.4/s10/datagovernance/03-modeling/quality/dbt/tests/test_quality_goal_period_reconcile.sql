-- 每条责任项有五个独立的状态格，每格唯一，分子是分母的子集。
select ods_id
from {{ ref('biz_dwd_quality_goal_period') }}
group by ods_id
having count(*) <> 5 or count(distinct period_code) <> 5
   or bool_or(is_completed and not is_checked) or bool_or(is_checked and not is_applicable)
