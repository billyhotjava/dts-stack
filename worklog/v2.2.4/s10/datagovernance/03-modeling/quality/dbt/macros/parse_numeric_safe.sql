{% macro parse_numeric_safe(expr, unit='') -%}
{# Keep one derived expression: deeper scalar-query nesting is rejected by 1107's parser. #}
{% set money = unit == '万元' %}
{% set sign = '[+-]?' if money else '[+]?' %}
{# Bound coefficient and exponent before casting so PostgreSQL numeric input cannot overflow. #}
{% set number = sign ~ '(?:(?:[0-9]{1,24}|[0-9]{1,3}(?:,[0-9]{3}){1,7})(?:[.][0-9]{0,24})?|[.][0-9]{1,24})(?:[eE][+-]?[0-9]{1,2})?' %}
{% set suffix = '(元|万|万元|亿|亿元)' if money else '(件|个|项|条|套|台|只|支|片|箱|组|批|根)' %}
{# Keep the amount's sign until DWD checks it, even below its storage precision. #}
{% set output_type = 'numeric' if money else 'numeric(18, 3)' %}
{% set precision = 8 if money else 3 %}
{% set value %}
{% if money %}btrim(regexp_replace(btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end), '^([+-]?)[¥￥][[:space:]]*', '\1'))
{% else %}v{% endif %}
{% endset %}
{% set token %}
replace(regexp_replace({{ value }}, '[[:space:]]*{{ suffix }}$', ''), ',', '')
{% endset %}
{% set parsed %}
case when {{ value }} ~ '^{{ number }}([[:space:]]*{{ suffix }})?$'
     then cast({{ token }} as numeric)
       {% if money %}
       * case when {{ value }} ~ '(亿|亿元)$' then 10000::numeric
              when {{ value }} ~ '(万|万元)$' then 1::numeric
              when {{ value }} ~ '元$' or v ~ '^[(]?[[:space:]]*[+-]?[¥￥]' then 0.0001::numeric
              else 1::numeric end
       {% endif %}
end
{% endset %}
(
  select case
    when abs(round({{ parsed }}, {{ precision }})) < 1000000000000000::numeric
      then cast({{ parsed }} as {{ output_type }})
  end::{{ output_type }}
  from (
    select translate({{ nullif_placeholder(expr) }},
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)
{%- endmacro %}
