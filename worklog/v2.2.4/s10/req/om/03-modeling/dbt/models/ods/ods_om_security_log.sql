{{ config(
    materialized='dts_schema_only',
    dts_ods_landing=True,
    dts_reuse_existing=True,
    dts_primary_keys=['id'],
    dts_columns=[
        {'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True, 'comment': 'ODS自增主键'},
        {'name': 'snapshot_date', 'data_type': 'text', 'nullable': True, 'comment': '快照统计日期'},
        {'name': 'record_no', 'data_type': 'text', 'nullable': True, 'comment': '安全月报记录编号'},
        {'name': 'stat_month', 'data_type': 'text', 'nullable': True, 'comment': '统计月份(YYYY-MM)'},
        {'name': 'log_domain_code', 'data_type': 'text', 'nullable': True, 'comment': '安全台账域编码'},
        {'name': 'category_code', 'data_type': 'text', 'nullable': True, 'comment': '安全细分类型编码'},
        {'name': 'record_count', 'data_type': 'text', 'nullable': True, 'comment': '去重完成记录数'},
        {'name': 'source_device', 'data_type': 'text', 'nullable': True, 'comment': '来源设备或平台'},
        {'name': '_dts_source_system', 'data_type': 'varchar(200)', 'nullable': True, 'comment': 'DTS接入技术字段：数据来源系统'},
        {'name': '_dts_source_table', 'data_type': 'varchar(300)', 'nullable': True, 'comment': 'DTS接入技术字段：来源表或来源文件名'},
        {'name': '_dts_import_time', 'data_type': 'timestamp', 'nullable': True, 'comment': 'DTS接入技术字段：数据接入时间戳'},
        {'name': '_dts_batch_id', 'data_type': 'varchar(128)', 'nullable': True, 'comment': 'DTS接入技术字段：接入批次编号'},
        {'name': '_dts_execution_id', 'data_type': 'varchar(128)', 'nullable': True, 'comment': 'DTS接入技术字段：接入执行实例编号'},
        {'name': '_dts_task_id', 'data_type': 'varchar(64)', 'nullable': True, 'comment': 'DTS接入技术字段：接入任务编号'},
        {'name': '_dts_source_file', 'data_type': 'varchar(500)', 'nullable': True, 'comment': 'DTS接入技术字段：来源原始文件名称'},
        {'name': '_dts_source_sheet', 'data_type': 'varchar(200)', 'nullable': True, 'comment': 'DTS接入技术字段：来源工作表名称'},
        {'name': '_dts_file_hash', 'data_type': 'varchar(128)', 'nullable': True, 'comment': 'DTS接入技术字段：来源文件SHA256校验和'},
        {'name': '_dts_row_number', 'data_type': 'integer', 'nullable': True, 'comment': 'DTS接入技术字段：来源文件数据行号'}
    ]
) }}

select
    cast(null as bigint) as id,
    cast(null as text) as snapshot_date,
    cast(null as text) as record_no,
    cast(null as text) as stat_month,
    cast(null as text) as log_domain_code,
    cast(null as text) as category_code,
    cast(null as text) as record_count,
    cast(null as text) as source_device,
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
