{% macro dts_latest_snapshot(relation, scope_columns, date_columns=[]) -%}
{# Each nonempty project/department ledger is a complete snapshot.
   Keep ODS history, select one execution per scope, and retain every row in it. #}
with snapshot_source as (
  select * from {{ relation }}
),
scoped as (
  select o.*,
    {% for column in scope_columns %}
    coalesce(
      {% if column in date_columns %}
      public.dts_try_to_date(cast({{ nullif_placeholder('o.' ~ column) }} as text))::text
      {% else %}
      {{ nullif_placeholder('o.' ~ column) }}
      {% endif %}, '') as snapshot_scope_{{ loop.index }},
    {% endfor %}
    coalesce(
      nullif({{ nullif_placeholder('o._dts_execution_id') }}, 'package-fixture'),
      nullif({{ nullif_placeholder('o._dts_batch_id') }}, {{ nullif_placeholder('o._dts_source_file') }}),
      o._dts_import_time::text,
      '__legacy_unbatched__'
    ) as snapshot_batch
  from snapshot_source o
),
batches as (
  select {% for column in scope_columns %}snapshot_scope_{{ loop.index }}, {% endfor %}
    snapshot_batch, max(_dts_import_time) as imported_at, max(id) as last_row_id
  from scoped
  group by {% for column in scope_columns %}snapshot_scope_{{ loop.index }}, {% endfor %} snapshot_batch
),
ranked_batches as (
  select *, row_number() over (
    partition by {% for column in scope_columns %}snapshot_scope_{{ loop.index }}{% if not loop.last %}, {% endif %}{% endfor %}
    order by imported_at desc nulls last, last_row_id desc
  ) as batch_rank
  from batches
)
select o.*
from snapshot_source o
where exists (
  select 1 from ranked_batches b
  where b.batch_rank = 1
    {% for column in scope_columns %}
    and b.snapshot_scope_{{ loop.index }} = coalesce(
      {% if column in date_columns %}
      public.dts_try_to_date(cast({{ nullif_placeholder('o.' ~ column) }} as text))::text
      {% else %}
      {{ nullif_placeholder('o.' ~ column) }}
      {% endif %}, '')
    {% endfor %}
    and b.snapshot_batch = coalesce(
      nullif({{ nullif_placeholder('o._dts_execution_id') }}, 'package-fixture'),
      nullif({{ nullif_placeholder('o._dts_batch_id') }}, {{ nullif_placeholder('o._dts_source_file') }}),
      o._dts_import_time::text,
      '__legacy_unbatched__'
    )
)
{%- endmacro %}
