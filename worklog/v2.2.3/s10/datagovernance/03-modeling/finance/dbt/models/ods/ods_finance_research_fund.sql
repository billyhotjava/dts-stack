{{ config(materialized='dts_schema_only', alias='ods_finance_research_fund', dts_ods_landing=True, dts_reuse_existing=True, dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True}, {'name': 'project_model', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'channel', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'dept_name', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'client_unit', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'cycle', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'cycle_start', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'cycle_end', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'total_fund', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'received_fund', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'arrears_fund', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'total_spent', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'is_major_project', 'data_type': 'varchar(500)', 'nullable': True}, {'name': '_dts_source_system', 'data_type': 'varchar(200)', 'nullable': True}, {'name': '_dts_source_table', 'data_type': 'varchar(300)', 'nullable': True}, {'name': '_dts_import_time', 'data_type': 'timestamp', 'nullable': True, 'default': 'CURRENT_TIMESTAMP'}, {'name': '_dts_batch_id', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_execution_id', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_task_id', 'data_type': 'varchar(64)', 'nullable': True}, {'name': '_dts_source_file', 'data_type': 'varchar(500)', 'nullable': True}, {'name': '_dts_source_sheet', 'data_type': 'varchar(200)', 'nullable': True}, {'name': '_dts_file_hash', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_row_number', 'data_type': 'integer', 'nullable': True}], dts_primary_keys=['id'], tags=['ODS', 'finance', 'domain:FINANCE'], meta={'dts': {'modelType': 'SOURCE', 'layer': 'ODS', 'domainCode': 'FINANCE', 'grain': {'statement': '每行一条原始接入记录，按批次保留', 'keys': ['id']}, 'fieldRoles': {'id': 'KEY', 'project_model': 'ATTRIBUTE', 'channel': 'ATTRIBUTE', 'dept_name': 'ATTRIBUTE', 'client_unit': 'ATTRIBUTE', 'cycle': 'ATTRIBUTE', 'cycle_start': 'ATTRIBUTE', 'cycle_end': 'ATTRIBUTE', 'total_fund': 'ATTRIBUTE', 'received_fund': 'ATTRIBUTE', 'arrears_fund': 'ATTRIBUTE', 'total_spent': 'ATTRIBUTE', 'is_major_project': 'ATTRIBUTE', '_dts_source_system': 'ATTRIBUTE', '_dts_source_table': 'ATTRIBUTE', '_dts_import_time': 'ATTRIBUTE', '_dts_batch_id': 'ATTRIBUTE', '_dts_execution_id': 'ATTRIBUTE', '_dts_task_id': 'ATTRIBUTE', '_dts_source_file': 'ATTRIBUTE', '_dts_source_sheet': 'ATTRIBUTE', '_dts_file_hash': 'ATTRIBUTE', '_dts_row_number': 'ATTRIBUTE'}, 'technicalOnly': False}}) }}

-- 仅声明空表结构；接入任务负责写入。
select
  cast(null as bigint) as id,
  cast(null as varchar(500)) as project_model,
  cast(null as varchar(500)) as channel,
  cast(null as varchar(500)) as dept_name,
  cast(null as varchar(500)) as client_unit,
  cast(null as varchar(500)) as cycle,
  cast(null as varchar(500)) as cycle_start,
  cast(null as varchar(500)) as cycle_end,
  cast(null as varchar(500)) as total_fund,
  cast(null as varchar(500)) as received_fund,
  cast(null as varchar(500)) as arrears_fund,
  cast(null as varchar(500)) as total_spent,
  cast(null as varchar(500)) as is_major_project,
  cast(null as varchar(200)) as _dts_source_system,
  cast(null as varchar(300)) as _dts_source_table,
  cast(null as timestamp) as _dts_import_time,
  cast(null as varchar(128)) as _dts_batch_id,
  cast(null as varchar(128)) as _dts_execution_id,
  cast(null as varchar(64)) as _dts_task_id,
  cast(null as varchar(500)) as _dts_source_file,
  cast(null as varchar(200)) as _dts_source_sheet,
  cast(null as varchar(128)) as _dts_file_hash,
  cast(null as integer) as _dts_row_number
where false
