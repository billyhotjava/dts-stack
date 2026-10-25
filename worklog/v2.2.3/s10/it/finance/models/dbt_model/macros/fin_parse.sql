{# 财务域解析宏。依赖平台宏 nullif_placeholder 与 on-run-start 创建的 public.dts_try_to_date。 #}

{# 是否类字段：是/否、true/false、Y/N、1/0、重大/一般；无法识别时为 null。 #}
{% macro fin_parse_bool(expr) -%}
(
  case
    when lower({{ nullif_placeholder(expr) }}) in ('是', 'true', 't', 'y', 'yes', '1', '重大', '重大项目') then true
    when lower({{ nullif_placeholder(expr) }}) in ('否', 'false', 'f', 'n', 'no', '0', '一般', '非重大', '一般项目') then false
    else null
  end
)
{%- endmacro %}

{# 单个日期文本 → date。
   只到月份（2025.01、2025-1、2025/01、2025年1月、202501）时，起点取月初，终点取月末；
   带日的写法和 Excel 日期序列号交给 dts_try_to_date。 #}
{% macro fin_bound_date(expr, at_end) -%}
(
  case
    when {{ nullif_placeholder(expr) }} ~ '^\d{4}\s*[./年-]\s*(0?[1-9]|1[0-2])\s*月?$'
      then {% if at_end %}(make_date(
        substring({{ nullif_placeholder(expr) }} from '^(\d{4})')::int,
        substring({{ nullif_placeholder(expr) }} from '^\d{4}\s*[./年-]\s*(\d{1,2})')::int, 1) + interval '1 month - 1 day')::date
      {% else %}make_date(
        substring({{ nullif_placeholder(expr) }} from '^(\d{4})')::int,
        substring({{ nullif_placeholder(expr) }} from '^\d{4}\s*[./年-]\s*(\d{1,2})')::int, 1)
      {% endif %}
    when {{ nullif_placeholder(expr) }} ~ '^\d{4}(0[1-9]|1[0-2])$'
      then {% if at_end %}(to_date({{ nullif_placeholder(expr) }}, 'YYYYMM') + interval '1 month - 1 day')::date
      {% else %}to_date({{ nullif_placeholder(expr) }}, 'YYYYMM'){% endif %}
    else public.dts_try_to_date(regexp_replace({{ nullif_placeholder(expr) }}, '\s*([./年月-])\s*', '\1', 'g'))
  end
)
{%- endmacro %}

{# 研制周期区间文本的一端（part 1 = 开始，2 = 结束）。
   支持 2025.01-2026.12、2025-01至2026-12、2025年1月~2026年12月、2025.01.15—2026.06.30 等写法。 #}
{% macro fin_cycle_part(expr, part) -%}
(regexp_match(
  {{ nullif_placeholder(expr) }},
  '^(\d{4}\s*[./年-]\s*\d{1,2}(?:\s*[./月-]\s*\d{1,2})?\s*[月日]?)\s*(?:至|到|~|～|—|–|-{1,2})\s*(\d{4}\s*[./年-]\s*\d{1,2}(?:\s*[./月-]\s*\d{1,2})?\s*[月日]?)$'
))[{{ part }}]
{%- endmacro %}

{# 研制开始/结束日期：优先用单独的开始、结束字段，为空时从研制周期文本解析。
   Excel 以后改为两个字段时只需在接入映射中填上 cycle_start / cycle_end，模型不用改。 #}
{% macro fin_cycle_start(cycle_expr, start_expr) -%}
coalesce({{ fin_bound_date(start_expr, false) }}, {{ fin_bound_date(fin_cycle_part(cycle_expr, 1), false) }})
{%- endmacro %}

{% macro fin_cycle_end(cycle_expr, end_expr) -%}
coalesce({{ fin_bound_date(end_expr, true) }}, {{ fin_bound_date(fin_cycle_part(cycle_expr, 2), true) }})
{%- endmacro %}
