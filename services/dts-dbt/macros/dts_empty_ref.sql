{#
  "dbt run --empty" (the platform's structure build) renders every ref and source as
  "(select * from x where false limit 0) _dbt_limit_subq_x". A model that names its upstream
  ("from {{ ref('dim_x') }} t") then gives that subquery two aliases, and PostgreSQL stops with
  a syntax error. PostgreSQL 16 and later accept a FROM subquery without an alias, so on those
  servers the empty build leaves dbt's own alias out and the model's alias, if any, applies.
  Older servers keep dbt's behaviour. Runs that are not empty are unchanged.
#}

{% macro dts_empty_relation(relation) %}
  {% if relation is none or relation.limit is none or not execute %}
    {{ return(relation) }}
  {% endif %}
  {% set version = run_query("select current_setting('server_version_num')::int") %}
  {% if version.rows[0][0] < 160000 %}
    {{ return(relation) }}
  {% endif %}
  {{ return(relation.incorporate(require_alias=false)) }}
{% endmacro %}

{% macro ref() %}
  {% set version = kwargs.get('version') or kwargs.get('v') %}
  {% if (varargs | length) == 1 %}
    {% set relation = builtins.ref(varargs[0], version=version) %}
  {% else %}
    {% set relation = builtins.ref(varargs[0], varargs[1], version=version) %}
  {% endif %}
  {{ return(dts_empty_relation(relation)) }}
{% endmacro %}

{% macro source(source_name, table_name) %}
  {{ return(dts_empty_relation(builtins.source(source_name, table_name))) }}
{% endmacro %}
