-- ============================================================
-- 财务四张 ODS 源表参考 DDL（2026-10，S10DC-195/196/197/198）
-- 只用于说明 Excel 字段与 ODS 列的对应关系，不在现场执行。
-- 现场表由模型包 SOURCE/ODS 模型按接入契约创建：业务列 varchar(500)，
-- 另含自增 id 与 _dts_* 追溯列；类型转换在 STG 完成。
-- 研制开始/研制结束为预留列：Excel 暂只有“研制周期”时留空，STG 从周期文本解析。
-- ============================================================

-- S10DC-195 项目预算执行（金额：万元）
CREATE TABLE ods_finance_budget (
    project_no        VARCHAR(500),   -- 项目号
    cycle             VARCHAR(500),   -- 研制周期，如 2025.01-2026.12
    cycle_start       VARCHAR(500),   -- 研制开始（预留）
    cycle_end         VARCHAR(500),   -- 研制结束（预留）
    budget_no         VARCHAR(500),   -- 预算编号
    dept_name         VARCHAR(500),   -- 科室
    budget_content    VARCHAR(500),   -- 采购名称/预算内容
    total_budget      VARCHAR(500),   -- 总预算
    book_cost         VARCHAR(500),   -- 账面成本
    is_major_project  VARCHAR(500)    -- 是否重大项目（是/否）
);

-- S10DC-196 科研项目经费（金额：万元）
CREATE TABLE ods_finance_research_fund (
    project_model     VARCHAR(500),   -- 科研事业型号
    channel           VARCHAR(500),   -- 渠道
    dept_name         VARCHAR(500),   -- 科室
    client_unit       VARCHAR(500),   -- 甲方单位
    cycle             VARCHAR(500),   -- 项目研制周期
    cycle_start       VARCHAR(500),   -- 研制开始（预留）
    cycle_end         VARCHAR(500),   -- 研制结束（预留）
    total_fund        VARCHAR(500),   -- 总经费
    received_fund     VARCHAR(500),   -- 累计收款
    arrears_fund      VARCHAR(500),   -- 欠拨费用
    total_spent       VARCHAR(500),   -- 总支出
    is_major_project  VARCHAR(500)    -- 是否重大项目（是/否）
);

-- S10DC-198 辅助余额-合同维度（金额：元）
CREATE TABLE ods_finance_contract_balance (
    subject_code      VARCHAR(500),   -- 科目编号，1 开头预付、2 开头应付
    subject_name      VARCHAR(500),   -- 科目名称，如 预付账款-材料款
    dept_name         VARCHAR(500),   -- 部门名称
    contract_name     VARCHAR(500),   -- 合同名称，无合同写“—”
    contract_status   VARCHAR(500),   -- 合同状态，如 执行中/已完成/暂停
    balance           VARCHAR(500)    -- 余额
);

-- S10DC-197 辅助余额-个人维度（金额：元；结构与上一版相同）
CREATE TABLE ods_finance_aux_balance_personal (
    subject_code      VARCHAR(500),   -- 科目编号，1122 借款、2211 应付职工薪酬
    subject_name      VARCHAR(500),   -- 科目名称
    employee_dept     VARCHAR(500),   -- 职工部门
    employee_name     VARCHAR(500),   -- 职工名称
    balance           VARCHAR(500)    -- 余额，正数借方、负数贷方
);
