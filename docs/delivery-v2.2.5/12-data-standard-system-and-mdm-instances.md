# DTS 数据管理平台 v2.2.5 数据标准体系文件与主数据实例汇编

## 1. 文档控制信息与标准体系总框架

### 1.1 文档控制信息

| 属性项 | 内容 |
|---|---|
| 文档编号 | `S10-DTS-V225-DOC-12` |
| 文档名称 | DTS 数据管理平台 v2.2.5 数据标准体系文件与主数据实例汇编（含五大完整主数据实例） |
| 对应技术协议条款 | `2.4.1-4`（PDF p.13，★实质性）、`2.3.1.1-2`（PDF p.3–4，★实质性）、`2.4.1-表一-1/2/3/4`（PDF p.14，★实质性） |
| 对应内部跟踪编号 | `T084` / `T011` / `T095` / `PG-092` / `PG-098` / `PG-099` / `PG-100`～`103`（Jira `S10DC-338 / 344～349`） |
| 对应源码与标准资产基线 | `v2.2.5`（Git 基线 `b226dfb35`）；直接引用仓库 `worklog/v2.2.4/s10/datagovernance/01-planning/`、`03-modeling/`、`04-quality/` 及 `source/dts-mdm/` 真实定义 |
| 编制日期与当前状态 | `2026-12-03` / `v2.2.5-R5 正式送审工程稿（阶段 1 体系正文、标准包与五大实例已成文；甲方口径终审与真机数据对账验收为 PENDING）` |

### 1.2 数据标准体系四类元模型与开发规范架构

依据技术协议 `2.3.1.1-2` 与 `2.4.1-表一-1`，本项目数据标准体系由 **“四大标准规范 + 一套模型开发规范 + 五大主数据实例”** 构成，并全面在 DTS 平台内实现模型化管理：

| 体系板块 | 核心标准范围 | 平台模型化承载入口 | 关联仓库权威资产 |
|---|---|---|---|
| **主数据标准规范**（§2） | 人员、组织机构、项目、供应商、合同唯一编码、权威源与统一 `dept_code` 规范 | `/admin/users`、主数据接口与标准中心 | `source/dts-mdm/.../0001_mdm_initial_schema.sql`、`MdmGatewayResource` |
| **元数据标准规范**（§3） | 技术/业务/操作三类元数据、7 类内置与自定义元模型、非结构化与 dbt `meta.dts` 契约 | `/catalog/metadata-management` | `20261202_14_catalog_metamodel_registry.xml`、`20261202_19_unstructured_file_asset.xml` |
| **指标数据标准规范**（§4） | **采购类、供应商类、财务类、项目管理类**四大指标标准及采购域 18 个数据元素与 6 套码表 | `/data-modeling/metrics/atomic`、`/data-modeling/standards/fields` | `procurement-indicator-standards.json`、`procurement-data-standards.json`、`pjm` `metric-handbook.md`、`finance` `fin_ads.yml`/`fin_dws.yml` |
| **数据模型开发规范**（§5） | 业务域/集市/主题域规划、ODS/STG/DWD/DWS/ADS 命名、主键、部门编码、密级与 dbt 离线包规范 | `/data-architecture`、`/data-modeling/dimensions/workbench` | `warehouse-layers.json`、`subject-domains.json`、`business-categories-and-domains.json`、`data-marts.json` |
| **主数据实例汇编**（§6） | 人员、组织机构、项目、供应商、合同 **5 个完整主数据实例**（满足且超出 ≥3 个要求） | 平台标准/主数据表 + `/openapi/mdm/v1/*` + 数仓公共维表 | 详见 §6.1～§6.5 逐项完整字典与映射 |

---

## 2. 主数据标准规范

### 2.1 主数据编码与唯一性通用规则
1. **稳定 ASCII 主键铁律（禁止中文作连接键）**：所有主数据实体的跨系统主键、组织编码与分类枚举码一律采用大写或规范 ASCII 字符（字母、数字、`-`、`_`），严禁以易受全角/空白/改名影响的中文名称作为跨表外键或权限条件。
2. **全平台统一组织部门编码标准（`dept_code` / `resp_dept_code`）**：
   - 组织机构编码全局大小写不敏感唯一（`LOWER(dept_code)` 唯一约束），空部门在数仓消费层统一归一化为 `UNASSIGNED`；
   - 平台认证声明（Keycloak `dept_code`）、资产归属、数仓模型 `resp_dept_code` 与 BI 服务端过滤谓词 `IN ({{deptCodes}})` 四处严格使用同一套编码字典。
3. **单一权威源与所有权标识**：所有主数据表统一包含 `source_type`（来源类型：`MDM`/`ERP`/`PLM`/`LOCAL`）与 `maintenance_owner`（维护归口）公共治理列，保障上游权威字段不被下游误覆写。
4. **分级分类安全标准（`SecurityLevelCatalog`）**：统一使用四级标准密级枚举：`PUBLIC`（非密/公开）、`INTERNAL`（内部）、`SECRET`（秘密/一般涉密）、`CONFIDENTIAL`（机密/重要涉密）；个人联系方式与身份信息统一标定涉敏并默认掩码脱敏。
5. **变更游标与快照对账契约**：主数据变更统一写入单调递增日志表 `mdm_change_log`（`change_seq`、`entity_type`、`entity_code`、`change_type`、`payload_json`、`changed_at`），对外接口统一返回 `X-Data-As-Of` 快照时间戳。

---

## 3. 元数据标准规范

### 3.1 元模型体系标准（对齐 `20261202_14_catalog_metamodel_registry.xml`）
平台元数据遵循三分类（`TECHNICAL` 技术、`BUSINESS` 业务、`OPERATIONAL` 操作）与 7 大内置核心元模型标准，并允许经评审后通过 5 张元模型注册表受控扩展：

| 内置元模型编码 | 中文名称 | 分类 | 上级元模型 | 必填标准属性要求 |
|---|---|---|---|---|
| `DATABASE` | 数据库 | `TECHNICAL` | — | 数据源编码、数据库方言（PG/DM/Oracle/MySQL/MSSQL）、环境标识、责任运维人 |
| `SCHEMA` | 模式/库空间 | `TECHNICAL` | `DATABASE` | 模式名、所属分层或业务系统 |
| `TABLE` | 数据表/视图 | `TECHNICAL` | `SCHEMA` | 物理表名、中文业务名、数据域编码、数仓分层、责任部门 `resp_dept_code`、数据密级、表粒度声明 |
| `COLUMN` | 数据字段 | `TECHNICAL` | `TABLE` | 字段物理名、中文名、数据类型、是否必填、字段角色（`KEY`/`DIMENSION`/`MEASURE`/`ATTRIBUTE`）、关联数据标准编码、是否涉敏与脱敏函数 |
| `REPORT` | BI 报表/大屏 | `BUSINESS` | — | 报表编码、所属集市与主题域、引用的 ADS/DWS 模型、权限过滤模式、发布人 |
| `API` | 数据服务 API | `OPERATIONAL` | — | 接口编码（`Grant`）、输出格式（JSON/XML/CSV）、最大密级上限、写策略状态、QPS 限流 |
| `INDICATOR` | 业务指标 | `BUSINESS` | — | 指标编码、指标大类、原子/派生类型、业务/技术口径、分子分母列、自定义扩展属性 `custom_attributes` |

