{% macro eqp_parse_date(expr) -%}
coalesce(
  public.dts_try_to_date(cast({{ nullif_placeholder(expr) }} as text)),
  case
    when {{ nullif_placeholder(expr) }} ~ '^\d{4}\s*[-/.年]\s*\d{1,2}\s*月?$'
     and regexp_replace({{ nullif_placeholder(expr) }}, '^(\d{4})\D+(\d{1,2})\D*$', '\2')::int between 1 and 12
    then to_date(
      concat(
        case when regexp_replace({{ nullif_placeholder(expr) }}, '^(\d{4})\D+(\d{1,2})\D*$', '\2')::int = 12
             then regexp_replace({{ nullif_placeholder(expr) }}, '^(\d{4})\D+(\d{1,2})\D*$', '\1')::int + 1
             else regexp_replace({{ nullif_placeholder(expr) }}, '^(\d{4})\D+(\d{1,2})\D*$', '\1')::int end,
        '-',
        case when regexp_replace({{ nullif_placeholder(expr) }}, '^(\d{4})\D+(\d{1,2})\D*$', '\2')::int = 12
             then 1
             else regexp_replace({{ nullif_placeholder(expr) }}, '^(\d{4})\D+(\d{1,2})\D*$', '\2')::int + 1 end,
        '-01'
      ),
      'YYYY-MM-DD'
    ) - 1
  end
)
{%- endmacro %}

{% macro eqp_parse_ratio(expr) -%}
case
  when {{ parse_numeric_safe(expr) }} is null then null
  when {{ parse_numeric_safe(expr) }} <= 1 and replace({{ nullif_placeholder(expr) }}, '%', '') = {{ nullif_placeholder(expr) }} then round({{ parse_numeric_safe(expr) }} * 100, 2)
  else round({{ parse_numeric_safe(expr) }}, 2)
end
{%- endmacro %}
