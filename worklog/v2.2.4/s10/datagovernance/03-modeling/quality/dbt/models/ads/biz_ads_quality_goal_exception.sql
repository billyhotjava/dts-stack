{{ config(materialized='view', tags=['ADS','quality','domain:QUALITY']) }}
-- 原始状态判断完成情况。指标阈值统一由标准定义模型提供。
select p.report_year, p.period_code, p.goal_level, p.department_name, p.goal_name, p.goal_name_raw,
       p.goal_standard_key, s.indicator_name, s.indicator_key, s.requirement_text, s.target_operator,
       s.target_value, s.target_unit, s.parse_type, s.operator_status, s.unit_status, s.possible_alias,
       p.goal_content, p.frequency_raw, p.raw_status, p.status_code, p.ods_id, p.source_file,
       p.source_sheet, p.source_row, p.batch_id, p.execution_id, p.imported_at
from {{ ref('biz_dwd_quality_goal_period') }} p
join {{ ref('dim_quality_goal_standard') }} s on s.goal_standard_key = p.goal_standard_key
where p.status_code in ('UNCHECKED','PENDING','FAILED','REVIEW')
