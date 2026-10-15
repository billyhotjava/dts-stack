# 测试数据与接入

每个 `ods_*.csv` 均有对应原样保留的 `.xlsx`。CSV 使用 UTF-8，第一行为 ODS 字段名；空单元格保持空值，不补零。PJM/设备采购 CSV 沿用原数据；财务 CSV 按明确的表头映射从 Excel 提取，布尔值输出 `true/false`，保留科目编号和金额。

| 业务 | 表 | 数据行 |
|---|---|---:|
| PJM | `ods_project_subject_domain_v2` | 50 |
| PJM | `ods_progress_measure_v2`、`ods_quality_issue_v2`、`ods_quality_measure_v2`、`ods_tech_state_v2`、`ods_tech_state_measure_v2`、`ods_risk_info_v2`、`ods_risk_measure_v2`、`ods_material_info_v2` | 各 10 |
| PJM | `ods_budget_v2` | 25 |
| 设备采购 | `ods_eqp_project_info` / `ods_eqp_node_plan_import` / `ods_eqp_payment_plan` | 20 / 83 / 48 |
| 财务 | `ods_finance_own_fund` / `ods_finance_project_fund` / `ods_finance_aux_balance` / `ods_finance_aux_balance_personal` | 18 / 8 / 17 / 15 |

PJM 的 Excel 工作表名就是 ODS 表名。设备采购的工作表分别为 `项目基本信息`、`项目节点计划-导入`、`项目付款计划`；独立 Excel 使用英文字段头，[原始信息表.xlsx](eqp/原始信息表.xlsx) 使用中文表头，三组数据在表头映射后逐值一致。客户模板位于 [templates/项目1014.xlsx](eqp/templates/项目1014.xlsx)。平台接入需明确选工作表，并配置表头到 ODS 字段映射。

财务工作表及表头映射：

| Excel 工作表 | Excel 列（按原顺序） | ODS 列（按相同顺序） |
|---|---|---|
| 年度基金表 | 年度、基金来源、基金类别、金额(万元)、备注 | `year_num,fund_source,fund_category,amount,note` |
| 项目经费表 | 行号、项目编号、研制周期、总经费(万元)、是否重大项目、研究室、项目状态、直接成本控制数(万元)、预留间接费用和收益(万元)、直接成本账面支出总额(万元)、直接成本执行率(%)、间接费用支出和收益总额(万元)、已收款(万元)、待收经费(万元) | `row_no,project_id,cycle,total_fund,is_major_project,research_dept,project_status,direct_ctrl,reserve_indirect,direct_spent,direct_rate,indirect_spent,received_fund,receivable_fund` |
| 辅助余额表-合同 | 科目编号、科目名称、部门名称、合同名称、余额(元) | `subject_code,subject_name,dept_name,contract_name,balance` |
| 辅助余额表-个人维度 | 科目编号、科目名称、职工部门、职工名称、余额(元) | `subject_code,subject_name,employee_dept,employee_name,balance` |

原 PJM/财务说明中的 `load_test_data.sql` 不存在，本目录不沿用该无效命令。测试接入使用平台文件接入及确认后的字段映射。专利样例无 ODS，SQL 内的静态 VALUES 就是输入。

设备采购的现场转换工具是 [项目节点计划转换.html](eqp/tools/node-plan/项目节点计划转换.html)。复制这一份 HTML 即可离线打开：选择 WPS 保存的 `.xlsx`，从 `项目节点计划` 生成仅含 `项目节点计划-导入` 的新文件。输出长表有六列中文表头，需按“序号→seq_no、设备编号→device_no、设备名称→device_name、节点名称→node_name、计划完成时间→plan_finish_date、实际完成时间→actual_finish_date”映射。

原工具和依赖未改动，HTML SHA256 保持 `45ce5aaf23291e9fb0f8af0492b89be9fbee6e5ec1c4b8e6d2b90c5035d3ad50`。原 Chromium 95.0.4638.0 验收记录见 [verification.md](eqp/tools/node-plan/verification.md)。这份证据不覆盖平台大屏和 HTML 大屏原型。

数据固定基准：PJM 预算快照日 `2026-08-12`；设备采购样例生成基准日 `2026-10-14`。模型使用运行日判断状态时，逾期指标会随时间变化。设备采购刻意含“有实际无计划”、父子金额冲突、子任务后墙晚于父任务等样例，不能为了得到全绿结果删掉。PJM 样例项目为 `XM-2026-C01..C10`，财务为另一组项目，跨域关联需另备确认后的共同主数据。

重新生成原始数据的入口保留在 `../../v4/pjm/test/generate_test_data.py`、`../../202610/test/generate_eqp_test_data.py`（相对本目录）；Excel 转换工具源码保留在 `../../202610/offline-node-plan/`。重新生成后通过上一级 `manage.py sync` 同步，不在快照中手改测试行。
