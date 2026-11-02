{% macro fin_parse_bool(expr) -%}
(
  case
    -- 是否类字段：是/否、true/false、Y/N、1/0、重大/一般；无法识别时为 null
    when lower({{ nullif_placeholder(expr) }}) in ('是', 'true', 't', 'y', 'yes', '1', '重大', '重大项目') then true
    when lower({{ nullif_placeholder(expr) }}) in ('否', 'false', 'f', 'n', 'no', '0', '一般', '非重大', '一般项目') then false
    else null
  end
)
{%- endmacro %}

{% macro fin_cycle_part(expr, side) -%}
(
  case
    -- 研制周期区间文本的一端（side '1' 开始，'2' 结束），如 2025.01-2026.12、2026年1月~2027年6月、2026-01-01至2027-12-31
    when {{ nullif_placeholder(expr) }} ~ '^(\d{4}\s*[./年-]\s*\d{1,2}(?:\s*[./月-]\s*\d{1,2})?\s*[月日]?)\s*(?:至|到|~|～|—|–|-{1,2})\s*(\d{4}\s*[./年-]\s*\d{1,2}(?:\s*[./月-]\s*\d{1,2})?\s*[月日]?)$'
      then btrim(regexp_replace({{ nullif_placeholder(expr) }}, '^(\d{4}\s*[./年-]\s*\d{1,2}(?:\s*[./月-]\s*\d{1,2})?\s*[月日]?)\s*(?:至|到|~|～|—|–|-{1,2})\s*(\d{4}\s*[./年-]\s*\d{1,2}(?:\s*[./月-]\s*\d{1,2})?\s*[月日]?)$', '\{{ side }}'))
    else null
  end
)
{%- endmacro %}

{% macro fin_bound_start(expr) -%}
(
  case
    -- 只到月份（2025.01、2025-1、2025年1月、202501）取月初；带日的写法和 Excel 日期序列号交给 dts_try_to_date
    when {{ nullif_placeholder(expr) }} ~ '^(\d{4})\s*[./年-]\s*(0?[1-9]|1[0-2])\s*月?$'
      then to_date(regexp_replace({{ nullif_placeholder(expr) }}, '^(\d{4})\s*[./年-]\s*(0?[1-9]|1[0-2])\s*月?$', '\1-\2'), 'YYYY-MM')
    when {{ nullif_placeholder(expr) }} ~ '^\d{4}(0[1-9]|1[0-2])$'
      then to_date({{ nullif_placeholder(expr) }}, 'YYYYMM')
    else public.dts_try_to_date(regexp_replace({{ nullif_placeholder(expr) }}, '\s*([./年月-])\s*', '\1', 'g'))
  end
)
{%- endmacro %}

{% macro fin_bound_end(expr) -%}
(
  case
    -- 只到月份时取月末，其余同 fin_bound_start
    when {{ nullif_placeholder(expr) }} ~ '^(\d{4})\s*[./年-]\s*(0?[1-9]|1[0-2])\s*月?$'
      then (to_date(regexp_replace({{ nullif_placeholder(expr) }}, '^(\d{4})\s*[./年-]\s*(0?[1-9]|1[0-2])\s*月?$', '\1-\2'), 'YYYY-MM') + interval '1 month - 1 day')::date
    when {{ nullif_placeholder(expr) }} ~ '^\d{4}(0[1-9]|1[0-2])$'
      then (to_date({{ nullif_placeholder(expr) }}, 'YYYYMM') + interval '1 month - 1 day')::date
    else public.dts_try_to_date(regexp_replace({{ nullif_placeholder(expr) }}, '\s*([./年月-])\s*', '\1', 'g'))
  end
)
{%- endmacro %}

{% macro fin_cycle_start(cycle_part_expr, start_expr) -%}
coalesce({{ fin_bound_start(start_expr) }}, {{ fin_bound_start(cycle_part_expr) }})
{%- endmacro %}

{% macro fin_cycle_end(cycle_part_expr, end_expr) -%}
coalesce({{ fin_bound_end(end_expr) }}, {{ fin_bound_end(cycle_part_expr) }})
{%- endmacro %}
