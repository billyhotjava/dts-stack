{{ config(tags=['DIM','quality','domain:QUALITY']) }}
-- 台账按年、层级、规范化目标原文去重。不同门槛各自有独立标准键。
-- 该键供本台账追溯，指标名称派生键允许同名指标跨年对照。改名或异写需人工对照业务编码。
with standards as (
  select distinct report_year, goal_level, goal_standard_key, goal_name
  from {{ ref('stg_quality__goal') }}
), patterns as (
  select '^(.+?)[[:space:]]*(>=|<=|≥|≤|=|＝|为|>|<|＞|＜)[[:space:]]*([0-9]+([.][0-9]+)?)[[:space:]]*([%％]?)[[:space:]]*$' as explicit_pattern,
         '^(.+?)[[:space:]]*([0-9]+([.][0-9]+)?)[[:space:]]*([%％])[[:space:]]*$' as percent_pattern
), classified as (
  select s.*, p.explicit_pattern, p.percent_pattern,
    case when goal_name ~ p.explicit_pattern then 'EXPLICIT_NUMERIC'
         when goal_name ~ p.percent_pattern then 'PERCENT_ONLY'
         when goal_name = '安全生产零事故' then 'QUALITATIVE'
         else 'TEXT_REVIEW' end as parse_type
  from standards s cross join patterns p
), parsed as (
  select c.*,
    case parse_type
      when 'EXPLICIT_NUMERIC' then regexp_replace(goal_name, explicit_pattern, '\1')
      when 'PERCENT_ONLY' then regexp_replace(goal_name, percent_pattern, '\1')
      when 'QUALITATIVE' then '安全生产'
      else goal_name end as name_part,
    case when parse_type='EXPLICIT_NUMERIC' then regexp_replace(goal_name, explicit_pattern, '\2') end as symbol,
    case parse_type when 'EXPLICIT_NUMERIC' then regexp_replace(goal_name, explicit_pattern, '\3')::numeric
                    when 'PERCENT_ONLY' then regexp_replace(goal_name, percent_pattern, '\2')::numeric end as target_value,
    case when parse_type in ('EXPLICIT_NUMERIC','PERCENT_ONLY') and trim(goal_name) ~ '[%％]$' then '%' end as target_unit
  from classified c
), attributes as (
  select report_year, goal_level, goal_standard_key, goal_name, trim(name_part) as indicator_name,
    case when parse_type in ('EXPLICIT_NUMERIC','PERCENT_ONLY','QUALITATIVE')
      then trim(substr(goal_name, length(name_part) + 1)) end as requirement_text,
    case symbol
      when '>=' then 'GE' when '≥' then 'GE' when '<=' then 'LE' when '≤' then 'LE'
      when '=' then 'EQ' when '＝' then 'EQ' when '为' then 'EQ'
      when '>' then 'GT' when '＞' then 'GT' when '<' then 'LT' when '＜' then 'LT'
    end as target_operator,
    target_value, target_unit, parse_type
  from parsed
)
select a.*,
       md5(indicator_name) as indicator_key,
       case when target_operator is not null then 'KNOWN'
            when parse_type = 'PERCENT_ONLY' then 'REVIEW'
            when parse_type = 'QUALITATIVE' then 'NOT_APPLICABLE'
            else 'UNSPECIFIED' end as operator_status,
       case when target_unit is not null then 'KNOWN'
            when target_value is not null then 'REVIEW'
            when parse_type = 'QUALITATIVE' then 'NOT_APPLICABLE'
            else 'UNSPECIFIED' end as unit_status,
       target_value is not null and count(*) over (
         partition by report_year, goal_level, indicator_name, target_operator, target_value, target_unit
       ) > 1 as possible_alias
from attributes a