### 3.2 dbt 模型 `meta.dts` 元数据契约标准
全部纳入数仓的 dbt 模型必须在 `schema.yml` 中声明完整 `meta.dts` 元数据区块，供平台导入解析与目录自动注册：
- `domainCode`：数据域语义键（如 `PROCUREMENT`、`FINANCE`、`QUALITY`、`PATENT`、`EQP`、`Domain_Prj`）；
- `layer`：标准数仓分层（`ODS`/`STG`/`DWD`/`DWS`/`ADS`）；
- `modelType`：模型类型（`SOURCE`/`DIMENSION`/`FACT`/`SUMMARY`/`APPLICATION`/`TECHNICAL`）；
- `technicalOnly`：技术辅助视图（`STG`/别名表）标 `true`，正式业务消费表标 `false`；
- `grain`：明确 `statement`（粒度中文说明）与 `keys`（唯一主键字段列表）；
- `fieldRoles`：逐列标明 `KEY`、`DIMENSION`、`MEASURE`、`ATTRIBUTE`；
- `sourceRefs`：声明上游血缘引用（`kind`、`ref`、`layer`）。

### 3.3 非结构化文件元数据标准（对齐 `20261202_19_unstructured_file_asset.xml`）
纳入 `catalog_unstructured_asset` 的非结构化文件（PDF、DOC/DOCX、XLSX、设计图纸说明等）必须登记：资产唯一 ID、文件原名、MIME 类型、文件大小、SHA-256 摘要、所属业务域、责任部门编码 `dept_code`、安全密级与业务标签，确保与结构化表资产同口径检索与权限管控。

---

## 4. 指标数据标准规范（覆盖四大指标标准）

### 4.1 通用指标命名与口径设计铁律
1. **编码规范**：采用 `<域缩写>_<主题缩写>_<度量语义>` 命名（采购/供应商采用大写蛇形 `PROC_*` / `SUP_*`，PJM 既有成熟包沿用小写蛇形 `pjm_*` 并保持向后兼容），全所唯一。
2. **分子分母原始留存铁律**：所有 `DERIVED_RATE`（比率类）与 `DERIVED_AVG`（均分类）指标必须在来源 DWS/ADS 表中保留原始分子列（`numeratorColumn`）与分母列（`denominatorColumn`），跨多部门授权查询（`IN ({{deptCodes}})`）时执行 `SUM(分子) / SUM(分母)` 实时加权重算；零分母按域口径统一返回 `0`（采购域）或 `NULL`（PJM 域），严禁除零报错或百分比二次平均。
3. **扩展属性标准**：通过 `gov_indicator_definition.custom_attributes`（JSONB）按需补充考核周期、归口处室、看板挂载点、预警上下限等扩展元数据。

### 4.2 采购类指标数据标准（`PG-100`，引自 `IND_PACK_PROCUREMENT_V225`）

直接引用仓库正式标准包 [procurement-indicator-standards.json](../../worklog/v2.2.4/s10/datagovernance/01-planning/procurement/procurement-indicator-standards.json) 中的 **13 项采购类指标**（全部绑定 `resp_dept_code` 并支持多部门重算）：

| 序号 | 指标编码 | 指标中文名 | 类型 | 归口主题域 | 来源 ADS 模型 | 单位/精度 | 密级 | 分子列 / 分母列与计算公式 |
|---:|---|---|---|---|---|---|---|---|
| 1 | `PROC_PLAN_TOTAL_COUNT` | 全口径采购计划项数 | `ATOMIC` | `PROC_PLAN_EXEC` | `ads_proc_plan_exec_kpi` | 项 / 0 | `INTERNAL` | `COALESCE(SUM(total_plan_count), 0)`（剔除已取消项） |
| 2 | `PROC_PLAN_PLANNED_AMOUNT_WAN` | 采购计划预算总额 | `ATOMIC` | `PROC_PLAN_EXEC` | `ads_proc_plan_exec_kpi` | 万元 / 2 | `SECRET` | `ROUND(COALESCE(SUM(planned_amount_wan), 0), 2)` |
| 3 | `PROC_PLAN_EXECUTED_AMOUNT_WAN` | 采购计划已执行金额 | `ATOMIC` | `PROC_PLAN_EXEC` | `ads_proc_plan_exec_kpi` | 万元 / 2 | `SECRET` | `ROUND(COALESCE(SUM(executed_amount_wan), 0), 2)` |
| 4 | `PROC_PLAN_AMOUNT_EXEC_RATE` | 采购计划金额执行率 | `DERIVED_RATE` | `PROC_PLAN_EXEC` | `ads_proc_plan_exec_kpi` | % / 2 | `INTERNAL` | `SUM(executed_amount_wan) / SUM(planned_amount_wan) * 100` |
| 5 | `PROC_PLAN_COUNT_COMPLETION_RATE` | 采购计划项数完成率 | `DERIVED_RATE` | `PROC_PLAN_EXEC` | `ads_proc_plan_exec_kpi` | % / 2 | `INTERNAL` | `SUM(completed_plan_count) / SUM(total_plan_count) * 100` |
| 6 | `PROC_PLAN_ONTIME_RATE` | 采购计划按期完成率 | `DERIVED_RATE` | `PROC_PLAN_EXEC` | `ads_proc_plan_exec_kpi` | % / 2 | `INTERNAL` | `SUM(on_time_completed_count) / SUM(due_plan_count) * 100` |
| 7 | `PROC_PLAN_OVERDUE_COUNT` | 采购计划逾期项数 | `ATOMIC` | `PROC_PLAN_EXEC` | `ads_proc_plan_exec_kpi` | 项 / 0 | `INTERNAL` | `COALESCE(SUM(overdue_plan_count), 0)` |
| 8 | `PROC_CONTRACT_TOTAL_COUNT` | 计划签订采购合同总数 | `ATOMIC` | `PROC_CONTRACT_SIGNING` | `ads_proc_contract_signing_kpi` | 份 / 0 | `INTERNAL` | `COALESCE(SUM(total_contract_count), 0)`（剔除中止取消） |
| 9 | `PROC_CONTRACT_SIGNING_RATE` | 合同签订完成率 | `DERIVED_RATE` | `PROC_CONTRACT_SIGNING` | `ads_proc_contract_signing_kpi` | % / 2 | `INTERNAL` | `SUM(signed_contract_count) / SUM(total_contract_count) * 100` |
| 10 | `PROC_CONTRACT_ONTIME_SIGNING_RATE` | 合同按期签订率 | `DERIVED_RATE` | `PROC_CONTRACT_SIGNING` | `ads_proc_contract_signing_kpi` | % / 2 | `INTERNAL` | `SUM(on_time_signed_count) / SUM(signed_contract_count) * 100` |
| 11 | `PROC_CONTRACT_SIGNED_AMOUNT_WAN` | 合同签订总金额 | `ATOMIC` | `PROC_CONTRACT_SIGNING` | `ads_proc_contract_signing_kpi` | 万元 / 2 | `SECRET` | `ROUND(COALESCE(SUM(signed_amount_wan), 0), 2)` |
| 12 | `PROC_CONTRACT_PAYMENT_RATE` | 合同付款进度率 | `DERIVED_RATE` | `PROC_CONTRACT_SIGNING` | `ads_proc_contract_signing_kpi` | % / 2 | `INTERNAL` | `SUM(paid_amount_wan) / SUM(signed_amount_wan) * 100` |
| 13 | `PROC_CONTRACT_OVERDUE_UNSIGNED_COUNT` | 超期未签合同数 | `ATOMIC` | `PROC_CONTRACT_SIGNING` | `ads_proc_contract_signing_kpi` | 份 / 0 | `INTERNAL` | `COALESCE(SUM(overdue_unsigned_count), 0)` |

### 4.3 供应商类指标数据标准（`PG-101`，引自 `IND_PACK_PROCUREMENT_V225`）

直接引用 [procurement-indicator-standards.json](../../worklog/v2.2.4/s10/datagovernance/01-planning/procurement/procurement-indicator-standards.json) 中的 **6 项供应商类指标**：

