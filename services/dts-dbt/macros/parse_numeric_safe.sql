{% macro parse_numeric_safe(expr, unit='') -%}
{# Keep one derived expression: deeper scalar-query nesting is rejected by 1107's parser. #}
{% set number = '[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?' %}
{% set scale = {'元': 1, '万元': 10000, '亿元': 100000000} %}
{% set value %}
{% if unit in scale %}regexp_replace({% endif %}
btrim(case when v ~ '^[(].*[)]$'
      then '-' || btrim(substr(v, 2, length(v)-2))
      else v end)
{% if unit in scale %}, '^([+-]?)[¥￥][[:space:]]*', '\1'){% endif %}
{% endset %}
(
  select case
    when {{ value }} ~ '^{{ number }}$'
      then replace({{ value }}, ',', '')::numeric
      {% if unit in scale %}
        / case when v ~ '^[(]?[[:space:]]*[+-]?[¥￥].*[)]?$' then {{ scale[unit] }}::numeric else 1 end
      {% endif %}
    {% if unit in scale %}
    when {{ value }} ~ '^{{ number }}[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(regexp_replace({{ value }}, '[[:space:]]*(元|万|万元|亿|亿元)$', '', 'g'), ',', '')::numeric
        * case when {{ value }} ~ '(亿|亿元)$' then 100000000::numeric
               when {{ value }} ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / {{ scale[unit] }}::numeric
    {% else %}
    when {{ value }} ~ '^{{ number }}[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(regexp_replace({{ value }}, '[[:space:]]*(%|天|个|项|条|笔|周)$', '', 'g'), ',', '')::numeric
    {% endif %}
    else null
  end
  from (
    select translate({{ nullif_placeholder(expr) }},
      '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
  ) numeric_input
)
{%- endmacro %}
