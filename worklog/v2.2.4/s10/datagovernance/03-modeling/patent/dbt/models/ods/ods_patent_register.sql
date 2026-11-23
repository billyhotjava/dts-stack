{{ config(materialized='dts_schema_only', alias='ods_patent_register', dts_ods_landing=True, dts_reuse_existing=True, dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True}, {'name': 'seq_no', 'data_type': 'text', 'nullable': True}, {'name': 'patent_name', 'data_type': 'text', 'nullable': True}, {'name': 'patent_type', 'data_type': 'text', 'nullable': True}, {'name': 'patent_no', 'data_type': 'text', 'nullable': True}, {'name': 'application_date', 'data_type': 'text', 'nullable': True}, {'name': 'authorization_date', 'data_type': 'text', 'nullable': True}, {'name': 'first_publication_date', 'data_type': 'text', 'nullable': True}, {'name': 'patentee', 'data_type': 'text', 'nullable': True}, {'name': 'inventors', 'data_type': 'text', 'nullable': True}, {'name': 'department_name', 'data_type': 'text', 'nullable': True}, {'name': 'agency_name', 'data_type': 'text', 'nullable': True}, {'name': 'patent_status', 'data_type': 'text', 'nullable': True}, {'name': '_dts_source_system', 'data_type': 'varchar(200)', 'nullable': True}, {'name': '_dts_source_table', 'data_type': 'varchar(300)', 'nullable': True}, {'name': '_dts_import_time', 'data_type': 'timestamp', 'nullable': True, 'default': 'CURRENT_TIMESTAMP'}, {'name': '_dts_batch_id', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_execution_id', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_task_id', 'data_type': 'varchar(64)', 'nullable': True}, {'name': '_dts_source_file', 'data_type': 'varchar(500)', 'nullable': True}, {'name': '_dts_source_sheet', 'data_type': 'varchar(200)', 'nullable': True}, {'name': '_dts_file_hash', 'data_type': 'varchar(128)', 'nullable': True}, {'name': '_dts_row_number', 'data_type': 'integer', 'nullable': True}], dts_primary_keys=['id'], tags=['ODS', 'patent', 'domain:PATENT'], meta={'dts': {'domainCode': 'PATENT', 'layer': 'ODS', 'technicalOnly': False, 'modelType': 'SOURCE', 'grain': {'statement': '每行一条文件接入记录，保留原始批次', 'keys': ['id']}, 'fieldRoles': {'id': 'KEY', 'seq_no': 'ATTRIBUTE', 'patent_name': 'ATTRIBUTE', 'patent_type': 'ATTRIBUTE', 'patent_no': 'ATTRIBUTE', 'application_date': 'ATTRIBUTE', 'authorization_date': 'ATTRIBUTE', 'first_publication_date': 'ATTRIBUTE', 'patentee': 'ATTRIBUTE', 'inventors': 'ATTRIBUTE', 'department_name': 'ATTRIBUTE', 'agency_name': 'ATTRIBUTE', 'patent_status': 'ATTRIBUTE', '_dts_source_system': 'ATTRIBUTE', '_dts_source_table': 'ATTRIBUTE', '_dts_import_time': 'ATTRIBUTE', '_dts_batch_id': 'ATTRIBUTE', '_dts_execution_id': 'ATTRIBUTE', '_dts_task_id': 'ATTRIBUTE', '_dts_source_file': 'ATTRIBUTE', '_dts_source_sheet': 'ATTRIBUTE', '_dts_file_hash': 'ATTRIBUTE', '_dts_row_number': 'ATTRIBUTE'}}}) }}

-- 接入层仅声明空表结构；数据由文件接入写入，重复构建不得清空。
select
  cast(null as bigint) as id,
  cast(null as text) as seq_no,
  cast(null as text) as patent_name,
  cast(null as text) as patent_type,
  cast(null as text) as patent_no,
  cast(null as text) as application_date,
  cast(null as text) as authorization_date,
  cast(null as text) as first_publication_date,
  cast(null as text) as patentee,
  cast(null as text) as inventors,
  cast(null as text) as department_name,
  cast(null as text) as agency_name,
  cast(null as text) as patent_status,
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
