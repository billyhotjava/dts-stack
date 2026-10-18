{{ config(materialized='dts_schema_only', alias='ods_budget_v2', dts_ods_landing=True, dts_reuse_existing=True, dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True}, {'name': 'project_no', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'budget_no', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'subtopic', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'research_lab', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'budget_amount_adjusted', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'prepaid_amount', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'book_cost_amount', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'payable_amount', 'data_type': 'varchar(500)', 'nullable': True}, {'name': 'snapshot_date', 'data_type': 'varchar(500)', 'nullable': True}, {'name': '_dts_source_system', 'data_type': 'varchar(200)', 'nullable': True}, {'name': '_dts_source_table', 'data_type': 'varchar(300)', 'nullable': True}, {'name': '_dts_import_time', 'data_type': 'timestamp', 'nullable': True, 'default': 'CURRENT_TIMESTAMP'}, {'name': '_dts_batch_id', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_execution_id', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_task_id', 'data_type': 'varchar(64)', 'nullable': True}, {'name': '_dts_source_file', 'data_type': 'varchar(500)', 'nullable': True}, {'name': '_dts_source_sheet', 'data_type': 'varchar(200)', 'nullable': True}, {'name': '_dts_file_hash', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_row_number', 'data_type': 'integer', 'nullable': True}], dts_primary_keys=['id'], tags=['ODS', 'pjm'], meta={'dts': {'modelType': 'SOURCE', 'layer': 'ODS', 'grain': {'statement': '每行一条原始接入记录，按批次保留', 'keys': ['id']}, 'fieldRoles': {'id': 'KEY', 'project_no': 'ATTRIBUTE', 'budget_no': 'ATTRIBUTE', 'subtopic': 'ATTRIBUTE', 'research_lab': 'ATTRIBUTE', 'budget_amount_adjusted': 'ATTRIBUTE', 'prepaid_amount': 'ATTRIBUTE', 'book_cost_amount': 'ATTRIBUTE', 'payable_amount': 'ATTRIBUTE', 'snapshot_date': 'ATTRIBUTE', '_dts_source_system': 'ATTRIBUTE', '_dts_source_table': 'ATTRIBUTE', '_dts_import_time': 'ATTRIBUTE', '_dts_batch_id': 'ATTRIBUTE', '_dts_execution_id': 'ATTRIBUTE', '_dts_task_id': 'ATTRIBUTE', '_dts_source_file': 'ATTRIBUTE', '_dts_source_sheet': 'ATTRIBUTE', '_dts_file_hash': 'ATTRIBUTE', '_dts_row_number': 'ATTRIBUTE'}, 'technicalOnly': False}}) }}

-- 仅声明空表结构；接入任务负责写入。
select
  cast(null as bigint) as id,
  cast(null as varchar(500)) as project_no,
  cast(null as varchar(500)) as budget_no,
  cast(null as varchar(500)) as subtopic,
  cast(null as varchar(500)) as research_lab,
  cast(null as varchar(500)) as budget_amount_adjusted,
  cast(null as varchar(500)) as prepaid_amount,
  cast(null as varchar(500)) as book_cost_amount,
  cast(null as varchar(500)) as payable_amount,
  cast(null as varchar(500)) as snapshot_date,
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
