{% macro dts_data_run_abort(code) %}
  {{ log('{"status":"FAILED","code":"' ~ code ~ '"}', info=true) }}
  {{ exceptions.raise_compiler_error(code) }}
{% endmacro %}

{% materialization dts_data_run, adapter='postgres' %}
  {% set mode = config.get('dts_operation_mode') %}
  {% set maximum = config.get('dts_max_target_rows') | int %}
  {% if mode not in ['INITIALIZE','INCREMENTAL','BACKFILL'] or maximum < 1 %}
    {% do dts_data_run_abort('MODEL_RUN_PLAN_REQUIRED') %}
  {% endif %}
  {% set target = adapter.get_relation(database=this.database, schema=this.schema, identifier=this.identifier) %}
  {% if target is none or target.type != 'table' %}
    {% do dts_data_run_abort('MODEL_STRUCTURE_DEPLOYMENT_REQUIRED') %}
  {% endif %}
  {% set stage = make_temp_relation(this) %}
  {% call statement('create_stage', auto_begin=true) %}
    {{ get_create_table_as_sql(true, stage, sql) }}
  {% endcall %}
  {% set fields = adapter.get_columns_in_relation(stage) | map(attribute='name') | list %}
  {% set target_fields = adapter.get_columns_in_relation(target) | map(attribute='name') | list %}
  {% if fields | length != target_fields | length %}
    {% do dts_data_run_abort('MODEL_STRUCTURE_COLUMNS_CHANGED') %}
  {% endif %}
  {% for field in fields %}
    {% if field not in target_fields %}{% do dts_data_run_abort('MODEL_STRUCTURE_COLUMNS_CHANGED') %}{% endif %}
  {% endfor %}
  {% set target_columns = adapter.get_columns_in_relation(target) %}
  {% for column in adapter.get_columns_in_relation(stage) %}
    {% for target_column in target_columns if target_column.name == column.name %}
      {% if column.data_type | lower != target_column.data_type | lower %}
        {% do dts_data_run_abort('MODEL_STRUCTURE_TYPES_CHANGED') %}
      {% endif %}
    {% endfor %}
  {% endfor %}
  {% set columns = get_quoted_csv(fields) %}
  {# The expensive computation finishes before acquiring the target's write lock. #}
  {% call statement('lock_target', auto_begin=true) %}
    lock table {{ target }} in share row exclusive mode
  {% endcall %}
  {{ run_hooks(pre_hooks, inside_transaction=true) }}
  {% if mode == 'INITIALIZE' %}
    {% call statement('clear_target', auto_begin=true) %}delete from {{ target }}{% endcall %}
  {% elif mode == 'INCREMENTAL' %}
    {% set keys = config.get('unique_key') %}
    {% if keys is string %}{% set keys = [keys] %}{% endif %}
    {% if not keys %}{% do dts_data_run_abort('MODEL_INCREMENTAL_KEY_REQUIRED') %}{% endif %}
    {% set quoted_keys = [] %}
    {% set matches = [] %}
    {% set nulls = [] %}
    {% for key in keys %}
      {% if key not in fields %}{% do dts_data_run_abort('MODEL_INCREMENTAL_KEY_REQUIRED') %}{% endif %}
      {% do quoted_keys.append(adapter.quote(key)) %}
      {% do matches.append('t.' ~ adapter.quote(key) ~ '=s.' ~ adapter.quote(key)) %}
      {% do nulls.append(adapter.quote(key) ~ ' is null') %}
    {% endfor %}
    {% call statement('check_keys', fetch_result=true, auto_begin=true) %}
      select exists(select 1 from {{ stage }} where {{ nulls | join(' or ') }})
        or exists(select 1 from {{ stage }} group by {{ quoted_keys | join(',') }} having count(*)>1)
    {% endcall %}
    {% if load_result('check_keys')['data'][0][0] %}
      {% do dts_data_run_abort('MODEL_INCREMENTAL_KEYS_NOT_UNIQUE') %}
    {% endif %}
    {% call statement('replace_keys', auto_begin=true) %}
      with affected as materialized (
        select t.tableoid,t.ctid from {{ target }} t where exists (
          select 1 from {{ stage }} s where {{ matches | join(' and ') }}
        ) limit {{ maximum + 1 }}
      ), budget as (
        select case when count(*)>{{ maximum }} then ('DTS_INCREMENTAL_TARGET_BUDGET_' || count(*)::text)::bigint
          else 1 end as allowed from affected
      ) delete from {{ target }} t using affected a,budget b
         where t.tableoid=a.tableoid and t.ctid=a.ctid and b.allowed=1
    {% endcall %}
  {% endif %}
  {% call statement('main', auto_begin=true) %}
    insert into {{ target }} ({{ columns }}) select {{ columns }} from {{ stage }}
  {% endcall %}
  {{ run_hooks(post_hooks, inside_transaction=true) }}
  {% do adapter.drop_relation(stage) %}
  {% do adapter.commit() %}
  {{ return({'relations':[target]}) }}
{% endmaterialization %}