| 序号 | 指标编码 | 指标中文名 | 类型 | 归口主题域 | 来源 ADS 模型 | 单位/精度 | 密级 | 分子列 / 分母列与计算公式 |
|---:|---|---|---|---|---|---|---|---|
| 1 | `SUP_EVAL_TOTAL_COUNT` | 参评供应商总数 | `ATOMIC` | `PROC_SUPPLIER_PERF` | `ads_proc_supplier_perf_kpi` | 家次 / 0 | `INTERNAL` | `COALESCE(SUM(evaluated_supplier_count), 0)` |
| 2 | `SUP_EVAL_QUALITY_SUPPLIER_RATE` | A/B 级优质供应商占比 | `DERIVED_RATE` | `PROC_SUPPLIER_PERF` | `ads_proc_supplier_perf_kpi` | % / 2 | `INTERNAL` | `SUM(ab_grade_supplier_count) / SUM(evaluated_supplier_count) * 100` |
| 3 | `SUP_DELIVERY_ONTIME_RATE` | 供应商按期交货率 | `DERIVED_RATE` | `PROC_SUPPLIER_PERF` | `ads_proc_supplier_perf_kpi` | % / 2 | `INTERNAL` | `SUM(on_time_delivery_orders) / SUM(total_delivery_orders) * 100` |
| 4 | `SUP_QUALITY_PASS_RATE` | 供应商来料质量合格率 | `DERIVED_RATE` | `PROC_SUPPLIER_PERF` | `ads_proc_supplier_perf_kpi` | % / 2 | `INTERNAL` | `SUM(quality_pass_batches) / SUM(total_inspected_batches) * 100` |
| 5 | `SUP_COMPOSITE_AVG_SCORE` | 供应商综合履约均分 | `DERIVED_AVG` | `PROC_SUPPLIER_PERF` | `ads_proc_supplier_perf_kpi` | 分 / 2 | `INTERNAL` | `SUM(composite_score_sum) / SUM(evaluated_supplier_count)` |
| 6 | `SUP_RISK_WARN_COUNT` | 履约预警/暂停供应商数 | `ATOMIC` | `PROC_SUPPLIER_PERF` | `ads_proc_supplier_perf_kpi` | 家次 / 0 | `INTERNAL` | `COALESCE(SUM(risk_warn_supplier_count), 0)`（命中 `SR-WARN`/`SR-SUSPEND`） |

### 4.4 财务类指标数据标准（`PG-102`，引自 `finance` 与 `research-contract` 数仓契约）

对齐仓库财务域 [fin_ads.yml](../../worklog/v2.2.4/s10/datagovernance/03-modeling/finance/dbt/models/fin_ads.yml)、[fin_dws.yml](../../worklog/v2.2.4/s10/datagovernance/03-modeling/finance/dbt/models/fin_dws.yml)、[fin_research_contract.yml](../../worklog/v2.2.4/s10/datagovernance/03-modeling/research-contract/dbt/models/fin_research_contract.yml) 及 PJM 预算模型口径，形成财务类核心指标标准：

| 序号 | 标准指标编码 | 指标中文名 | 归口主题域 | 来源数仓模型（真实表名） | 单位 | 业务与计算口径 |
|---:|---|---|---|---|---|---|
| 1 | `FIN_BUDG_TOTAL` | 预算总额（总预算） | `FIN_BUDGET` | `biz_ads_budget_project_progress` / `biz_dws_budget_by_dept` | 万元 | 批复/调整后项目与科室预算总额合计（`total_budget`） |
| 2 | `FIN_BUDG_BOOK_COST` | 账面成本（已确认支出） | `FIN_BUDGET` | `biz_ads_budget_project_progress` / `biz_dws_budget_by_project` | 万元 | 已验收、有发票的账面已入账支出合计（`book_cost`） |
| 3 | `FIN_BUDG_REMAINING` | 剩余可用预算 | `FIN_BUDGET` | `biz_ads_budget_project_progress` / `biz_dws_budget_by_dept` | 万元 | 总预算扣除已执行/账面成本后的余额（`remaining_budget`，负值即超支） |
| 4 | `FIN_BUDG_OVERRUN_AMT` | 预算超支金额 | `FIN_BUDGET` | `biz_dws_budget_by_project` | 万元 | 单条预算超出批复额部分合计（`overrun_amount`） |
| 5 | `FIN_BUDG_EXEC_RATE` | 预算执行率 | `FIN_BUDGET` | `biz_ads_budget_project_progress` | % | `SUM(book_cost) / SUM(total_budget) * 100`（PJM 三本账口径按 `已执行/预算总额`） |
| 6 | `FIN_BUDG_TIME_PROGRESS_RATE` | 项目序时进度 | `FIN_BUDGET` | `biz_ads_budget_project_progress` | % | 按查询当天 `as_of_date` 在研制周期 `[cycle_start_date, cycle_end_date]` 中所处时间占比（0–100） |
| 7 | `FIN_FUND_TOTAL` | 科研项目总经费 | `FIN_PROJECT_FUND` | `biz_ads_research_fund_status` / `biz_dws_research_fund_by_channel` | 万元 | 科研事业型号按经费渠道汇总的总批复经费（`total_fund`） |
| 8 | `FIN_FUND_RECEIVED` | 科研经费累计收款 | `FIN_PROJECT_FUND` | `biz_ads_research_fund_status` | 万元 | 累计到账拨款合计（`received_fund`），配套 `pending_receipt`（待收经费）与 `arrears_fund`（欠拨费用） |
| 9 | `FIN_FUND_SPENT` | 科研经费总支出与剩余 | `FIN_PROJECT_FUND` | `biz_ads_research_fund_status` | 万元 | `total_spent`（总支出）与 `remaining_fund`（剩余经费），结合 `is_overspent` 标识超支预警 |
| 10 | `FIN_CONTRACT_PREPAID_BAL` | 合同辅助预付余额 | `FIN_CONTRACT_BALANCE` | `biz_dws_contract_balance_by_dept` | 元 | 按部门汇总的往来预付科目余额（`prepaid_balance`） |
| 11 | `FIN_CONTRACT_PAYABLE_BAL` | 合同辅助应付余额 | `FIN_CONTRACT_BALANCE` | `biz_dws_contract_balance_by_dept` | 元 | 按部门汇总的往来应付科目余额（`payable_balance`）及其他科目余额（`other_balance`） |
| 12 | `FIN_PERSONAL_NET_BAL` | 个人往来净余额 | `FIN_PERSONAL_BALANCE` | `biz_dws_aux_balance_personal_by_dept` | 元 | 个人借方发生额与贷方发生额净值（`net_balance`），附 `attention_count` 重点关注人数 |
| 13 | `FIN_RES_CONTRACT_AMT` | 科研采购合同经费与人工/预付/应付 | `FIN_RESEARCH_CONTRACT` | `biz_dwd_research_contract` / `biz_dws_research_contract_by_unit` | 万元 | 按统计年度与责任单位汇总的 `contract_amount`、`labor_cost`、`prepaid_amount`、`payable_amount` |

### 4.5 项目管理类指标数据标准（`PG-103`，引自 `pjm` `metric-handbook.md`）

直接引用仓库项目管理域权威指标手册 [metric-handbook.md](../../worklog/v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/docs/metric-handbook.md) 中的核心指标标准（全册覆盖 65 项已编码指标，下表精选各专题代表性主指标）：

