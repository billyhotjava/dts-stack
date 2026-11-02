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
  {% call statement('main') %}
    create view {{ target_relation }} as (
      {{ sql.rstrip().rstrip(';') }}
    )
  {% endcall %}
  {% do adapter.commit() %}
  {{ return({'relations': [target_relation]}) }}
{% endmaterialization %}
