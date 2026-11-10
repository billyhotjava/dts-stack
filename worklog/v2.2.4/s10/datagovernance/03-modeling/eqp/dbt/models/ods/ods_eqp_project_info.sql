{{ config(materialized='dts_schema_only', alias='ods_eqp_project_info', dts_ods_landing=True, dts_reuse_existing=True, dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True}, {'name': 'seq_no', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'parent_device_no', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'device_no', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'device_name', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'resp_unit', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'resp_person', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'capability_deadline', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'approved_amount', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'contract_amount', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'paid_amount', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'unpaid_amount', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'deduction_amount', 'data_type': 'varchar(500)', 'nullable': True}, {'name': '_dts_source_system', 'data_type': 'varchar(200)', 'nullable': True}, {'name': '_dts_source_table', 'data_type': 'varchar(300)', 'nullable': True}, {'name': '_dts_import_time', 'data_type': 'timestamp', 'nullable': True, 'default': 'CURRENT_TIMESTAMP'}, {'name': '_dts_batch_id', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_execution_id', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_task_id', 'data_type': 'varchar(64)', 'nullable': True}, {'name': '_dts_source_file', 'data_type': 'varchar(500)', 'nullable': True}, {'name': '_dts_source_sheet', 'data_type': 'varchar(200)', 'nullable': True}, {'name': '_dts_file_hash', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_row_number', 'data_type': 'integer', 'nullable': True}], dts_primary_keys=['id'], tags=['ODS', 'eqp'], meta={'dts': {'modelType': 'SOURCE', 'layer': 'ODS', 'grain': {'statement': '每行一条原始接入记录，按批次保留', 'keys': ['id']}, 'fieldRoles': {'id': 'KEY', 'seq_no': 'ATTRIBUTE', 'parent_device_no': 'ATTRIBUTE', 'device_no': 'ATTRIBUTE', 'device_name': 'ATTRIBUTE', 'resp_unit': 'ATTRIBUTE', 'resp_person': 'ATTRIBUTE', 'capability_deadline': 'ATTRIBUTE', 'approved_amount': 'ATTRIBUTE', 'contract_amount': 'ATTRIBUTE', 'paid_amount': 'ATTRIBUTE', 'unpaid_amount': 'ATTRIBUTE', 'deduction_amount': 'ATTRIBUTE', '_dts_source_system': 'ATTRIBUTE', '_dts_source_table': 'ATTRIBUTE', '_dts_import_time': 'ATTRIBUTE', '_dts_batch_id': 'ATTRIBUTE', '_dts_execution_id': 'ATTRIBUTE', '_dts_task_id': 'ATTRIBUTE', '_dts_source_file': 'ATTRIBUTE', '_dts_source_sheet': 'ATTRIBUTE', '_dts_file_hash': 'ATTRIBUTE', '_dts_row_number': 'ATTRIBUTE'}, 'technicalOnly': False}}) }}

-- 仅声明空表结构；接入任务负责写入。
select
  cast(null as bigint) as id,
  cast(null as varchar(500)) as seq_no,
  cast(null as varchar(500)) as parent_device_no,
  cast(null as varchar(500)) as device_no,
  cast(null as varchar(500)) as device_name,
  cast(null as varchar(500)) as resp_unit,
  cast(null as varchar(500)) as resp_person,
  cast(null as varchar(500)) as capability_deadline,
  cast(null as varchar(500)) as approved_amount,
  cast(null as varchar(500)) as contract_amount,
  cast(null as varchar(500)) as paid_amount,
  cast(null as varchar(500)) as unpaid_amount,
  cast(null as varchar(500)) as deduction_amount,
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