| 专题分类 | 真实指标编码 | 指标中文名 | 单位 | 计算公式与统计范围说明 |
|---|---|---|---|---|
| **项目综合总览** | `pjm_project_total` / `pjm_project_active` / `pjm_project_delay` | 项目总数 / 进行中项目 / 延期项目数 | 个 | 按周期内上报项目编号去重计数；存在未完成节点计进行中，存在超期未完成节点计延期 |
| **项目综合总览** | `pjm_composite_health` | 项目综合健康度 | 分 | `进度健康度 × 40% + 质量健康度 × 30% + 技术状态健康度 × 30%` |
| **项目综合总览** | `pjm_risk_warning_index` | 项目风险预警指数 | 点 | `未完成里程碑数 × 3 + 高风险未完成节点数 × 2 + 超期未完成节点数 × 1`（值越低风险越小） |
| **项目进度** | `pjm_prog_completion_rate` | 节点完成百分比 | % | `(按时完成 + 超期完成 + 周期外完成) ÷ (已到时间节点 + 周期外完成) × 100%` |
| **项目进度** | `pjm_prog_on_time_rate` | 节点按时完成率 | % | `按时完成节点数 ÷ (已到时间节点数 + 周期外完成节点数) × 100%` |
| **项目进度** | `pjm_prog_milestone_on_time_rate` | 里程碑节点按时完成率 | % | `里程碑按时完成数 ÷ 里程碑节点总数 × 100%` |
| **项目进度** | `pjm_prog_health_score` | 进度健康度评分 | 分 | `节点按时完成率 × 40% + 里程碑按时完成率 × 30% + (100 - 节点不正常率) × 30%` |
| **项目质量** | `pjm_qual_new_issues` / `pjm_qual_open_issues` | 新增质量问题数 / 现存未归零问题数 | 个 | 新增按发生日期筛周期；现存为全量状态=`未完成归零`问题数 |
| **项目质量** | `pjm_qual_zero_rate` / `pjm_qual_plan_submit_rate` | 质量问题归零率 / 归零计划提交率 | % | `已完成归零数 ÷ 新增问题数 × 100%`；`(新增 - 未提交计划) ÷ 新增 × 100%` |
| **项目质量** | `pjm_qual_health_score` | 质量健康度评分 | 分 | `归零率 × 50% + 归零计划提交率 × 30% + (100 - 现存率) × 20%` |
| **技术状态** | `pjm_tech_total_changes` / `pjm_tech_reform_pending_i_ii` | 技术状态变更单总数 / I、II 类未落实整改数 | 个 | 周期内 I/II/III 类更改单总数及 I/II 类未落实整改存量 |
| **技术状态** | `pjm_tech_signature_rate` / `pjm_tech_reform_rate` | 变更单签署完成率 / I、II 类整改落实率 | % | `已签署 ÷ (已签署 + 未签署) × 100%`；`已整改 ÷ (已整改 + 未整改) × 100%` |
| **项目风险** | `pjm_risk_total` / `pjm_risk_open` / `pjm_risk_release_rate` | 风险总数 / 未释放风险数 / 风险释放率 | 个 / % | 周期内高中低风险总数、截止结束日未释放数及 `已释放 ÷ 总风险 × 100%` |
| **物料采购** | `pjm_procurement_by_dept` | 物料采购（按科室） | 项 | 按合同要求到货月份和责任科室统计重要物料条目数 |
| **项目预算** | `pjm_budg_total` / `pjm_budg_executed` / `pjm_budg_execution_rate` / `pjm_budg_health_score` | 调整后预算总额 / 三本账已执行金额 / 预算执行率 / 预算健康度评分 | 万元 / % / 分 | 三本账 = `预付账款 + 账面成本 + 应付账款`；`预算健康度 = 无超支控制 × 0.7 + 支付健康 × 0.3` |

### 4.6 采购域参考代码字典与基础数据元素标准摘录（引自 `STD_PACK_PROCUREMENT_V225`）

直接引用 [procurement-data-standards.json](../../worklog/v2.2.4/s10/datagovernance/01-planning/procurement/procurement-data-standards.json)，全部 6 套字典均严格执行 `dim-code-design` 大写 ASCII `standardCode` 规范，配套 18 个 `DE_PROC_*` 数据元素与 [procurement-quality-rules.json](../../worklog/v2.2.4/s10/datagovernance/04-quality/procurement/procurement-quality-rules.json) 中 16 条质量核查规则：

| 字典编码 | 字典名称 | 标准 ASCII 码项清单 | 对应数据元素编码 |
|---|---|---|---|
| `DICT_PROC_PLAN_CATEGORY` | 采购计划类别 | `PC-EQUIP`（设备仪器）、`PC-MATERIAL`（元器件及物资）、`PC-OUTSOURCE`（外协加工）、`PC-SERVICE`（技术服务）、`PC-OTHER`（其他） | `DE_PROC_PLAN_CATEGORY` |
| `DICT_PROC_PLAN_STATUS` | 采购计划执行状态 | `PS-DRAFT`（编制中）、`PS-APPROVED`（已批复待执行）、`PS-IN_PROGRESS`（执行中）、`PS-COMPLETED`（已完成）、`PS-DELAYED`（逾期未完成）、`PS-CANCELLED`（已取消/终止） | `DE_PROC_PLAN_STATUS` |
| `DICT_PROC_SUPPLIER_GRADE` | 供应商履约评价等级 | `SG-A`（优秀）、`SG-B`（良好）、`SG-C`（合格）、`SG-D`（预警整改）、`SG-BLACKLIST`（暂停合作/黑名单） | `DE_PROC_SUPPLIER_GRADE` |
| `DICT_PROC_SUPPLIER_RISK` | 供应商履约风险等级 | `SR-NORMAL`（正常）、`SR-WATCH`（关注）、`SR-WARN`（预警）、`SR-SUSPEND`（暂停/清退） | 关联 `dwd_proc_supplier_fulfillment_detail` |
| `DICT_PROC_CONTRACT_TYPE` | 采购合同类型 | `CT-PURCHASE`（物资设备采购）、`CT-OUTSOURCE`（科研外协）、`CT-TECH_SERVICE`（技术服务）、`CT-FRAMEWORK`（年度框架）、`CT-OTHER`（其他） | 关联 `dwd_proc_contract_signing_detail` |
| `DICT_PROC_SIGNING_STAGE` | 合同签订进度阶段 | `SS-INIT`（立项待起草）、`SS-REVIEW`（合同评审中）、`SS-APPROVING`（会签审批中）、`SS-SIGNED`（已正式签订）、`SS-ARCHIVED`（已履行归档）、`SS-TERMINATED`（已中止/取消） | `DE_PROC_SIGNING_STAGE` |

---

## 5. 数据模型开发规范（ODS / STG / DWD / DWS / ADS 与 dbt 离线包）

### 5.1 架构分层与域/集市/主题域编码体系
依据 [business-categories-and-domains.json](../../worklog/v2.2.4/s10/datagovernance/01-planning/business-categories-and-domains.json)、[data-marts.json](../../worklog/v2.2.4/s10/datagovernance/01-planning/data-marts.json)、[subject-domains.json](../../worklog/v2.2.4/s10/datagovernance/01-planning/subject-domains.json)、[procurement-subject-domain.json](../../worklog/v2.2.4/s10/datagovernance/01-planning/procurement/procurement-subject-domain.json) 与 [warehouse-layers.json](../../worklog/v2.2.4/s10/datagovernance/01-planning/warehouse-layers.json)：
- **业务分类**：`S10_PRJ`（研究所业务）；
- **8 大数据域**：`Domain_Prj`（项目管理域）、`PROCUREMENT`（采购业务域，v2.2.5 新增）、`FINANCE`（财务管理域）、`QUALITY`（质量管理域）、`EQP`（设备领域）、`PATENT`（专利域）、`PRODUCT_TECH`（技术状态域）、`MATERIAL_SUPPLY`（物料供应域）；
- **6 大数据集市**：`PJM_MART`、`PROCUREMENT_MART`、`FINANCE_MART`、`QUALITY_MART`、`EQP_MART`、`PATENT_MART`（共 21 个规划主题域：既有 18 个 + 采购域 3 个）；
- **6 个系统分层编码**：`ODS_RAW`（数据引入层）、`ODS_STANDARDIZED`（可选标准化引入层）、`STG`（技术清洗层）、`DWD`（明细数据层，兼容存放 `DIM` 公共维表）、`DWS`（汇总数据层）、`ADS`（应用数据层）。

### 5.2 命名、主键、部门编码与密级字段强制规范

