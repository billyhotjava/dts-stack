{{ config(
  materialized='dts_schema_only',
  alias='ods_api_erp_budget_exec',
  dts_ods_landing=True,
  dts_reuse_existing=True,
  dts_columns=[
    {'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True},
    {'name': '_dts_raw_record', 'data_type': 'jsonb', 'nullable': False},
    {'name': '_dts_source_system', 'data_type': 'text', 'nullable': True},
    {'name': '_dts_source_resource', 'data_type': 'text', 'nullable': True},
    {'name': '_dts_endpoint', 'data_type': 'text', 'nullable': True},
    {'name': '_dts_import_time', 'data_type': 'timestamptz', 'nullable': False, 'default': 'CURRENT_TIMESTAMP'},
    {'name': '_dts_batch_id', 'data_type': 'text', 'nullable': True},
    {'name': '_dts_execution_id', 'data_type': 'text', 'nullable': True},
    {'name': '_dts_task_id', 'data_type': 'text', 'nullable': True},
    {'name': '_dts_page_no', 'data_type': 'integer', 'nullable': True},
    {'name': '_dts_record_no', 'data_type': 'integer', 'nullable': True},
    {'name': '_dts_cursor_value', 'data_type': 'text', 'nullable': True},
    {'name': '_dts_record_hash', 'data_type': 'text', 'nullable': False}
  ],
  dts_primary_keys=['id'],
  tags=['ODS', 'erp', 'domain:FINANCE'],
  meta={'dts': {
    'modelType': 'SOURCE',
    'layer': 'ODS',
    'domainCode': 'FINANCE',
    'grain': {'statement': '每行一条用友 ERP /nccloud/api/pim/bi/queryData 原始 JSONB 快照记录', 'keys': ['id']},
    'fieldRoles': {
      'id': 'KEY',
      '_dts_raw_record': 'ATTRIBUTE',
      '_dts_source_system': 'ATTRIBUTE',
      '_dts_source_resource': 'ATTRIBUTE',
      '_dts_endpoint': 'ATTRIBUTE',
      '_dts_import_time': 'ATTRIBUTE',
      '_dts_batch_id': 'ATTRIBUTE',
      '_dts_execution_id': 'ATTRIBUTE',
      '_dts_task_id': 'ATTRIBUTE',
      '_dts_page_no': 'ATTRIBUTE',
      '_dts_record_no': 'ATTRIBUTE',
      '_dts_cursor_value': 'ATTRIBUTE',
      '_dts_record_hash': 'ATTRIBUTE'
    },
    'technicalOnly': False
  }}
) }}

-- 仅声明用友 ERP API 原始落库表结构；由 DTS API 接入任务（replace_snapshot）负责写入。
select
  cast(null as bigint) as id,
  cast(null as jsonb) as _dts_raw_record,
  cast(null as text) as _dts_source_system,
  cast(null as text) as _dts_source_resource,
  cast(null as text) as _dts_endpoint,
  cast(null as timestamptz) as _dts_import_time,
  cast(null as text) as _dts_batch_id,
  cast(null as text) as _dts_execution_id,
  cast(null as text) as _dts_task_id,
  cast(null as integer) as _dts_page_no,
  cast(null as integer) as _dts_record_no,
  cast(null as text) as _dts_cursor_value,
  cast(null as text) as _dts_record_hash
where false
