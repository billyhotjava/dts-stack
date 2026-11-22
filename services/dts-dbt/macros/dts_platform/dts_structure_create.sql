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

{# Rebind approved views in the same transaction. RESTRICT protects any unreviewed dependency. #}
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
  {% set views = [] %}
  {% for name in pin.get('dependentViews', []) %}
    {% set parts = name.split('.') %}
    {% set view = api.Relation.create(database=this.database, schema=parts[0], identifier=parts[1], type='view') %}
    {% call statement('lock_view_' ~ loop.index) %}
      lock table {{ view }} in access exclusive mode nowait
    {% endcall %}
    {% set definition = run_query("select pg_get_viewdef('" ~ (view | string | replace("'", "''")) ~ "'::regclass)") %}
    {% do views.append((view, definition.rows[0][0])) %}
  {% endfor %}
  {% set old_name = '__dts_rebuild_' ~ (pin.objectId | int) %}
  {% set old_relation = target_relation.incorporate(path={'identifier': old_name}) %}
  {% call statement('rename_reviewed_table') %}
    alter table {{ target_relation }} rename to {{ adapter.quote(old_name) }}
  {% endcall %}
  {% call statement('main') %}
    {% if config.get('dts_columns') is not none %}
      {{ dts_create_declared_table(target_relation, config.require('dts_columns'), config.get('dts_primary_keys', [])) }}
    {% else %}
      create table {{ target_relation }} as ({{ sql.rstrip().rstrip(';') }}) with no data
    {% endif %}
  {% endcall %}
  {% for view, definition in views %}
    {% set view_sql = 'create or replace view ' ~ (view | string) ~ ' as ' ~ definition %}
    {% call statement('rebind_view_' ~ loop.index) %}
      do $dts_rebind_view$
      begin
        execute '{{ view_sql | replace("'", "''") }}';
      exception when undefined_column or datatype_mismatch or invalid_table_definition then
        drop view {{ view }} restrict;
      end
      $dts_rebind_view$;
    {% endcall %}
  {% endfor %}
  {% call statement('drop_reviewed_table') %}
    drop table {{ old_relation }} restrict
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
  {% set definition = 'view ' ~ target_relation ~ ' as (\n' ~ sql.rstrip().rstrip(';') ~ '\n)' %}
  {% if existing is not none and existing.is_view %}
    {% set readers_sql %}
      select exists (
        select 1 from pg_catalog.pg_depend d
         where d.refclassid='pg_catalog.pg_class'::regclass and d.deptype='n'
           and d.refobjid='{{ target_relation | string | replace("'", "''") }}'::regclass
           and not exists (select 1 from pg_catalog.pg_rewrite r
                            where d.classid='pg_catalog.pg_rewrite'::regclass and r.oid=d.objid and r.ev_class=d.refobjid)
      )
    {% endset %}
    {% set deps = run_query(readers_sql) %}
  {% endif %}
  {% call statement('main') %}
    {% if existing is none or not existing.is_view %}
      create {{ definition }}
    {% elif deps.rows[0][0] %}
      create or replace {{ definition }}
    {% else %}
      {# Preserve identity and grants when the old and new columns are compatible. #}
      {% set replace_view = 'create or replace ' ~ definition %}
      {% set create_view = 'create ' ~ definition %}
      {% set replace_block %}
        begin
          execute E'{{ replace_view | replace("\\", "\\\\") | replace("'", "''") }}';
        exception when invalid_table_definition then
          drop view {{ target_relation }} restrict;
          execute E'{{ create_view | replace("\\", "\\\\") | replace("'", "''") }}';
        end
      {% endset %}
      do E'{{ replace_block | replace("\\", "\\\\") | replace("'", "''") }}'
    {% endif %}
  {% endcall %}
  {% do adapter.commit() %}
  {{ return({'relations': [target_relation]}) }}
{% endmaterialization %}
