# 财务文件接入

4 组 CSV/Excel 共 58 行；CSV 从 Excel 映射提取并逐值对账。CSV 第一行为 ODS 字段名，空值保留，布尔写作 true/false。接入到预先构建的 SOURCE/ODS 模型表，配置中文表头映射，不自动推断财务金额单位。

| 表 / 行数 | Excel sheet | 按原顺序映射的 ODS 字段 |
|---|---|---|
| ods_finance_own_fund / 18 | 年度基金表 | year_num,fund_source,fund_category,amount,note |
| ods_finance_project_fund / 8 | 项目经费表 | row_no,project_id,cycle,total_fund,is_major_project,research_dept,project_status,direct_ctrl,reserve_indirect,direct_spent,direct_rate,indirect_spent,received_fund,receivable_fund |
| ods_finance_aux_balance / 17 | 辅助余额表-合同 | subject_code,subject_name,dept_name,contract_name,balance |
| ods_finance_aux_balance_personal / 15 | 辅助余额表-个人维度 | subject_code,subject_name,employee_dept,employee_name,balance |

年度基金/项目经费使用万元；合同/个人余额使用元。项目经费包含重大项目、非重大项目及不同状态；个人余额保留正数、负数和零，用于核对借贷方向与净额。

原说明中的 load_test_data.sql 不存在，统一使用平台文件接入；本地 verify_ods_runtime.py 的 INSERT 仅供隔离测试核验，不替代平台接入验收。
