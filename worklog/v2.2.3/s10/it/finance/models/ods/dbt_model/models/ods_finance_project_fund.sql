{{ config(materialized='dts_schema_only', alias='ods_finance_project_fund', dts_ods_landing=True, dts_reuse_existing=True, dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True}, {'name': 'row_no', 'data_type': 'text', 'nullable': True}, {'name': 'project_id', 'data_type': 'text', 'nullable': True}, {'name': 'cycle', 'data_type': 'text', 'nullable': True}, {'name': 'total_fund', 'data_type': 'text', 'nullable': True}, {'name': 'is_major_project', 'data_type': 'text', 'nullable': True}, {'name': 'research_dept', 'data_type': 'text', 'nullable': True}, {'name': 'project_status', 'data_type': 'text', 'nullable': True}, {'name': 'direct_ctrl', 'data_type': 'text', 'nullable': True}, {'name': 'reserve_indirect', 'data_type': 'text', 'nullable': True}, {'name': 'direct_spent', 'data_type': 'text', 'nullable': True}, {'name': 'direct_rate', 'data_type': 'text', 'nullable': True}, {'name': 'indirect_spent', 'data_type': 'text', 'nullable': True}, {'name': 'received_fund', 'data_type': 'text', 'nullable': True}, {'name': 'receivable_fund', 'data_type': 'text', 'nullable': True}, {'name': '_dts_source_system', 'data_type': 'text', 'nullable': True, 'default': 'EXCEL_SOURCE'}, {'name': '_dts_source_table', 'data_type': 'text', 'nullable': True}, {'name': '_dts_import_time', 'data_type': 'timestamp', 'nullable': True, 'default': 'CURRENT_TIMESTAMP'}, {'name': '_dts_batch_id', 'data_type': 'text', 'nullable': True}, {'name': '_dts_execution_id', 'data_type': 'text', 'nullable': True}, {'name': '_dts_task_id', 'data_type': 'text', 'nullable': True}, {'name': '_dts_source_file', 'data_type': 'text', 'nullable': True}, {'name': '_dts_source_sheet', 'data_type': 'text', 'nullable': True}, {'name': '_dts_file_hash', 'data_type': 'text', 'nullable': True}, {'name': '_dts_row_number', 'data_type': 'integer', 'nullable': True}], dts_primary_keys=['id'], tags=['ODS', 'finance', 'domain:FINANCE'], meta={'dts': {'modelType': 'SOURCE', 'layer': 'ODS', 'domainCode': 'FINANCE', 'grain': {'statement': '每行一条原始接入记录，按批次保留', 'keys': ['id']}, 'fieldRoles': {'id': 'KEY', 'row_no': 'ATTRIBUTE', 'project_id': 'ATTRIBUTE', 'cycle': 'ATTRIBUTE', 'total_fund': 'ATTRIBUTE', 'is_major_project': 'ATTRIBUTE', 'research_dept': 'ATTRIBUTE', 'project_status': 'ATTRIBUTE', 'direct_ctrl': 'ATTRIBUTE', 'reserve_indirect': 'ATTRIBUTE', 'direct_spent': 'ATTRIBUTE', 'direct_rate': 'ATTRIBUTE', 'indirect_spent': 'ATTRIBUTE', 'received_fund': 'ATTRIBUTE', 'receivable_fund': 'ATTRIBUTE', '_dts_source_system': 'ATTRIBUTE', '_dts_source_table': 'ATTRIBUTE', '_dts_import_time': 'ATTRIBUTE', '_dts_batch_id': 'ATTRIBUTE', '_dts_execution_id': 'ATTRIBUTE', '_dts_task_id': 'ATTRIBUTE', '_dts_source_file': 'ATTRIBUTE', '_dts_source_sheet': 'ATTRIBUTE', '_dts_file_hash': 'ATTRIBUTE', '_dts_row_number': 'ATTRIBUTE'}, 'technicalOnly': False}}) }}

-- 仅声明空表结构；接入任务负责写入。
select
  cast(null as bigint) as id,
  cast(null as text) as row_no,
  cast(null as text) as project_id,
  cast(null as text) as cycle,
  cast(null as text) as total_fund,
  cast(null as text) as is_major_project,
  cast(null as text) as research_dept,
  cast(null as text) as project_status,
  cast(null as text) as direct_ctrl,
  cast(null as text) as reserve_indirect,
  cast(null as text) as direct_spent,
  cast(null as text) as direct_rate,
  cast(null as text) as indirect_spent,
  cast(null as text) as received_fund,
  cast(null as text) as receivable_fund,
  cast(null as text) as _dts_source_system,
  cast(null as text) as _dts_source_table,
  cast(null as timestamp) as _dts_import_time,
  cast(null as text) as _dts_batch_id,
  cast(null as text) as _dts_execution_id,
  cast(null as text) as _dts_task_id,
  cast(null as text) as _dts_source_file,
  cast(null as text) as _dts_source_sheet,
  cast(null as text) as _dts_file_hash,
  cast(null as integer) as _dts_row_number
where false
