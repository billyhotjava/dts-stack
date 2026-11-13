{% macro parse_numeric_safe(expr, unit='') -%}
{# Bare numbers use the column unit; explicit units are converted, never stripped. #}
{% set number = '[+-]?(?:(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:[.][0-9]*)?|[.][0-9]+)(?:[eE][+-]?[0-9]+)?' %}
{% set scale = {'元': 1, '万元': 10000, '亿元': 100000000} %}
(
  select case
    when n ~ '^{{ number }}$'
      then replace(n, ',', '')::numeric
        {% if unit in scale %} / case when has_currency then {{ scale[unit] }}::numeric else 1 end{% endif %}
    {% if unit in scale %}
    when n ~ '^{{ number }}[[:space:]]*(元|万|万元|亿|亿元)$'
      then replace(substring(n from '^({{ number }})'), ',', '')::numeric
        * case when n ~ '(亿|亿元)$' then 100000000::numeric
               when n ~ '(万|万元)$' then 10000::numeric else 1::numeric end
        / {{ scale[unit] }}::numeric
    {% else %}
    when n ~ '^{{ number }}[[:space:]]*(%|天|个|项|条|笔|周)$'
      then replace(substring(n from '^({{ number }})'), ',', '')::numeric
    {% endif %}
    else null
  end
  from (
    select
      {% if unit in scale %}
      regexp_replace(s, '^([+-]?)[¥￥][[:space:]]*', '\1') as n,
      s ~ '^[+-]?[¥￥]' as has_currency
      {% else %}
      s as n, false as has_currency
      {% endif %}
    from (
      select case when v ~ '^\(.*\)$'
                  then '-' || btrim(substring(v from 2 for length(v)-2))
                  else v end as s
      from (
        select translate({{ nullif_placeholder(expr) }},
          '０１２３４５６７８９．，－＋（）', '0123456789.,-+()') as v
      ) normalized
    ) accounting
  ) numeric_input
)
{%- endmacro %}
