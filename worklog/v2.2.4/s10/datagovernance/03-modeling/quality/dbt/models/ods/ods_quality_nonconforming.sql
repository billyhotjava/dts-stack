{{ config(materialized='dts_schema_only', alias='ods_quality_nonconforming', dts_ods_landing=True, dts_reuse_existing=True, dts_columns=[{'name': 'id', 'data_type': 'bigint', 'nullable': False, 'identity': True, 'comment': 'ODS自增主键ID'}, {'name': 'initiated_at', 'data_type': 'text', 'nullable': True, 'comment': '发起时间：不合格品审理单发起日期或时间文本'}, {'name': 'resp_unit', 'data_type': 'text', 'nullable': True, 'comment': '责任单位（部门名称）：当前以部门/科室名称承载'}, {'name': 'product_name', 'data_type': 'text', 'nullable': True, 'comment': '产品名称'}, {'name': 'ncr_desc', 'data_type': 'text', 'nullable': True, 'comment': '不合格品情况描述'}, {'name': 'inspected_qty', 'data_type': 'text', 'nullable': True, 'comment': '送检数'}, {'name': 'nonconforming_qty', 'data_type': 'text', 'nullable': True, 'comment': '不合格品数量'}, {'name': 'matching_target', 'data_type': 'text', 'nullable': True, 'comment': '配套对象'}, {'name': 'project_stage', 'data_type': 'text', 'nullable': True, 'comment': '产品/项目阶段'}, {'name': 'project_code', 'data_type': 'text', 'nullable': True, 'comment': '产品/项目代号'}, {'name': 'characteristic_class', 'data_type': 'text', 'nullable': True, 'comment': '产品特性分类（枚举：一般件、重要件）'}, {'name': 'dept_contact', 'data_type': 'text', 'nullable': True, 'comment': '科室联系人'}, {'name': 'contract_name', 'data_type': 'text', 'nullable': True, 'comment': '合同名称'}, {'name': 'contract_no', 'data_type': 'text', 'nullable': True, 'comment': '合同编号'}, {'name': 'supplier_name', 'data_type': 'text', 'nullable': True, 'comment': '供应商名称'}, {'name': 'impact_analysis', 'data_type': 'text', 'nullable': True, 'comment': '不合格品影响分析'}, {'name': 'nature_assessment', 'data_type': 'text', 'nullable': True, 'comment': '不合格品性质初判'}, {'name': 'disposition_suggestion', 'data_type': 'text', 'nullable': True, 'comment': '不合格品处置方式初步建议'}, {'name': 'is_contract_deviation', 'data_type': 'text', 'nullable': True, 'comment': '是否导致偏离顾客合同要求'}, {'name': 'root_cause_analysis', 'data_type': 'text', 'nullable': True, 'comment': '不合格品产生原因分析'}, {'name': 'secondary_cause', 'data_type': 'text', 'nullable': True, 'comment': '二级原因'}, {'name': 'corrective_action', 'data_type': 'text', 'nullable': True, 'comment': '纠正措施'}, {'name': 'disposition_and_implementation', 'data_type': 'text', 'nullable': True, 'comment': '不合格品处置情况及纠正措施落实情况'}, {'name': 'effectiveness_evaluation', 'data_type': 'text', 'nullable': True, 'comment': '不合格品处置情况及供方纠正和纠正措施有效性评价'}, {'name': 'economic_loss_wan', 'data_type': 'text', 'nullable': True, 'comment': '经济损失（万元，保留3位小数）'}, {'name': 'inspection_type', 'data_type': 'text', 'nullable': True, 'comment': '检验类别（枚举：过程检验、入所检验、最终检验）'}, {'name': 'is_closed', 'data_type': 'text', 'nullable': True, 'comment': '是否闭环'}, {'name': '_dts_source_system', 'data_type': 'varchar(200)', 'nullable': True, 'comment': 'DTS接入技术字段：数据来源系统'}, {'name': '_dts_source_table', 'data_type': 'varchar(300)', 'nullable': True, 'comment': 'DTS接入技术字段：来源表或来源文件名'}, {'name': '_dts_import_time', 'data_type': 'timestamp', 'nullable': True, 'default': 'CURRENT_TIMESTAMP', 'comment': 'DTS接入技术字段：数据接入时间戳'}, {'name': '_dts_batch_id', 'data_type': 'varchar(128)', 'nullable': True, 'comment': 'DTS接入技术字段：接入批次编号'}, {'name': '_dts_execution_id', 'data_type': 'varchar(128)', 'nullable': True, 'comment': 'DTS接入技术字段：接入执行实例编号'}, {'name': '_dts_task_id', 'data_type': 'varchar(64)', 'nullable': True, 'comment': 'DTS接入技术字段：接入任务编号'}, {'name': '_dts_source_file', 'data_type': 'varchar(500)', 'nullable': True, 'comment': 'DTS接入技术字段：来源原始文件名称'}, {'name': '_dts_source_sheet', 'data_type': 'varchar(200)', 'nullable': True, 'comment': 'DTS接入技术字段：来源工作表名称'}, {'name': '_dts_file_hash', 'data_type': 'varchar(128)', 'nullable': True, 'comment': 'DTS接入技术字段：来源文件SHA256校验和'}, {'name': '_dts_row_number', 'data_type': 'integer', 'nullable': True, 'comment': 'DTS接入技术字段：来源文件数据行号'}], dts_primary_keys=['id'], tags=['ODS', 'quality', 'domain:QUALITY'], meta={'dts': {'domainCode': 'QUALITY', 'layer': 'ODS', 'technicalOnly': False, 'modelType': 'SOURCE', 'grain': {'statement': '每行一条不合格品原始文件接入记录，保留原始批次', 'keys': ['id']}, 'fieldRoles': {'id': 'KEY', 'initiated_at': 'ATTRIBUTE', 'resp_unit': 'ATTRIBUTE', 'product_name': 'ATTRIBUTE', 'ncr_desc': 'ATTRIBUTE', 'inspected_qty': 'ATTRIBUTE', 'nonconforming_qty': 'ATTRIBUTE', 'matching_target': 'ATTRIBUTE', 'project_stage': 'ATTRIBUTE', 'project_code': 'ATTRIBUTE', 'characteristic_class': 'ATTRIBUTE', 'dept_contact': 'ATTRIBUTE', 'contract_name': 'ATTRIBUTE', 'contract_no': 'ATTRIBUTE', 'supplier_name': 'ATTRIBUTE', 'impact_analysis': 'ATTRIBUTE', 'nature_assessment': 'ATTRIBUTE', 'disposition_suggestion': 'ATTRIBUTE', 'is_contract_deviation': 'ATTRIBUTE', 'root_cause_analysis': 'ATTRIBUTE', 'secondary_cause': 'ATTRIBUTE', 'corrective_action': 'ATTRIBUTE', 'disposition_and_implementation': 'ATTRIBUTE', 'effectiveness_evaluation': 'ATTRIBUTE', 'economic_loss_wan': 'ATTRIBUTE', 'inspection_type': 'ATTRIBUTE', 'is_closed': 'ATTRIBUTE', '_dts_source_system': 'ATTRIBUTE', '_dts_source_table': 'ATTRIBUTE', '_dts_import_time': 'ATTRIBUTE', '_dts_batch_id': 'ATTRIBUTE', '_dts_execution_id': 'ATTRIBUTE', '_dts_task_id': 'ATTRIBUTE', '_dts_source_file': 'ATTRIBUTE', '_dts_source_sheet': 'ATTRIBUTE', '_dts_file_hash': 'ATTRIBUTE', '_dts_row_number': 'ATTRIBUTE'}}}) }}