| 规范维度 | 强制开发规则 | 正例 / 违例说明 |
|---|---|---|
| **表命名规范** | 全部小写蛇形，前缀严格标明分层与域：`ods_<域>_<表>`、`stg_<域>__<表>`（或 `stg_<域>_<表>`）、`dim_<域>_<维>`、`biz_dwd_<域>_<表>` / `dwd_<域>_<表>`、`biz_dws_<域>_<表>` / `dws_<域>_<表>`、`biz_ads_<域>_<表>` / `ads_<域>_<表>` | 正例：`dwd_proc_plan_exec_detail`、`ads_proc_plan_exec_kpi`、`biz_ads_budget_project_progress` |
| **主键与代理键规范** | ODS 自增主键 `id`；DWD/DWS/ADS 必须定义确定性业务主键或复合代理键（如 `plan_key`、`eval_key`、`research_contract_id`）并配套 `unique` + `not_null` dbt 测试；维度编码主键必须为大写 ASCII 稳定码（`dim-code-design`） | 违例：用中文部门名或带空格合同名称作 `JOIN` 主键 |
| **ODS 技术列规范** | 所有受管 ODS 业务字段一律按 `text` 无损落库，并强制附加技术追踪列：`_dts_task_id`、`_dts_batch_id`、`_dts_ingested_at`（或 `_dts_import_time`）、`_dts_source_system`、`_dts_source_file`、`_dts_row_number` | STG 视图通过窗口函数按业务主键 + `_dts_ingested_at DESC, _dts_batch_id DESC` 去重，**保留多部门跨批次历史数据，严禁按单批截断清空其他部门记录** |
| **统一部门编码规范** | 所有业务明细、汇总与应用表强制保留规范部门编码列 `resp_dept_code`（及展示列 `resp_dept_name`），空值归一 `UNASSIGNED` | BI 大屏 SQL 强制拼接服务端安全过滤 `WHERE resp_dept_code IN ({{deptCodes}})` |
| **密级与脱敏规范** | 涉密表/列必须在标准及元数据中标定 `classification`（`PUBLIC`/`INTERNAL`/`SECRET`/`CONFIDENTIAL`）；涉敏个人隐私字段（如 `supplier_contact_phone`）仅存于受控 ODS/授权明细，DWS/ADS 层原则上不透传原值或强制掩码脱敏 | 配套质量规则 `QR_PROC_SUPPLIER_CONTACT_SENSITIVE_GUARD` 持续巡检 |

### 5.3 dbt 离线交付包工程构建与验收规范
1. **零外网依赖自包含**：离线包不得声明外部 `dbtPackageDependencies`（必须为 `[]`），公共解析宏（`nullif_placeholder.sql`、`parse_numeric_safe.sql`、`get_custom_schema.sql`、`ensure_date_helpers.sql`、`dts_schema_only.sql`）内嵌于包内 `macros/` 目录。
2. **强制编译制品与溯源清单**：正式集成 ZIP 包内必须包含真实编译产物 `target/manifest.json`、`target/catalog.json`、源码哈希溯源文件 `source-provenance.json` 与隔离构建证据 `package-build-evidence.json`，禁止提交未编译草稿或假造测试通过日志。
3. **二次全量重跑零漂移**：离线包须在隔离 `postgres:17.6` + `dts-dbt:1.10.0` 容器中连续执行两轮全量 `dbt build`，核验全部模型与测试通过且业务结果哈希完全一致（`fullReloadBusinessDataUnchanged = true`）。
4. **交付清单登记核验**：包 ZIP、`.sha256` 及构建证据登记至 `delivery-manifest.json` 后，必须通过 `./bin/verify-delivery-manifest.sh` 校验达到 `missing=0, mismatches=0`。

---

## 6. 主数据实例汇编（5 个完整主数据实例，满足协议 `2.4.1-表一-2` ≥3 个要求）

本章节逐项提供 **人员、组织机构、项目、供应商、合同 5 个正式主数据实例文档**，均严格对齐仓库真实表结构、标准规范与接口契约。

---

### 6.1 实例 1：人员主数据（`mdm_person` / `MDM_PERSONNEL`）

1. **编码规则与唯一标识**
   - 业务唯一编码：`person_code`（院所员工唯一工号，ASCII 字母/数字，全库唯一约束 `ux_mdm_person_person_code`）；
   - 登录账号分离：`account` 与 `person_code` 清晰分离（允许非登录人员为空；非空时大小写不敏感全局唯一 `ux_mdm_person_account_lower`）；
   - 外部系统映射键：`diep_id`（一体化平台人员唯一 ID）。
2. **权威来源与同步链路**
   - **唯一权威源**：研究所一体化平台人事主数据接口（`source_type = 'MDM'`），受控本地补充仅限测试/特殊运维账号（`source_type = 'LOCAL'`）；
   - **同步路径**：一体化平台 → `dts-admin` `MdmGatewayResource`（`POST /api/mdm/receive` 或 `pull-requests`）→ 落库并同步 Keycloak `S10` Realm 用户属性（`dept_code`、`personnel_level`）与 `dts-dataservice` 本地只读快照（若启用 F6 则由独立 `dts-mdm` 落库 `mdm_person` 并经 `mdm_change_log` State-Pull 分发）。
3. **核心属性数据字典（精确对齐 `source/dts-mdm/.../0001_mdm_initial_schema.sql`）**

| 字段名 | 中文名 | 数据类型 | 必填 | 约束与值域规则 | 密级 / 脱敏要求 |
|---|---|---|---:|---|---|
| `person_code` | 人员工号（主码） | `VARCHAR(64)` | 是 | 全局唯一，ASCII 规范码，禁止含空格 | `INTERNAL` / `NONE` |
| `account` | 统一登录账号 | `VARCHAR(128)` | 否 | 非空时大小写不敏感唯一，与 Keycloak `username` 对齐 | `INTERNAL` / `NONE` |
| `full_name` | 姓名 | `VARCHAR(128)` | 是 | 与人事档案一致，去除首尾空白 | `INTERNAL` / 非授权视图掩码 |
| `dept_code` | 所属部门编码 | `VARCHAR(64)` | 否 | 强关联 `mdm_organization.dept_code`，驱动行级数据权限 | `INTERNAL` / `NONE` |
| `org_code` | 所属机构编码 | `VARCHAR(64)` | 否 | 上级独立法人/院所编码 | `INTERNAL` / `NONE` |
| `diep_id` | 一体化平台外部 ID | `VARCHAR(128)` | 否 | 上游源系统主键映射 | `INTERNAL` / `NONE` |
| `title` / `grade` | 职务 / 职级 | `VARCHAR(128/64)` | 否 | 对齐人事职务职级字典 | `INTERNAL` / `NONE` |
| `email` / `phone` | 办公邮箱 / 联系电话 | `VARCHAR(128/64)` | 否 | 格式校验，个人电话涉敏 | `INTERNAL` / `MASK_PHONE_MIDDLE_4` |
| `security_level` | 人员密级 | `VARCHAR(32)` | 是 | 对齐 `SecurityLevelCatalog`（默认 `GENERAL`，映射非密/一般/重要/核心） | `SECRET` / 仅安全员可改 |
| `source_type` / `maintenance_owner` | 来源类型 / 维护归口 | `VARCHAR(32)` | 是 | 默认 `LOCAL`，权威同步写 `MDM`，受 `MaintenanceAuthorityGuard` 保护 | `INTERNAL` / `NONE` |
| `mdm_enabled` / `status` | 权威启停 / 账号状态 | `INT` | 是 | `1`=在职启用、`0`=离职禁用；禁用立即联动 Keycloak 吊销会话 | `INTERNAL` / `NONE` |

4. **数据质量校验规则**
   - 唯一性：`person_code` 100% 唯一非空；非空 `account` 忽略大小写 100% 唯一；
   - 引用一致性：在职人员（`status = 1`）的 `dept_code` 必须命中 `mdm_organization` 启用记录；
   - 安全合规性：`security_level` 必须为合法密级枚举；`mdm_enabled = 0` 时 Keycloak 账号必须同步为 `enabled = false`。
