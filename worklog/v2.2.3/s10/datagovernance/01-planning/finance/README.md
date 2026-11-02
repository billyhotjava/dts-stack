# 财务

2026-10-25 按 Jira S10DC-195/196/197/198 重构，只保留这四张大屏需要的模型和数据；自有资金等其他财务大屏不再提供。

| Jira | 大屏 | ODS 表 | 测试数据 |
|---|---|---|---|
| S10DC-195 | 预算执行看板 | `ods_finance_budget`（新） | 29 行，万元 |
| S10DC-196 | 科研项目经费大屏 | `ods_finance_research_fund`（新） | 14 行，万元 |
| S10DC-197 | 辅助余额表_个人维度 | `ods_finance_aux_balance_personal`（结构不变） | 17 行，元 |
| S10DC-198 | 辅助余额表_合同维度 | `ods_finance_contract_balance`（新，含合同状态） | 18 行，元 |

- [models](../../03-modeling/finance/README.md)：一体化包 [finance-dbt-model-20261026-integrated.zip](../../06-delivery/packages/finance/finance-dbt-model-20261026-integrated.zip)，21 个 dbt 模型（17 个业务模型）加 4 张 ODS 结构模型。源码在 [models/dbt_model/](../../../_tools/datagovernance/legacy-inputs/finance/models/dbt_model/README.md)，口径见那里的 README。
- [testdata](../../02-ingestion/finance/README.md)：4 份 Excel 共 78 行，以及对应 CSV。
- [screens](../../05-applications/finance/README.md)：4 张大屏 JSON，加生成脚本、SQL 校验和预览图。

**ODS 表名为什么变了**：预算、科研经费、合同这三张表的列和旧表不同。如果沿用旧表名，现场已有的旧表会让构建报 `MODEL_SCHEMA_STRUCTURE_MISMATCH`，所以换成新表名，与旧表互不影响。个人维度结构没变，保留原表名。旧表 `ods_finance_own_fund`、`ods_finance_project_fund`、`ods_finance_aux_balance` 由迁移流程处理，不在本包内删除。

**研制周期**：现在的 Excel 只有“研制周期”一列。ODS 预留了“研制开始”“研制结束”两列，以后 Excel 改成两列时只需在接入映射里补上，模型不用改。

财务项目号与 PJM 样例不同，不能据此宣称跨域项目关联已验证。
