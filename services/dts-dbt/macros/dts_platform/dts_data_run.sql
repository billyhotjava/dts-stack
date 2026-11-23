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
  {% set stage_sql = sql %}
  {% if config.get('contract').enforced %}
    {% set declared_bigints = [] %}
    {% for column in model['columns'].values() %}
      {% if column.get('data_type', '') | trim | lower in ['bigint', 'int8', 'pg_catalog.int8'] %}
        {% do declared_bigints.append(column.name if column.get('quote') else column.name | lower) %}
      {% endif %}
    {% endfor %}
    {% if declared_bigints %}
      {% set projection = [] %}
      {% set widened = [] %}
      {% for column in get_column_schema_from_query(sql, config.get('sql_header', none)) %}
        {% set name = adapter.quote(column.name) %}
        {# This PostgreSQL adapter reports int2 and int4 as INTEGER and int8 as LONGINTEGER. #}
        {% if column.name in declared_bigints and column.dtype | upper == 'INTEGER' %}
          {% do projection.append(name ~ '::pg_catalog.int8 as ' ~ name) %}
          {% do widened.append(column.name) %}
        {% else %}
          {% do projection.append(name) %}
        {% endif %}
      {% endfor %}
      {% if widened %}
        {% set stage_sql = 'select ' ~ projection | join(', ') ~ ' from (' ~ sql ~ ') as __dts_widened' %}
      {% endif %}
    {% endif %}
  {% endif %}
  {% set stage = make_temp_relation(this).incorporate(type='table') %}
  {% call statement('create_stage', auto_begin=true) %}
    {{ get_create_table_as_sql(true, stage, stage_sql) }}
  {% endcall %}
  {# The computation finishes before locking; verify the catalog and staged values before any target writes. #}
  {% call statement('lock_target', auto_begin=true) %}
    lock table {{ target }} in share row exclusive mode
  {% endcall %}
  {% set stage_name = 'pg_temp.' ~ adapter.quote(stage.identifier) %}
  {% set target_name = adapter.quote(target.schema) ~ '.' ~ adapter.quote(target.identifier) %}
  {% call statement('inspect_columns', fetch_result=true, auto_begin=true) %}
    with stage_columns as (
      select attname, attnum, atttypid, atttypmod, attcollation
        from pg_catalog.pg_attribute
       where attrelid=pg_catalog.to_regclass(E'{{ stage_name | replace("\\", "\\\\") | replace("'", "''") }}')
         and attnum>0 and not attisdropped
    ), target_columns as (
      select a.attname, a.attnum, a.atttypid, a.atttypmod, a.attcollation
        from pg_catalog.pg_attribute a
        join pg_catalog.pg_class c on c.oid=a.attrelid and c.relkind in ('r','p')
       where a.attrelid=pg_catalog.to_regclass(E'{{ target_name | replace("\\", "\\\\") | replace("'", "''") }}')
         and a.attnum>0 and not a.attisdropped
    )
    select s.attname, t.attname,
      s.attcollation=t.attcollation and (
        (s.atttypid=t.atttypid and s.atttypmod=t.atttypmod)
        or (s.atttypid in ('pg_catalog.text'::pg_catalog.regtype,'pg_catalog.varchar'::pg_catalog.regtype)
            and t.atttypid in ('pg_catalog.text'::pg_catalog.regtype,'pg_catalog.varchar'::pg_catalog.regtype))
        or (s.atttypid=t.atttypid and t.atttypid='pg_catalog.numeric'::pg_catalog.regtype)
        or (s.atttypid='pg_catalog.int2'::pg_catalog.regtype
            and t.atttypid in ('pg_catalog.int4'::pg_catalog.regtype,'pg_catalog.int8'::pg_catalog.regtype))
        or (s.atttypid='pg_catalog.int4'::pg_catalog.regtype and t.atttypid='pg_catalog.int8'::pg_catalog.regtype)
      ) as compatible,
      {# PostgreSQL stores the width of varchar(n) as n + 4. #}
      case when t.atttypid='pg_catalog.varchar'::pg_catalog.regtype and t.atttypmod>=4
             and (s.atttypmod=-1 or s.atttypmod>t.atttypmod)
           then t.atttypmod-4 end as max_characters,
      {# PostgreSQL stores numeric precision and signed 11-bit scale in atttypmod minus 4. #}
      case when t.atttypid='pg_catalog.numeric'::pg_catalog.regtype and t.atttypmod>=4 and s.atttypmod<>t.atttypmod
           then (t.atttypmod-4) >> 16 end as numeric_precision,
      case when t.atttypid='pg_catalog.numeric'::pg_catalog.regtype and t.atttypmod>=4 and s.atttypmod<>t.atttypmod
           then (((t.atttypmod-4) & 2047) # 1024) - 1024 end as numeric_scale
      from stage_columns s full join target_columns t on s.attname=t.attname
      order by s.attnum nulls last, t.attnum
  {% endcall %}
  {% set fields = [] %}
  {% set value_checks = [] %}
  {% for stage_field, target_field, compatible, max_characters, precision, scale in load_result('inspect_columns')['data'] %}
    {% if stage_field is none or target_field is none %}
      {% do dts_data_run_abort('MODEL_STRUCTURE_COLUMNS_CHANGED') %}
    {% endif %}
    {% if not compatible %}
      {% do dts_data_run_abort('MODEL_STRUCTURE_TYPES_CHANGED') %}
    {% endif %}
    {% do fields.append(stage_field) %}
    {% set column = adapter.quote(stage_field) %}
    {% if max_characters is not none %}
      {% do value_checks.append('pg_catalog.char_length(' ~ column ~ ') > ' ~ max_characters) %}
    {% endif %}
    {% if precision is not none %}
      {% set limit = "'1e" ~ ((precision | int) - (scale | int)) ~ "'::pg_catalog.numeric" %}
      {% do value_checks.append("(" ~ column ~ " <> 'NaN'::pg_catalog.numeric and (pg_catalog.abs(" ~ column ~
        ") >= " ~ limit ~ " or pg_catalog.trunc(" ~ column ~ ", " ~ scale ~ ") <> " ~ column ~ "))") %}
    {% endif %}
  {% endfor %}
  {% if not fields %}
    {% do dts_data_run_abort('MODEL_STRUCTURE_COLUMNS_CHANGED') %}
  {% endif %}
  {# Check before implicit INSERT can discard trailing spaces or round a decimal. #}
  {% if value_checks %}
    {% call statement('check_target_values', fetch_result=true, auto_begin=true) %}
      select exists(select 1 from {{ stage }} where {{ value_checks | join(' or ') }})
    {% endcall %}
    {% if load_result('check_target_values')['data'][0][0] %}
      {% do dts_data_run_abort('MODEL_STRUCTURE_TYPES_CHANGED') %}
    {% endif %}
  {% endif %}
  {% set columns = get_quoted_csv(fields) %}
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