5. **分级分类与安全控制要求**
   - 实体整体定级为 `INTERNAL`，其中 `security_level`、`phone`、`email` 为涉敏/涉密属性；仅安全保密员可调整人员密级，对外共享默认掩码个人联系方式且受 `maxLevel` 约束。
6. **平台落地表与接口映射**
   - 落地表：`dts-admin` 人员主数据表与 Keycloak 用户库；独立 `dts-mdm`（可选）：`mdm_person`、`mdm_person_import_detail`、`mdm_change_log`；
   - 平台内部接口：`POST /api/mdm/receive`、`/api/master-data/personnel`、`/api/internal/mdm/v1/persons`；
   - 对外共享接口：`GET /openapi/mdm/v1/users?status=&orgCode=`（Grant：`mdm.users`，附 `X-Data-As-Of`）。

---

### 6.2 实例 2：组织机构主数据（`mdm_organization` / `dept_code` 统一口径）

1. **编码规则与唯一标识**
   - 业务唯一编码：`dept_code`（规范化 ASCII 组织/部门编码，全局大小写不敏感唯一索引 `ux_mdm_organization_dept_code_lower`）；
   - 层级关联键：`parent_dept_code`（本地规范上级部门编码）与 `mdm_parent_code`（一体化平台原始上级码），支撑任意深度树形组织架构；
   - 跨系统红线：全平台禁止以 `dept_name` 中文名称替代 `dept_code` 进行跨表关联或权限校验。
2. **权威来源与同步链路**
   - **唯一权威源**：研究所一体化平台组织机构树同步（兼容 `20251117-01_org_mdm_fields.xml`、`20261117_01_organization_mdm_parent_code.xml`）；
   - **历史统一路径**：存量环境通过 F5 工具 `bin/dts-dept-code-unify.sh`（`audit-all` → `migrate --dry-run` → `migrate` → `complete`）将旧数值 ID 统一收敛至权威 `dept_code`。
3. **核心属性数据字典（精确对齐 `source/dts-mdm/.../0001_mdm_initial_schema.sql`）**

| 字段名 | 中文名 | 数据类型 | 必填 | 约束与值域规则 | 密级 / 脱敏要求 |
|---|---|---|---:|---|---|
| `dept_code` | 规范部门编码（主码） | `VARCHAR(64)` | 是 | 全局大小写不敏感唯一，全仓 `resp_dept_code` 唯一基准 | `INTERNAL` / `NONE` |
| `parent_dept_code` | 上级部门编码 | `VARCHAR(64)` | 否 | 顶级所机构为空；非空须指向有效父节点且禁止成环 | `INTERNAL` / `NONE` |
| `mdm_parent_code` | 权威源上级编码 | `VARCHAR(64)` | 否 | 一体化平台原始树父码留痕 | `INTERNAL` / `NONE` |
| `dept_name` | 部门规范全称 | `VARCHAR(256)` | 是 | 仅作展示标签，禁止作跨表主键 | `INTERNAL` / `NONE` |
| `short_name` | 部门简称 | `VARCHAR(256)` | 否 | 看板紧凑图例展示 | `INTERNAL` / `NONE` |
| `org_code` / `diep_id` | 所属机构码 / 外部 ID | `VARCHAR(64/128)` | 否 | 院所层级与上游主键映射 | `INTERNAL` / `NONE` |
| `mdm_type` | 组织类型 | `VARCHAR(64)` | 是 | 默认 `部门`（含所级、处室、研究室、项目部等） | `INTERNAL` / `NONE` |
| `enabled` | 启用状态 | `BOOLEAN` | 是 | `TRUE`=启用、`FALSE`=撤销/停用（停用不可在回退中误恢） | `INTERNAL` / `NONE` |
| `sort_order` | 同级排序号 | `VARCHAR(64)` | 否 | 部门树与下拉筛选顺序 | `INTERNAL` / `NONE` |
| `data_level` | 组织默认密级标识 | `VARCHAR(64)` | 否 | 对齐机构密级属性 | `INTERNAL` / `NONE` |
| `contact` / `phone` | 部门联系人 / 电话 | `VARCHAR(128/64)` | 否 | 部门接口人信息，电话涉敏 | `INTERNAL` / `MASK_PHONE_MIDDLE_4` |

4. **数据质量校验规则**
   - 唯一性与非空：`LOWER(dept_code)` 唯一且 `dept_name` 非空；
   - 树结构完整性：非根节点 `parent_dept_code` 存在且无循环引用；
   - 跨仓覆盖核查：采购域 `QR_PROC_PLAN_DEPT_CODE_MAPPING`、`QR_PROC_CONTRACT_DEPT_CODE_MAPPING` 及各业务域事实表校验 `resp_dept_code` 均命中有效组织编码。
5. **分级分类与安全控制要求**
   - 组织基础树为 `INTERNAL`，联系人电话掩码处理；组织编码直接作为行级数据权限隔离边界，变更须经系统管理员与安全保密员复核并审计留痕。
6. **平台落地表与接口映射**
   - 落地表：`dts-admin` 组织主数据表；独立 `dts-mdm`（可选）：`mdm_organization`；全数仓所有业务模型公共维度键 `resp_dept_code`；
   - 平台内部接口：`POST /api/mdm/receive`、`/api/admin/dept-code-unification/*`、`/api/internal/mdm/v1/orgs`；
   - 对外共享接口：`GET /openapi/mdm/v1/depts?status=&orgCode=`（Grant：`mdm.depts`）；BI 消费：`ScreenPublishedQueryService` 强制注入 `IN ({{deptCodes}})`。

---

### 6.3 实例 3：项目主数据（`mdm_project` / `MDM_PROJECT`）

1. **编码规则与唯一标识**
   - 业务唯一编码：`project_no`（所内立项型号/科研项目唯一编号，ASCII 规范编码，贯通项目管理域、财务预算域、科研经费域、设备跟踪域与质量不合格品域）；
   - 层次标识：`subtopic`（子课题号）与 `subsystem`（分系统）作为下挂明细维度，不替代顶层 `project_no`。
2. **权威来源与同步链路**
   - **权威来源**：以所内 PLM / 一体化科研立项台账及用友 ERP 项目档案为权威源（`INT-01/02` 真机联调待现场接入），当前工程阶段通过受管 ODS（`ods_project_subject_domain_v2`、`ods_budget_v2`、财务项目经费台账）统一汇聚提取并按 `project_no` 对齐。
3. **核心属性数据字典（对齐 `pjm` `ods/schema.yml` 与 `finance` `fin_ads.yml` 真实业务字段）**

