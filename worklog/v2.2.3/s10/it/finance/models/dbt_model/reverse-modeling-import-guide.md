# Finance dbt 模型逆向导入操作手册

本手册用于把财务一体化包 `finance-dbt-model-<日期>-integrated.zip` 导入 DTS 数据建模模块。包内含 4 张 ODS 结构模型和完整 dbt 依赖链，DWD、DWS、ADS 的 17 个节点投影为业务模型，4 个 STG 节点只作为技术依赖展示。

## Step 1：确认数仓规划

进入“数据建模 → 数仓规划”，确认或创建以下对象：

| 对象 | 编码 | 名称 | 上级/归属 |
|------|------|------|-----------|
| 业务分类 | `S10_PRJ` | 研究所业务 | 顶层规划参数 |
| 数据域 | `FINANCE` | 财务管理域 | 研究所业务 |
| 业务过程 | `budget-execution` | 预算执行核算 | 财务管理域 |
| 业务过程 | `project-fund-accounting` | 项目经费核算 | 财务管理域 |
| 业务过程 | `contract-aux-accounting` | 合同辅助核算 | 财务管理域 |
| 业务过程 | `personal-aux-accounting` | 个人辅助核算 | 财务管理域 |

检查“财务管理域”已绑定当前建模方案，状态为“已确认/可用”。不要按 ERP、财务系统等物理来源重复创建数据域；源系统在后续来源映射中选择。

## Step 2：取得导入 ZIP

使用 `worklog/v2.2.3/s10/it/finance/models/` 下由正式构建入口生成的一体化包（`../../build_other_domain_packages.py --domain finance`），连同同名 `.sha256` 一起拷贝，导入前核对校验和。

不要上传 `finance-dbt-model-reverse-import.zip`：它是一体化构建的输入，只有源码、没有 dbt 编译结果。STG 使用了平台宏 `nullif_placeholder`、`parse_numeric_safe`，DWD 使用了研制周期解析宏，平台在只有源码时无法静态验证宏展开后的依赖，会把全部模型标为“宏依赖无法验证”并阻断。一体化包带有真实 dbt parse 生成的 manifest，不受此限制。

## Step 3：上传并检查包结构

1. 进入“数据建模 → 维度建模 → 逆向建模”。
2. 上传一体化包。
3. 等待“包结构检查”完成。
4. 核对预期结果：

| 检查项 | 预期值 |
|--------|--------|
| 项目名 | `finance_analytics` |
| 导入投影 | `IMPORTABLE` |
| 可导入模型 | 21（17 个业务模型 + 4 张 ODS 结构） |
| 技术节点 | 4 个 STG，另有宏 |
| 结构阻断 | 0 |

若出现“宏依赖无法验证”“动态依赖”或“字段无法验证”，先确认上传的是一体化包而不是源码 zip；不要绕过阻断。

## Step 4：完成上下文映射

1. 将包内数据域 `FINANCE` 映射为“财务管理域”。
2. 包内没有外部 source。4 张 ODS 结构模型在首次构建时建空表，重复构建只核对结构：

| ODS 模型 | 业务含义 |
|------------|----------|
| `ods_finance_budget` | 项目预算执行（S10DC-195） |
| `ods_finance_research_fund` | 科研项目经费（S10DC-196） |
| `ods_finance_contract_balance` | 合同辅助余额（S10DC-198） |
| `ods_finance_aux_balance_personal` | 个人辅助余额（S10DC-197） |

3. 构建 ODS 后，按 [测试数据说明](../../testdata/README.md) 的中文表头映射接入 Excel，再构建下游模型。

## Step 5：设置模型类型、层次与业务过程

### 5.1 维度与映射表

以下 6 个模型选择“维度模型”，数仓层次选择 `DWD`，无需绑定业务过程：

| 模型 | 建议业务主键/粒度 |
|------|-------------------|
| `dim_research_project_phase` | `project_phase_id`（稳定码 `code`） |
| `dim_contract_balance_type` | `balance_type_id`（稳定码 `code`） |
| `dim_balance_direction` | `balance_direction_id`（稳定码 `code`） |
| `dim_personal_subject_category` | `subject_category_id`（稳定码 `code`） |
| `dim_personal_attention_level` | `attention_level_id`（稳定码 `code`） |
| `dim_personal_subject_code_prefix` | `prefix` |

### 5.2 DWD 明细事实表

以下 4 个模型选择“事实模型”，层次选择 `DWD`：

| 模型 | 业务过程 | 明细粒度/业务主键 |
|------|----------|-------------------|
| `biz_dwd_budget` | 预算执行核算 | 项目 × 预算明细；`budget_row_id` |
| `biz_dwd_research_fund` | 项目经费核算 | 科研事业型号；`research_fund_id` |
| `biz_dwd_contract_balance` | 合同辅助核算 | 科目 × 部门 × 合同；`contract_balance_id` |
| `biz_dwd_aux_balance_personal` | 个人辅助核算 | 科目 × 部门 × 职工；`personal_balance_id` |

### 5.3 DWS 汇总表

以下 5 个模型选择“汇总模型”，层次选择 `DWS`，沿用对应业务过程：

| 模型 | 业务过程 | 汇总粒度 |
|------|----------|----------|
| `biz_dws_budget_by_project` | 预算执行核算 | 项目号 |
| `biz_dws_budget_by_dept` | 预算执行核算 | 科室 |
| `biz_dws_research_fund_by_channel` | 项目经费核算 | 经费渠道 |
| `biz_dws_contract_balance_by_dept` | 合同辅助核算 | 部门 |
| `biz_dws_aux_balance_personal_by_dept` | 个人辅助核算 | 职工部门 |

### 5.4 ADS 应用表

以下 2 个模型选择“应用模型”，层次选择 `ADS`（视图，按查询当天计算序时进度和项目阶段）：

- `biz_ads_budget_project_progress`
- `biz_ads_research_fund_status`

ADS 除对应业务过程外，还应选择实际消费方的数据集市和主题域。当前包不预设环境相关的数据集市/主题域；未确认前不要执行最终应用。

## Step 6：预览并应用

1. 点击“生成预览”，逐项检查模型类型、分层、中文名称、业务主键、数据域、业务过程及来源映射。
2. 确认“阻断项”为 0，且没有自动匹配错误。
3. 记录预览批次和映射选择，经建模负责人确认后再点击“应用”。
4. 应用完成后在模型列表核对 17 个新模型及依赖关系，并抽查四条链路：

```text
STG → DWD 事实/维度 → DWS → ADS
```

本项目的自动化验证只覆盖 ZIP 结构、静态投影与 dbt 运行正确性；正式环境“应用”必须使用该环境的真实来源、数据集市和主题域完成验收。
