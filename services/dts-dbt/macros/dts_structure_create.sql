{#
  Structure builds create missing relations only. PostgreSQL's CREATE is the final concurrency
  boundary: a table or view created after planning is never dropped, renamed or replaced.
  Ordinary candidate builds keep their original dbt materialization and hooks.
#}
{% macro dts_structure_require_config() %}
  {% if config.get('dts_build_purpose') != 'STRUCTURE_BUILD' %}
    {{ exceptions.raise_compiler_error('MODEL_STRUCTURE_PURPOSE_REQUIRED') }}
  {% endif %}
  {% if pre_hooks or post_hooks or config.get('grants', {}) %}
    {{ exceptions.raise_compiler_error('MODEL_STRUCTURE_CONFIG_UNSUPPORTED: hooks and grants require an ordinary data build') }}
  {% endif %}
{% endmacro %}

{# Keep the reviewed table under a read lock while checking its identity and complete column contract. #}
{% macro dts_structure_verify_existing(pin) %}
  {% set relation = this.incorporate(type='table') %}
  {% if this.database != pin.databaseName or this.schema != pin.schemaName or this.identifier != pin.tableName %}
    {{ exceptions.raise_compiler_error('MODEL_TABLE_REUSE_STALE: ' ~ relation) }}
  {% endif %}
  {% call statement('lock_reviewed_table') %}
    lock table {{ relation }} in access share mode nowait
  {% endcall %}
  {% set inspect_sql %}
    select c.relkind='r' and c.oid::bigint={{ pin.objectId | int }} and
      md5(jsonb_build_array(
         (select jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,a.attidentity,
                   a.attgenerated,a.attcollation,d.adbin::text) order by a.attnum)
            from pg_catalog.pg_attribute a left join pg_catalog.pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
           where a.attrelid=c.oid and a.attnum>0 and not a.attisdropped),
         (select jsonb_agg(to_jsonb(k) order by k.oid) from pg_catalog.pg_constraint k where k.conrelid=c.oid)
       )::text) = '{{ pin.columnSignature | replace("'", "''") }}'
      from pg_catalog.pg_class c where c.oid='{{ relation | string | replace("'", "''") }}'::regclass
  {% endset %}
  {% set checked = run_query(inspect_sql) %}
  {% if checked.rows | length != 1 or checked.rows[0][0] != true %}
    {{ exceptions.raise_compiler_error('MODEL_TABLE_REUSE_STALE: ' ~ relation) }}
  {% endif %}
  {% if config.get('dts_columns') is not none %}
    {% set checked_relation = materialization_dts_schema_only_postgres() %}
    {% do adapter.commit() %}
    {{ return(checked_relation) }}
  {% endif %}
  {% call statement('main') %} select 1 as verified_existing_table {% endcall %}
  {% do adapter.commit() %}
  {{ return({'relations': [relation]}) }}
{% endmacro %}

{% materialization dts_structure_reuse, adapter='postgres' %}
  {% do dts_structure_require_config() %}
  {{ return(dts_structure_verify_existing(config.require('dts_reviewed_table'))) }}
{% endmaterialization %}

