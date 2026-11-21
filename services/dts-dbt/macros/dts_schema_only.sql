{% macro dts_schema_physical_type(value) %}
  {% set normalized = value | lower | replace('character varying', 'varchar') | replace('timestamp without time zone', 'timestamp') | replace('timestamp with time zone', 'timestamptz') | replace('decimal', 'numeric') | replace(' ', '') %}
  {% if not modules.re.fullmatch('(text|varchar(?:\\([1-9][0-9]*\\))?|bigint|integer|smallint|boolean|date|timestamp|timestamptz|numeric(?:\\([1-9][0-9]*(?:,[0-9]+)?\\))?|real|doubleprecision|uuid|jsonb)', normalized) %}
    {{ exceptions.raise_compiler_error('MODEL_SCHEMA_TYPE_INVALID: ' ~ value) }}
  {% endif %}
  {{ return('double precision' if normalized == 'doubleprecision' else normalized) }}
{% endmacro %}

{# Legacy file landing used varchar(500) for metadata. Reuse its larger capacity, never shrink it.
   Business columns and non-ODS schema-only models retain exact physical type validation. #}
{% macro dts_schema_existing_type_matches(name, expected_type, actual_type, ods_landing=false) %}
  {% set expected = dts_schema_physical_type(expected_type) %}
  {% set actual = dts_schema_physical_type(actual_type) %}
  {% if expected == actual %}{{ return(true) }}{% endif %}
  {% if ods_landing != true %}
    {% set expected_is_string = expected in ['text', 'varchar'] or expected.startswith('varchar(') %}
    {% set actual_is_string = actual in ['text', 'varchar'] or actual.startswith('varchar(') %}
    {% if expected_is_string and actual_is_string %}{{ return(true) }}{% endif %}
    {{ return(false) }}
  {% endif %}
  {% set technical_strings = ['_dts_source_system', '_dts_source_table', '_dts_batch_id',
      '_dts_execution_id', '_dts_task_id', '_dts_source_file', '_dts_source_sheet', '_dts_file_hash'] %}
  {% if name not in technical_strings %}{{ return(false) }}{% endif %}
  {% set required = modules.re.fullmatch('varchar[(]([1-9][0-9]*)[)]', expected) %}
  {% if required is none %}{{ return(false) }}{% endif %}
  {% if actual in ['text', 'varchar'] %}{{ return(true) }}{% endif %}
  {% set available = modules.re.fullmatch('varchar[(]([1-9][0-9]*)[)]', actual) %}
  {{ return(available is not none and available.group(1) | int >= required.group(1) | int) }}
{% endmacro %}

{# Runtime literals from ordinary file ingestion are compatible only on its eight
   reserved metadata columns. Other defaults remain part of the model structure. #}
{% macro dts_schema_existing_default_matches(column, actual_default, generated, ods_landing=false) %}
  {% set expected = column.get('default') %}
  {% set actual = (actual_default or '') | trim | lower %}
  {% set expected_type = dts_schema_physical_type(column['data_type']) %}
  {% if generated %}
    {{ return(column.get('identity', false) and expected is none) }}
  {% endif %}
  {% set text_cast = "(?:\\s*::\\s*(?:text|varchar|character\\s+varying)(?:\\s*[(]\\s*[1-9][0-9]*\\s*[)])?)?" %}
  {% if expected is none %}
    {% if not actual %}{{ return(true) }}{% endif %}
    {% set technical_strings = ['_dts_source_system', '_dts_source_table', '_dts_batch_id',
        '_dts_execution_id', '_dts_task_id', '_dts_source_file', '_dts_source_sheet', '_dts_file_hash'] %}
    {{ return(ods_landing == true and column['name'] in technical_strings
        and (expected_type in ['text', 'varchar'] or expected_type.startswith('varchar('))
        and modules.re.fullmatch("'(?:[^']|'')*'" ~ text_cast, actual) is not none) }}
  {% endif %}
  {% if expected == 'EXCEL_SOURCE' %}
    {{ return(modules.re.fullmatch("'excel'" ~ text_cast, actual) is not none) }}
  {% endif %}
  {% if expected == 'CURRENT_TIMESTAMP' %}
    {% if actual in ['current_timestamp', 'now()', 'transaction_timestamp()'] %}{{ return(true) }}{% endif %}
    {{ return(ods_landing == true and column['name'] == '_dts_import_time'
        and dts_schema_physical_type(column['data_type']) == 'timestamp'
        and modules.re.fullmatch("timezone\\s*[(]\\s*'asia/shanghai'\\s*(?:::text)?\\s*,\\s*now\\s*[(]\\s*[)]\\s*[)]", actual) is not none) }}
  {% endif %}
  {{ return(false) }}
{% endmacro %}

{% materialization dts_schema_only, adapter='postgres' %}
  {% set target_relation = this.incorporate(type='table') %}
  {% set existing = adapter.get_relation(database=this.database, schema=this.schema, identifier=this.identifier) %}
  {% set reuse_existing = config.get('dts_reuse_existing', false) %}
  {% if existing is not none and not reuse_existing %}
    {{ exceptions.raise_compiler_error('MODEL_SCHEMA_TARGET_ALREADY_EXISTS: ' ~ target_relation) }}
  {% endif %}
  {% set columns = config.require('dts_columns') %}
  {% set primary_keys = config.get('dts_primary_keys', []) %}
  {% if existing is not none %}
    {% set names = dts_validate_declared_columns(columns, primary_keys) %}
    {% if not existing.is_table %}{{ exceptions.raise_compiler_error('MODEL_SCHEMA_TARGET_NOT_TABLE') }}{% endif %}
    {% set relation_literal = existing | string | replace("'", "''") %}
    {% set structure_sql %}
      select a.attname, pg_catalog.format_type(a.atttypid,a.atttypmod), a.attnotnull,
             a.attidentity <> '' or coalesce(pg_get_expr(d.adbin,d.adrelid),'') like 'nextval(%%',
             coalesce(pg_get_expr(d.adbin,d.adrelid),'')
        from pg_catalog.pg_attribute a
        left join pg_catalog.pg_attrdef d on d.adrelid=a.attrelid and d.adnum=a.attnum
       where a.attrelid='{{ relation_literal }}'::regclass and a.attnum>0 and not a.attisdropped
       order by a.attnum
    {% endset %}
    {% set actual_rows = run_query(structure_sql) %}
    {% set actual = {} %}
    {% for row in actual_rows.rows %}{% do actual.update({row[0]: row}) %}{% endfor %}
    {% if config.get('dts_ods_landing', false) %}
      {% for field, row in actual.items() %}
        {% if field not in names and row[2] and not row[3] and not row[4] %}
          {{ exceptions.raise_compiler_error('MODEL_SCHEMA_REQUIRED_EXTRA_COLUMN: ' ~ field) }}
        {% endif %}
      {% endfor %}
    {% elif actual | length != columns | length %}{{ exceptions.raise_compiler_error('MODEL_SCHEMA_STRUCTURE_MISMATCH: column count') }}{% endif %}
    {% for column in columns %}
      {% set row = actual.get(column['name']) %}
      {% if row is none or not dts_schema_existing_type_matches(column['name'], column['data_type'], row[1], config.get('dts_ods_landing', false)) or row[2] == column['nullable'] %}
        {{ exceptions.raise_compiler_error('MODEL_SCHEMA_STRUCTURE_MISMATCH: ' ~ column['name'] ~ ' (expected type=' ~ column['data_type'] ~ ', nullable=' ~ column['nullable'] ~ '; actual type=' ~ (row[1] if row is not none else 'MISSING') ~ ', nullable=' ~ (not row[2] if row is not none else 'MISSING') ~ ')') }}
      {% endif %}
      {% if column.get('identity', false) and not row[3] %}
        {{ exceptions.raise_compiler_error('MODEL_SCHEMA_IDENTITY_MISMATCH: ' ~ column['name']) }}
      {% endif %}
      {% if not dts_schema_existing_default_matches(column, row[4], row[3], config.get('dts_ods_landing', false)) %}
        {{ exceptions.raise_compiler_error('MODEL_SCHEMA_DEFAULT_MISMATCH: ' ~ column['name']) }}
      {% endif %}
    {% endfor %}
    {% set keys_sql %}
      select a.attname from pg_catalog.pg_index i
      join pg_catalog.pg_attribute a on a.attrelid=i.indrelid and a.attnum=any(i.indkey)
      where i.indrelid='{{ relation_literal }}'::regclass and i.indisprimary
    {% endset %}
    {% set actual_keys = run_query(keys_sql).columns[0].values() | list %}
    {% if actual_keys | sort != primary_keys | sort %}{{ exceptions.raise_compiler_error('MODEL_SCHEMA_KEYS_MISMATCH') }}{% endif %}
    {% do log('Reused verified ODS structure ' ~ existing, info=true) %}
    {% call statement('main', auto_begin=False) %}
      select 1 as verified_ods_structure
    {% endcall %}
    {{ return({'relations': [existing]}) }}
  {% endif %}
  {% call statement('main') %}
    {{ dts_create_declared_table(target_relation, columns, primary_keys) }}
  {% endcall %}
  {% do adapter.commit() %}
  {{ return({'relations': [target_relation]}) }}
{% endmaterialization %}

{% macro dts_validate_declared_columns(columns, primary_keys) %}
  {% if columns | length == 0 %}
    {{ exceptions.raise_compiler_error('MODEL_SCHEMA_FIELDS_REQUIRED') }}
  {% endif %}
  {% set names = [] %}
  {% for column in columns %}
    {% if not modules.re.fullmatch('[a-z_][a-z0-9_]{0,62}', column['name']) or column['name'] in names %}
      {{ exceptions.raise_compiler_error('MODEL_SCHEMA_COLUMN_INVALID') }}
    {% endif %}
    {% do names.append(column['name']) %}
    {% set physical_type = dts_schema_physical_type(column['data_type']) %}
    {% if column.get('identity', false) and (physical_type not in ['smallint', 'integer', 'bigint'] or column['nullable'] or column['name'] not in primary_keys) %}
      {{ exceptions.raise_compiler_error('MODEL_SCHEMA_IDENTITY_INVALID') }}
    {% endif %}
    {% if column.get('default') is not none and (column.get('default') not in ['CURRENT_TIMESTAMP', 'EXCEL_SOURCE'] or column.get('identity', false)) %}
      {{ exceptions.raise_compiler_error('MODEL_SCHEMA_DEFAULT_INVALID') }}
    {% endif %}
    {% if column.get('default') == 'CURRENT_TIMESTAMP' and physical_type not in ['timestamp', 'timestamptz'] %}
      {{ exceptions.raise_compiler_error('MODEL_SCHEMA_DEFAULT_TYPE_INVALID') }}
    {% endif %}
    {% if column.get('default') == 'EXCEL_SOURCE' and physical_type != 'text' and not physical_type.startswith('varchar') %}
      {{ exceptions.raise_compiler_error('MODEL_SCHEMA_DEFAULT_TYPE_INVALID') }}
    {% endif %}
  {% endfor %}
  {% if primary_keys | unique | list | length != primary_keys | length %}
    {{ exceptions.raise_compiler_error('MODEL_SCHEMA_KEYS_INVALID') }}
  {% endif %}
  {% for key in primary_keys %}
    {% if key not in names %}{{ exceptions.raise_compiler_error('MODEL_SCHEMA_KEYS_INVALID') }}{% endif %}
  {% endfor %}
  {{ return(names) }}
{% endmacro %}

{% macro dts_create_declared_table(target_relation, columns, primary_keys) %}
  {% do dts_validate_declared_columns(columns, primary_keys) %}
    create table {{ target_relation }} (
      {% for column in columns %}
        {{ adapter.quote(column['name']) }} {{ dts_schema_physical_type(column['data_type']) }}{% if column.get('identity', false) %} generated by default as identity{% endif %}{% if column.get('default') == 'CURRENT_TIMESTAMP' %} default now(){% elif column.get('default') == 'EXCEL_SOURCE' %} default 'excel'{% endif %}{% if not column['nullable'] %} not null{% endif %}{% if not loop.last or primary_keys | length > 0 %},{% endif %}
      {% endfor %}
      {% if primary_keys | length > 0 %}
        primary key ({% for key in primary_keys %}{{ adapter.quote(key) }}{% if not loop.last %}, {% endif %}{% endfor %})
      {% endif %}
    )
{% endmacro %}
