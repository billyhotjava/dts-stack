{% macro pjm_parse_date(expr) -%}
public.dts_try_to_date(cast({{ nullif_placeholder(expr) }} as text))
{%- endmacro %}
