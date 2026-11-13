{% macro fin_parse_numeric_safe(expr, unit='') -%}
{{ parse_numeric_safe(expr, unit) }}
{%- endmacro %}
