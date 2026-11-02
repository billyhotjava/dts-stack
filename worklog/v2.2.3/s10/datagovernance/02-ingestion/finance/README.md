# 财务文件接入

4 份 Excel 共 78 行，由本目录的 `build_test_xlsx.py` 生成（只用标准库，值都是字面量，没有公式；重新生成：`python3 build_test_xlsx.py`）。CSV 由 `../../manage.py sync` 从 Excel 按表头映射提取，并逐值核对。CSV 第一行是 ODS 字段名，空值保留。接入时选择包内预先构建的 SOURCE/ODS 模型表，配置中文表头映射；财务金额单位不自动推断。

| 表 / 行数 | Excel sheet | Excel 表头 → ODS 字段（按顺序） |
|---|---|---|
| ods_finance_budget / 29 | 项目预算 | 项目号、研制周期、预算编号、科室、采购名称/预算内容、总预算、账面成本、是否重大项目 → project_no,cycle,budget_no,dept_name,budget_content,total_budget,book_cost,is_major_project |
| ods_finance_research_fund / 14 | 科研项目经费 | 科研事业型号、渠道、科室、甲方单位、项目研制周期、总经费、累计收款、欠拨费用、总支出、是否重大项目 → project_model,channel,dept_name,client_unit,cycle,total_fund,received_fund,arrears_fund,total_spent,is_major_project |
| ods_finance_contract_balance / 18 | 辅助余额表-合同 | 科目编号、科目名称、部门名称、合同名称、合同状态、余额(元) → subject_code,subject_name,dept_name,contract_name,contract_status,balance |
| ods_finance_aux_balance_personal / 17 | 辅助余额表-个人维度 | 科目编号、科目名称、职工部门、职工名称、余额(元) → subject_code,subject_name,employee_dept,employee_name,balance |

预算和科研经费的表头与 Jira S10DC-195/196 一字不差，单位是万元；合同和个人余额的单位是元。

**研制开始、研制结束是 ODS 预留列（cycle_start/cycle_end），不在 Excel 里。** `manage.py sync` 生成 CSV 时在原位置补两列空值，所以 CSV 比 Excel 多两列；现场接入时这两列不映射，保持为空。

研制周期现在是一个字段，模型从文本解析，支持 `2025.01-2026.12`、`2025-01至2026-12`、`2025年1月~2026年12月`、`2025.01.15—2026.06.30` 等写法；只写到月份时，开始取月初，结束取月末。以后改成两个字段时，接入时把“研制开始”“研制结束”映射到这两列即可，模型优先用这两列，支持 `2025-01-01`、`2025.01`、`202501`、Excel 日期。这条路径由模型里的单独测试 `tests/assert_fin_cycle_parsing.sql` 用字面量覆盖。

## 覆盖的情况

- **预算**：
  - 12 个项目，其中 5 个重大项目；
  - 2 个项目已到期，序时进度封顶 100%；
  - 1 个项目超支，执行率 104.8%；
  - 研制周期的写法有 `2025.01-2026.12`、`2026年1月~2027年6月` 和带日的 `2026-01-01至2027-12-31`；
  - 还有 1 个千分位金额 `1,250.00`。
- **经费**：
  - 14 个型号，5 个渠道；
  - 按 2026-10-25 推算，截止上一年度已结题 5 个（其中 4 个有欠拨）、本年度已结题 1 个、在研 7 个、未开始 1 个；
  - 有 1 个已结题项目超支，总支出大于总经费；
  - 周期写法还有 `2026.02.01—2028.01.31` 和 `2026年3月至2028年2月`。
- **合同**：
  - 6 个部门，预付（1123）、应付（2202）、其他（5xxx）三类科目；
  - 合同状态有执行中、已完成、暂停和未填写；
  - 2 行无合同（合同名称写“—”），1 行余额为 0。
- **个人**：
  - 保留原来的 15 行，余额正数为借方、负数为贷方；
  - 新增零余额 1 行（已结清）和应付薪酬借方余额 1 行（核实是否多付），五种“财务关注”都有样例。

阶段推算和序时进度都按当天日期计算，换一天执行数字会变化。本地 `verify_ods_runtime.py` 中的 INSERT 只用于隔离测试核验，不能代替平台接入验收。
