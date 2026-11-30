-- 对台账中出现的代表性目标核对原文含义；不要求真实业务必须包含样例行。
with cases(goal_name, indicator_name, op, val, unit, kind, op_status, unit_status) as (values
  ('产品一次交验合格率≥98%', '产品一次交验合格率', 'GE', 98::numeric, '%', 'EXPLICIT_NUMERIC', 'KNOWN','KNOWN'),
  ('产品一次交验合格率>=98%', '产品一次交验合格率', 'GE', 98::numeric, '%', 'EXPLICIT_NUMERIC', 'KNOWN','KNOWN'),
  ('关键工序不良率≤0.5%', '关键工序不良率', 'LE', 0.5, '%', 'EXPLICIT_NUMERIC', 'KNOWN','KNOWN'),
  ('出厂检验漏检率为0', '出厂检验漏检率', 'EQ', 0, null, 'EXPLICIT_NUMERIC', 'KNOWN','REVIEW'),
  ('计量器具周检合格率100%', '计量器具周检合格率', null, 100, '%', 'PERCENT_ONLY', 'REVIEW','KNOWN'),
  ('安全生产零事故', '安全生产', null, null, null, 'QUALITATIVE', 'NOT_APPLICABLE','NOT_APPLICABLE'),
  ('质量管理体系年度审核', '质量管理体系年度审核', null, null, null, 'TEXT_REVIEW', 'UNSPECIFIED','UNSPECIFIED')
)
select s.goal_standard_key, s.goal_name
from {{ ref('dim_quality_goal_standard') }} s
join cases c on c.goal_name = s.goal_name
where (s.indicator_name, s.target_operator, s.target_value, s.target_unit,
       s.parse_type, s.operator_status, s.unit_status)
 is distinct from (c.indicator_name, c.op, c.val, c.unit, c.kind, c.op_status, c.unit_status)