{# Drop an explicitly confirmed existing derived table (and same-schema dependent views) after verifying its pin, then recreate it empty. #}
{% materialization dts_structure_recreate, adapter='postgres' %}
  {% do dts_structure_require_config() %}
  {% set pin = config.require('dts_reviewed_table') %}
  {% set target_relation = this.incorporate(type='table') %}
  {% if this.database != pin.databaseName or this.schema != pin.schemaName or this.identifier != pin.tableName %}
    {{ exceptions.raise_compiler_error('MODEL_TABLE_REUSE_STALE: ' ~ target_relation) }}
  {% endif %}
  {% call statement('lock_reviewed_table') %}
    lock table {{ target_relation }} in access exclusive mode nowait
  {% endcall %}
  {% set inspect_sql %}
    select c.relkind='r' and c.oid::bigint={{ pin.objectId | int }} and
      md5(jsonb_build_array(
         (select jsonb_agg(jsonb_build_array(a.attname,a.atttypid,a.atttypmod,a.attnotnull,a.attidentity,
                   a.attgenerated,a.attcollation,d.adbin::text) order by a.attnum)
            from pg_catalog.pg_attribute a left join pg_catalog.pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
           where a.attrelid=c.oid and a.attnum>0 and not a.attisdropped),
         (select jsonb_agg(to_jsonb(k) order by k.oid) from pg_catalog.pg_constraint k where k.conrelid=c.oid)
       )::text) = '{{ pin.columnSignature | replace("'", "''") }}'
      from pg_catalog.pg_class c where c.oid='{{ target_relation | string | replace("'", "''") }}'::regclass
  {% endset %}
  {% set checked = run_query(inspect_sql) %}
  {% if checked.rows | length != 1 or checked.rows[0][0] != true %}
    {{ exceptions.raise_compiler_error('MODEL_TABLE_REUSE_STALE: ' ~ target_relation) }}
  {% endif %}
  {% set dep_views_sql %}
    select distinct ns.nspname, v.relname
      from pg_catalog.pg_depend d
      join pg_catalog.pg_rewrite r on r.oid = d.objid
      join pg_catalog.pg_class v on v.oid = r.ev_class
      join pg_catalog.pg_namespace ns on ns.oid = v.relnamespace
      join pg_catalog.pg_class t on t.oid = d.refobjid
     where t.oid = '{{ target_relation | string | replace("'", "''") }}'::regclass
       and v.oid <> t.oid
       and v.relkind = 'v'
       and v.relnamespace = t.relnamespace
  {% endset %}
  {% set dep_views = run_query(dep_views_sql) %}
  {% for row in dep_views.rows %}
    {% call statement('drop_dep_view_' ~ loop.index) %}
      drop view if exists {{ adapter.quote(row[0]) }}.{{ adapter.quote(row[1]) }} cascade
    {% endcall %}
  {% endfor %}
  {% call statement('drop_reviewed_table') %}
    drop table {{ target_relation }}
  {% endcall %}
  {% if config.get('dts_columns') is not none %}
    {% set created_relation = materialization_dts_schema_only_postgres() %}
    {% do adapter.commit() %}
    {{ return(created_relation) }}
  {% endif %}
  {% call statement('main') %}
    create table {{ target_relation }} as (
      {{ sql.rstrip().rstrip(';') }}
    ) with no data
  {% endcall %}
  {% do adapter.commit() %}
  {{ return({'relations': [target_relation]}) }}
{% endmaterialization %}

{% materialization dts_structure_table, adapter='postgres' %}
  {% do dts_structure_require_config() %}
  {% if config.get('dts_columns') is not none %}
    {# Declaration-based models retain their columns, keys, generated values and ODS reuse rules. #}
    {{ return(materialization_dts_schema_only_postgres()) }}
  {% endif %}
  {% set target_relation = this.incorporate(type='table') %}
  {% call statement('main') %}
    create table {{ target_relation }} as (
      {{ sql.rstrip().rstrip(';') }}
    ) with no data
  {% endcall %}
  {% do adapter.commit() %}
  {{ return({'relations': [target_relation]}) }}
{% endmaterialization %}

{% materialization dts_structure_view, adapter='postgres' %}
  {% do dts_structure_require_config() %}
  {% set target_relation = this.incorporate(type='view') %}
  {% set existing = adapter.get_relation(database=this.database, schema=this.schema, identifier=this.identifier) %}
  {% if existing is not none and existing.is_view %}
    {% call statement('drop_existing_view') %}
      drop view if exists {{ target_relation }} cascade
    {% endcall %}
  {% endif %}
  {% call statement('main') %}
    create view {{ target_relation }} as (
      {{ sql.rstrip().rstrip(';') }}
    )
  {% endcall %}
  {% do adapter.commit() %}
  {{ return({'relations': [target_relation]}) }}
{% endmaterialization %}
