{% macro nullif_placeholder(expr) -%}
  case
    when upper(btrim(regexp_replace(
      regexp_replace(cast({{ expr }} as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')))
      in ('', '/', '-', '--', '—', 'N/A', 'NA', 'NULL',
          '#N/A', '#VALUE!', '#DIV/0!', '#REF!', '#NAME?', '#NULL!', '#NUM!')
      then null
    when btrim(regexp_replace(
      regexp_replace(cast({{ expr }} as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g')) ~ '^#[A-Z/]+[!?]?$'
      then null
    else btrim(regexp_replace(
      regexp_replace(cast({{ expr }} as text), '[\u00A0\uFEFF\u200B\u200C\u200D]', '', 'g'),
      '[\u3000\r\n\t]', ' ', 'g'))
  end
{%- endmacro %}
