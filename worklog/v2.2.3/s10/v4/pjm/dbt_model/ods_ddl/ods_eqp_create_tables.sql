-- 设备采购项目跟踪（eqp = equipment，设备采购域）ODS 源表。
-- 对应 worklog/v2.2.3/s10/202610/项目1014.xlsx 中的"项目基本信息""项目节点计划-导入""项目付款计划"3 个 sheet。
-- 结构按平台接入落地形态：业务列一律 varchar，主键 bigint，附带 _dts_* 技术字段。
-- 只建不删：现场已存在同名表时跳过，绝不 DROP（现场 ODS 由接入任务维护）。

-- 项目基本信息
CREATE TABLE IF NOT EXISTS ods_eqp_project_info (
    id                  bigserial PRIMARY KEY,
    seq_no                   varchar(500),   -- 序号
    parent_device_no         varchar(500),   -- 父设备编号
    device_no                varchar(500),   -- 设备编号
    device_name              varchar(500),   -- 设备名称
    resp_unit                varchar(500),   -- 责任单位
    resp_person              varchar(500),   -- 责任人
    capability_deadline      varchar(500),   -- 科工局形成能力要求时间（项目后墙时间）
    approved_amount          varchar(500),   -- 批复金额
    contract_amount          varchar(500),   -- 合同金额（万元）
    paid_amount              varchar(500),   -- 已付款金额（万元）
    unpaid_amount            varchar(500),   -- 未付款金额
    deduction_amount         varchar(500),   -- 扣款金额
    _dts_source_system       varchar(200),
    _dts_source_table        varchar(300),
    _dts_import_time         timestamp DEFAULT timezone('Asia/Shanghai', now()),
    _dts_batch_id            varchar(128),
    _dts_execution_id        varchar(128),
    _dts_task_id             varchar(64),
    _dts_source_file         varchar(500),
    _dts_source_sheet        varchar(200),
    _dts_file_hash           varchar(128),
    _dts_row_number          integer
);

-- 项目节点计划-导入（长表：每行一个任务 × 一个节点）
-- 旧的宽表 ods_eqp_node_plan 对应客户填写用的"项目节点计划"sheet，已不再建模，现场已建的表保留不动。
CREATE TABLE IF NOT EXISTS ods_eqp_node_plan_import (
    id                  bigserial PRIMARY KEY,
    seq_no                   varchar(500),   -- 序号（导入行号）
    device_no                varchar(500),   -- 设备编号（即任务编号）
    device_name              varchar(500),   -- 设备名称（即任务名称）
    node_name                varchar(500),   -- 节点名称
    plan_finish_date         varchar(500),   -- 计划完成时间
    actual_finish_date       varchar(500),   -- 实际完成时间
    _dts_source_system       varchar(200),
    _dts_source_table        varchar(300),
    _dts_import_time         timestamp DEFAULT timezone('Asia/Shanghai', now()),
    _dts_batch_id            varchar(128),
    _dts_execution_id        varchar(128),
    _dts_task_id             varchar(64),
    _dts_source_file         varchar(500),
    _dts_source_sheet        varchar(200),
    _dts_file_hash           varchar(128),
    _dts_row_number          integer
);

-- 项目付款计划
CREATE TABLE IF NOT EXISTS ods_eqp_payment_plan (
    id                  bigserial PRIMARY KEY,
    seq_no                   varchar(500),   -- 序号
    device_no                varchar(500),   -- 设备编号
    device_name              varchar(500),   -- 设备名称
    payment_node_name        varchar(500),   -- 付款节点名称
    payment_condition        varchar(500),   -- 付款条件
    payment_ratio            varchar(500),   -- 付款比例
    plan_payment_date        varchar(500),   -- 计划付款日期
    actual_payment_date      varchar(500),   -- 实际付款日期
    _dts_source_system       varchar(200),
    _dts_source_table        varchar(300),
    _dts_import_time         timestamp DEFAULT timezone('Asia/Shanghai', now()),
    _dts_batch_id            varchar(128),
    _dts_execution_id        varchar(128),
    _dts_task_id             varchar(64),
    _dts_source_file         varchar(500),
    _dts_source_sheet        varchar(200),
    _dts_file_hash           varchar(128),
    _dts_row_number          integer
);
