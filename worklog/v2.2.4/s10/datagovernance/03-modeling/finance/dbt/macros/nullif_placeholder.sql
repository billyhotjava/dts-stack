{% macro nullif_placeholder(expr) -%}
(
  select case
    when upper(s) in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
      '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      or s ~ '^#[A-Z/]+[!?]?$' then null
    else s
  end
  from (
    select btrim(regexp_replace(
      regexp_replace(cast({{ expr }} as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) as s
  ) placeholder_input
)
{%- endmacro %}