-- 不合格品记录台账接入层（ODS）：仅声明空表结构，26项业务字段均按 text 落地，
-- 其中 resp_unit 为责任单位（部门名称），dept_contact 为科室联系人；数据由文件接入写入，重复构建不得清空。
select
  cast(null as bigint) as id, -- ODS自增主键ID
  cast(null as text) as initiated_at, -- 发起时间：不合格品审理单发起日期或时间文本
  cast(null as text) as resp_unit, -- 责任单位（部门名称）：当前以部门/科室名称承载
  cast(null as text) as product_name, -- 产品名称
  cast(null as text) as ncr_desc, -- 不合格品情况描述
  cast(null as text) as inspected_qty, -- 送检数
  cast(null as text) as nonconforming_qty, -- 不合格品数量
  cast(null as text) as matching_target, -- 配套对象
  cast(null as text) as project_stage, -- 产品/项目阶段
  cast(null as text) as project_code, -- 产品/项目代号
  cast(null as text) as characteristic_class, -- 产品特性分类（枚举：一般件、重要件）
  cast(null as text) as dept_contact, -- 科室联系人
  cast(null as text) as contract_name, -- 合同名称
  cast(null as text) as contract_no, -- 合同编号
  cast(null as text) as supplier_name, -- 供应商名称
  cast(null as text) as impact_analysis, -- 不合格品影响分析
  cast(null as text) as nature_assessment, -- 不合格品性质初判
  cast(null as text) as disposition_suggestion, -- 不合格品处置方式初步建议
  cast(null as text) as is_contract_deviation, -- 是否导致偏离顾客合同要求
  cast(null as text) as root_cause_analysis, -- 不合格品产生原因分析
  cast(null as text) as secondary_cause, -- 二级原因
  cast(null as text) as corrective_action, -- 纠正措施
  cast(null as text) as disposition_and_implementation, -- 不合格品处置情况及纠正措施落实情况
  cast(null as text) as effectiveness_evaluation, -- 不合格品处置情况及供方纠正和纠正措施有效性评价
  cast(null as text) as economic_loss_wan, -- 经济损失（万元，保留3位小数）
  cast(null as text) as inspection_type, -- 检验类别（枚举：过程检验、入所检验、最终检验）
  cast(null as text) as is_closed, -- 是否闭环
  cast(null as varchar(200)) as _dts_source_system, -- DTS接入技术字段：数据来源系统
  cast(null as varchar(300)) as _dts_source_table, -- DTS接入技术字段：来源表或来源文件名
  cast(null as timestamp) as _dts_import_time, -- DTS接入技术字段：数据接入时间戳
  cast(null as varchar(128)) as _dts_batch_id, -- DTS接入技术字段：接入批次编号
  cast(null as varchar(128)) as _dts_execution_id, -- DTS接入技术字段：接入执行实例编号
  cast(null as varchar(64)) as _dts_task_id, -- DTS接入技术字段：接入任务编号
  cast(null as varchar(500)) as _dts_source_file, -- DTS接入技术字段：来源原始文件名称
  cast(null as varchar(200)) as _dts_source_sheet, -- DTS接入技术字段：来源工作表名称
  cast(null as varchar(128)) as _dts_file_hash, -- DTS接入技术字段：来源文件SHA256校验和
  cast(null as integer) as _dts_row_number -- DTS接入技术字段：来源文件数据行号
where false