| 字段名 | 中文名 | 数据类型 | 必填 | 约束与值域规则 | 密级 / 脱敏要求 |
|---|---|---|---:|---|---|
| `project_no` | 项目编号（主码） | `VARCHAR(64)` | 是 | 全所科研/型号唯一编号，去空白与零宽字符 | `SECRET` / 涉密项目脱敏代号 |
| `project_model` | 科研事业型号/名称 | `VARCHAR(256)` | 是 | 项目标准名称或型号简称 | `SECRET` / 按密级控制 |
| `project_attribute` | 项目属性/类别 | `VARCHAR(64)` | 否 | 如预研、型号研制、基础科研、技改等 | `INTERNAL` / `NONE` |
| `channel` | 经费渠道 | `VARCHAR(64)` | 否 | 对齐财务科研经费渠道标准 | `INTERNAL` / `NONE` |
| `is_major_project` | 是否重大项目 | `BOOLEAN` | 是 | `TRUE`/`FALSE`，驱动重点看板高亮 | `INTERNAL` / `NONE` |
| `resp_dept_code` | 主责研究室/部门编码 | `VARCHAR(64)` | 是 | 强关联 `mdm_organization.dept_code`（对齐原 `research_lab`/`dept` 映射） | `INTERNAL` / `NONE` |
| `project_manager_code` | 项目经理工号 | `VARCHAR(64)` | 否 | 关联 `mdm_person.person_code`（对应 `project_manager`） | `INTERNAL` / `NONE` |
| `institute_leader_code` | 分管所领导工号 | `VARCHAR(64)` | 否 | 关联 `mdm_person.person_code`（对应 `institute_leader`） | `INTERNAL` / `NONE` |
| `client_unit` | 甲方/委托单位 | `VARCHAR(256)` | 否 | 外部委托单位标准全称 | `SECRET` / 按密级控制 |
| `cycle_start_date` / `cycle_end_date` | 研制开始/结束日期 | `DATE` | 否 | 合法日期，`cycle_end_date >= cycle_start_date`，驱动序时进度计算 | `INTERNAL` / `NONE` |
| `project_phase_code` | 项目生命周期阶段码 | `VARCHAR(32)` | 是 | ASCII 稳定枚举：`NOT_STARTED` / `ACTIVE` / `CLOSED_THIS_YEAR` / `CLOSED_PRIOR_YEAR` / `UNKNOWN` | `INTERNAL` / `NONE` |
| `classification` | 项目数据密级 | `VARCHAR(32)` | 是 | `PUBLIC` / `INTERNAL` / `SECRET` / `CONFIDENTIAL` | `SECRET` / 密级基准列 |

4. **数据质量校验规则**
   - 唯一性与非空：`project_no` 唯一非空；`project_phase_code` 严格命中 5 个标准 ASCII 阶段码（见 `fin_ads.yml` `accepted_values`）；
   - 时间逻辑：`cycle_end_date` 不早于 `cycle_start_date`；
   - 跨主题一致性：PJM 进度/预算/质量/风险/技术状态 5 类台账及财务预算/科研经费表的 `project_no` 一致关联，`resp_dept_code` 命中组织主数据。
5. **分级分类与安全控制要求**
   - 型号类与军工科研项目涉及高敏背景信息，默认标定 `SECRET`（视具体项目定密可升至 `CONFIDENTIAL`）；低密级人员通过 `DatasetRowColumnPolicyEvaluator` 自动过滤不可见项目行，非主责研究室仅看获授权项目。
6. **平台落地表与接口映射**
   - 现行落地数仓实体：`ods_project_subject_domain_v2`、`ods_budget_v2`、`biz_dwd_project_node_v2`、`biz_dwd_project_follow_up_v2`、`biz_dws_budget_by_project`、`biz_ads_budget_project_progress`、`biz_ads_research_fund_status`；
   - 开放消费接口：经 `dts-dataservice` 发布受控数据 API（`POST /openapi/data/v1/mdm_project`，受 `maxLevel` 与部门授权管控）；独立项目主数据在线实时同步待 PLM/ERP 联调（`INT-01/02`）落地。

---

### 6.4 实例 4：供应商主数据（`mdm_supplier` / `MDM_SUPPLIER`）

1. **编码规则与唯一标识**
   - 业务唯一编码：`supplier_code`（优先采用 18 位国家统一社会信用代码；历史内部供方采用院所唯一合格供方编号，ASCII 规范码，对应标准 `DE_PROC_SUPPLIER_CODE`）；
   - 名称去噪规范：`supplier_name` 自动去除首尾空白、零宽字符与全角括号差异，确保与营业执照及合格供方名录一致。
2. **权威来源与同步链路**
   - **权威来源**：用友 ERP 合格供方档案（`INT-01` 联调接入）为主源，采购域受控履约台账与质量域供方不合格品记录为补充核对源；
   - **汇聚链路**：`ods_proc_supplier_perf` / `ods_proc_contract_progress` / `ods_material_info_v2` / `ods_quality_nonconforming` → STG 清洗归一 → `dwd_proc_supplier_fulfillment_detail`。
3. **核心属性数据字典（精确对齐 `STD_PACK_PROCUREMENT_V225` 与采购域 dbt 契约）**

| 字段名 | 中文名 | 数据类型 | 必填 | 约束与值域规则 | 密级 / 脱敏要求 |
|---|---|---|---:|---|---|
| `supplier_code` | 供应商统一编码（主码） | `VARCHAR(64)` | 是 | 统一社会信用代码或院所合格供方唯一码（`DE_PROC_SUPPLIER_CODE`） | `INTERNAL` / `NONE` |
| `supplier_name` | 供应商规范名称 | `VARCHAR(256)` | 是 | 与营业执照/合格供方名录一致（`DE_PROC_SUPPLIER_NAME`） | `INTERNAL` / `NONE` |
| `supplier_contact_phone` | 供应商联系人及电话 | `VARCHAR(64)` | 否 | 个人联系信息（`DE_PROC_SUPPLIER_CONTACT`） | `INTERNAL` / **`MASK_PHONE_MIDDLE_4`（涉敏掩码）** |
| `resp_dept_code` | 归口责任部门编码 | `VARCHAR(64)` | 是 | 对齐 `mdm_organization.dept_code`（`DE_PROC_DEPT_CODE`） | `INTERNAL` / `NONE` |
| `supplier_grade_code` | 履约评价等级编码 | `VARCHAR(32)` | 是 | 命中 `DICT_PROC_SUPPLIER_GRADE`：`SG-A` / `SG-B` / `SG-C` / `SG-D` / `SG-BLACKLIST` | `INTERNAL` / `NONE` |
| `supplier_risk_code` | 履约风险等级编码 | `VARCHAR(32)` | 是 | 命中 `DICT_PROC_SUPPLIER_RISK`：`SR-NORMAL` / `SR-WATCH` / `SR-WARN` / `SR-SUSPEND` | `INTERNAL` / `NONE` |
| `composite_score` | 最新综合履约评分 | `NUMERIC(5,2)` | 是 | 百分制严格位于 `[0, 100]`（`DE_PROC_SUPPLIER_SCORE`） | `INTERNAL` / `NONE` |
| `on_time_delivery_orders` / `total_delivery_orders` | 按期交货 / 应交货订单数 | `BIGINT` | 是 | 非负整数，且 `on_time <= total`（分子分母留存） | `INTERNAL` / `NONE` |
| `quality_pass_batches` / `total_inspected_batches` | 合格批次 / 送检总批次 | `BIGINT` | 是 | 非负整数，且 `pass <= inspected`（分子分母留存） | `INTERNAL` / `NONE` |
| `classification` | 资产密级 | `VARCHAR(32)` | 是 | 默认 `INTERNAL`（涉军品配套目录可升 `SECRET`） | `INTERNAL` / `NONE` |

4. **数据质量校验规则（精确映射 `QR_PACK_PROCUREMENT_V225` 4 条规则）**
   - `QR_PROC_SUPPLIER_PK_COMPLETENESS`：主键与核心字段完整性、唯一性校验；
   - `QR_PROC_SUPPLIER_SCORE_BOUNDS`：综合评分严格位于 `[0, 100]` 且等级码/风险码命中标准字典；
   - `QR_PROC_SUPPLIER_DELIVERY_RATE_INTEGRITY`：交货准时率与来料合格率分子不超过分母且 DWD↔ADS 汇总零误差对账；
   - `QR_PROC_SUPPLIER_CONTACT_SENSITIVE_GUARD`：核查涉敏联系方式已掩码脱敏且未透传至汇总消费层。
5. **分级分类与安全控制要求**
   - 主体标定 `INTERNAL`，联系人电话字段 `supplier_contact_phone` 标为涉敏（`sensitive = true`），对外开放接口与非授权分析角色强制执行 `MASK_PHONE_MIDDLE_4` 掩码，DWS/ADS 汇总层物理裁剪不输出明文电话。
