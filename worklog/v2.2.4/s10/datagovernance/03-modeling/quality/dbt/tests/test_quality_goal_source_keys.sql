-- 空业务维度破坏去重与排名，拦住有误的台账。
select ods_id
from {{ ref('stg_quality__goal') }}
where report_year is null or goal_name is null or goal_content is null
   or department_name is null or goal_level is null or goal_level not in ('所级','部门级')
