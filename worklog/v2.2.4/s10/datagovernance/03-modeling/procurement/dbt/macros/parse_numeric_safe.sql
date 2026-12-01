{% macro parse_numeric_safe(expr, unit='') -%}
{% set money = unit == '万元' %}
{% set sign = '[+-]?' if money else '[+]?' %}
{% set number = sign ~ '(?:(?:[0-9]{1,24}|[0-9]{1,3}(?:,[0-9]{3}){1,7})(?:[.][0-9]{0,24})?|[.][0-9]{1,24})' %}
{% set suffix = '(元|万|万元|亿|亿元)' if money else '(件|个|项|条|单|批|份|分)' %}
{% set output_type = 'numeric(18, 4)' if money else 'numeric(18, 2)' %}
(
  select case
    when v ~ '^{{ number }}([[:space:]]*{{ suffix }})?$'
      then cast(replace(regexp_replace(v, '[[:space:]]*{{ suffix }}$', ''), ',', '') as numeric)
        {% if money %}
        * case when v ~ '(亿|亿元)$' then 10000::numeric
               when v ~ '(万|万元)$' then 1::numeric
               when v ~ '元$' then 0.0001::numeric
               else 1::numeric end
        {% endif %}
    else null
  end::{{ output_type }}
  from (
    select btrim(translate({{ nullif_placeholder(expr) }},
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()')) as v
  ) numeric_input
)
{%- endmacro %}

{% macro parse_date_safe(expr) -%}
(
  select case
    when d ~ '^\d{4}-\d{1,2}-\d{1,2}' then to_date(substring(d from '^(\d{4}-\d{1,2}-\d{1,2})'), 'YYYY-MM-DD')
    when d ~ '^\d{4}/\d{1,2}/\d{1,2}' then to_date(substring(d from '^(\d{4}/\d{1,2}/\d{1,2})'), 'YYYY/MM/DD')
    when d ~ '^\d{8}$' then to_date(d, 'YYYYMMDD')
    else null
  end
  from (
    select btrim(translate({{ nullif_placeholder(expr) }}, '０１２３４５６７８９／－', '0123456789/-')) as d
  ) date_input
)
{%- endmacro %}