6. **平台落地表与接口映射**
   - 落地表：`ods_proc_supplier_perf` → `stg_proc_supplier_perf` → `dwd_proc_supplier_fulfillment_detail` → `dws_proc_supplier_eval_summary` → `ads_proc_supplier_perf_kpi`；
   - 大屏与标准联动：`screen-proc-supplier-performance.json`、标准包 `STD_PACK_PROCUREMENT_V225`、对外可按 `POST /openapi/data/v1/{code}` 发布受控供方目录服务。

---

### 6.5 实例 5：合同主数据（`mdm_contract` / `MDM_CONTRACT`）

1. **编码规则与唯一标识**
   - 双键全周期跟踪规则（解决“待签阶段尚无正式合同号”痛点）：
     - `contract_req_code`：合同申请/立项跟踪单号，全周期唯一必填（`DE_PROC_CONTRACT_REQ_CODE`）；
     - `contract_no`：正式合同编号，采用院所统一合同编码规则，当签订阶段 `signing_stage_code IN ('SS-SIGNED', 'SS-ARCHIVED')` 时**条件强制必填**（`DE_PROC_CONTRACT_NO`）。
2. **权威来源与同步链路**
   - **权威来源**：用友 ERP 合同管理模块（`INT-01`）与科研采购合同台账（`research-contract`）、采购合同签订进度台账（`procurement`）及财务合同辅助余额台账（`finance`）多源协同对齐；
   - **汇聚链路**：`ods_proc_contract_progress` + `ods_finance_research_contract` → `dwd_proc_contract_signing_detail` / `biz_dwd_research_contract` → `dws_proc_contract_progress_by_dept` / `biz_dws_research_contract_by_unit` / `biz_dws_contract_balance_by_dept` → `ads_proc_contract_signing_kpi`。
3. **核心属性数据字典（精确对齐 `STD_PACK_PROCUREMENT_V225` 与 `fin_research_contract.yml`）**

| 字段名 | 中文名 | 数据类型 | 必填 | 约束与值域规则 | 密级 / 脱敏要求 |
|---|---|---|---:|---|---|
| `contract_req_code` | 合同申请/跟踪单号（主码） | `VARCHAR(64)` | 是 | 覆盖待签至归档全周期唯一键（`DE_PROC_CONTRACT_REQ_CODE`） | `INTERNAL` / `NONE` |
| `contract_no` | 正式合同编号 | `VARCHAR(64)` | 条件必填 | `signing_stage_code IN ('SS-SIGNED','SS-ARCHIVED')` 时必填唯一（`DE_PROC_CONTRACT_NO`） | `INTERNAL` / `NONE` |
| `contract_name` | 合同名称 | `VARCHAR(256)` | 是 | 与签署正本一致 | `SECRET` / 按密级控制 |
| `contract_type_code` | 合同类型编码 | `VARCHAR(32)` | 是 | 命中 `DICT_PROC_CONTRACT_TYPE`：`CT-PURCHASE` / `CT-OUTSOURCE` / `CT-TECH_SERVICE` / `CT-FRAMEWORK` / `CT-OTHER` | `INTERNAL` / `NONE` |
| `signing_stage_code` | 合同签订阶段编码 | `VARCHAR(32)` | 是 | 命中 `DICT_PROC_SIGNING_STAGE`：`SS-INIT` / `SS-REVIEW` / `SS-APPROVING` / `SS-SIGNED` / `SS-ARCHIVED` / `SS-TERMINATED` | `INTERNAL` / `NONE` |
| `plan_code` / `project_no` | 关联采购计划号 / 项目号 | `VARCHAR(64)` | 否 | 关联采购计划与 `mdm_project.project_no` | `INTERNAL` / `NONE` |
| `supplier_code` | 相对方/供应商编码 | `VARCHAR(64)` | 否 | 关联 `mdm_supplier.supplier_code`（科研合同对应 `research_party`） | `INTERNAL` / `NONE` |
| `resp_dept_code` | 责任部门编码 | `VARCHAR(64)` | 是 | 强关联 `mdm_organization.dept_code`（`DE_PROC_DEPT_CODE`） | `INTERNAL` / `NONE` |
| `signed_amount_wan` | 合同签订金额（万元） | `NUMERIC(18,4)` | 是 | 非负数值，保留 4 位小数，未签阶段记 `0`（`DE_PROC_CONTRACT_SIGNED_AMT`） | **`SECRET` / 角色聚合脱敏** |
| `paid_amount_wan` | 累计付款金额（万元） | `NUMERIC(18,4)` | 是 | 非负数值，正常不应超出签约额（`DE_PROC_CONTRACT_PAID_AMT`） | **`SECRET` / 角色聚合脱敏** |
| `prepaid_amount` / `payable_amount` | 预付账款 / 应付账款（万元） | `NUMERIC(18,4)` | 否 | 对齐财务科研采购合同与辅助余额三本账口径 | **`SECRET` / 角色聚合脱敏** |
| `target_sign_date` / `actual_sign_date` | 目标签订日 / 实际签订日 | `DATE` | 否 | 驱动合同按期签订率与超期未签告警计算 | `INTERNAL` / `NONE` |

4. **数据质量校验规则（精确映射 `QR_PACK_PROCUREMENT_V225` 5 条规则）**
   - `QR_PROC_CONTRACT_PK_UNIQUE`：合同跟踪主键唯一与核心字段必填校验；
   - `QR_PROC_CONTRACT_STAGE_CONSISTENCY`：签订阶段与正式合同号/执行状态条件一致性校验（已签/归档必有 `contract_no`）；
   - `QR_PROC_CONTRACT_AMOUNT_RECONCILE`：签约额/付款额非负及 DWD↔ADS 份数与金额零误差对账；
   - `QR_PROC_CONTRACT_PAID_EXCEEDS_SIGNED_WARN`：累计付款超出签约金额异常预警；
   - `QR_PROC_CONTRACT_DEPT_CODE_MAPPING`：责任部门编码命中 MDM 组织主数据校验。
5. **分级分类与安全控制要求**
   - 合同金额列（`signed_amount_wan`、`paid_amount_wan`、`prepaid_amount`、`payable_amount`）统一标定为 **`SECRET`（涉密/高敏）**，配置 `ROLE_BASED_AGGREGATION` 脱敏策略；非授权部门与低密级账号严禁查阅他部门明细合同金额，OpenAPI 对外调用严格受 `maxLevel` 与行级部门权限双重截断。
6. **平台落地表与接口映射**
   - 落地表：采购域 `ods_proc_contract_progress` → `dwd_proc_contract_signing_detail` → `dws_proc_contract_progress_by_dept` → `ads_proc_contract_signing_kpi`；财务/科研合同域 `ods_finance_research_contract` → `biz_dwd_research_contract` → `biz_dws_research_contract_by_unit`、`biz_dws_contract_balance_by_dept`；
   - 驾驶舱与共享接口：`screen-proc-contract-progress.json`、`s10-fin-research-contract.json`、`s10-fin-contract-balance.json`；对外通过 `dts-dataservice` 受控数据 API 共享并全程留存六要素审计日志。

---

## 7. 数据标准体系与主数据实例评审签收栏（阶段 4 待签）

| 评审项 | 评审要点 | 评审结论（通过/修改后通过） | 甲方评审人签字与日期 |
|---|---|---|---|
| 主数据与元数据标准规范 | 编码规则、统一 `dept_code`、7 类元模型与 dbt 元数据契约确认 | 待评审（`PENDING`） | __________________ |
| 四大指标标准（采购/供应商/财务/项目） | 计算公式、分子分母列、统计周期与跨部门重算口径确认 | 待评审（`PENDING`） | __________________ |
| 分层数仓与 dbt 离线包开发规范 | 命名、主键、ODS 技术列、零漂移构建与校验要求确认 | 待评审（`PENDING`） | __________________ |
| 5 个主数据实例（人员/组织/项目/供应商/合同） | 权威源、核心字典、质量规则、密级脱敏与平台映射确认 | 待评审（`PENDING`） | __________________ |
