# 科研采购合同执行情况 · 独立交付

当前交付为 [research-contract-dbt-model-20261113-r3-integrated.zip](research-contract-dbt-model-20261113-r3-integrated.zip)。2026-11-23 从 `56b5a815c` 构建。独立项目服务科研采购合同执行情况报表，包含 4 个 SQL 模型和 3 个可选模型，0 个外部来源。

## 当前文件

- [科研采购合同独立模型包](research-contract-dbt-model-20261113-r3-integrated.zip)
- [模型包 SHA256](research-contract-dbt-model-20261113-r3-integrated.zip.sha256)
- [ARM64 构建记录](research-contract-integrated-build-evidence-20261113-r3.json)
- [当前平台离线检查](research-contract-platform-offline-check-20261113-r3.json)
- [存量 ODS 迁移与回退](../finance/MIGRATE-FINANCE-ODS-TEXT.md)
- [ods_finance_research_contract.xlsx](ods_finance_research_contract.xlsx) 是 14 行验收样例。
- [s10-fin-research-contract.json](s10-fin-research-contract.json) 与财务报表目录中相应配置一致。

## 模型与操作

独立 dbt 项目 `research_contract_analytics`。导入独立建设方案时选择：

1. `ods_finance_research_contract`（来源）
2. `biz_dwd_research_contract`（明细）
3. `biz_dws_research_contract_by_unit`（汇总）

`stg_fin__research_contract` 为技术节点，随依赖携带。业务归属可沿用财务数据域及科研采购合同业务过程，ZIP 不携带客户规划记录 ID。

空环境先导入模型包并创建 ODS。已有环境先检查存量表和依赖，按迁移说明扩容原始业务字段，再接入工作簿并加工下游模型。

财务主包和独立包共用 `ods_finance_research_contract`。如果已经导入财务主包，请核对模型所属方案及目标表，在同一数仓选择一套维护入口。

## Excel 字段对应

| Excel 表头 | ODS 字段 |
|---|---|
| 年份 | contract_year |
| 合同编号 | contract_no |
| 合同名称 | contract_name |
| 研究方 | research_party |
| 合同经费(万元) | contract_amount |
| 人工成本 | labor_cost |
| 预付账款 | prepaid_amount |
| 应付款 | payable_amount |
| 责任人 | resp_person |
| 责任单位 | resp_unit |

所有金额均为万元；同一年度同一合同重复接入时取最新记录。大屏年度未选时取最新年度。加工时间使用上海时区的普通 timestamp。

## 当前包验证

在隔离 PostgreSQL 17.6 中构建两轮，每轮 14 项数据测试通过，重复载入同一批样例后的非 ODS 模型结果一致。1107 SQL 校验通过，当前平台离线导入检查覆盖 3 个可选模型，0 错误、0 告警。现场导入、迁移和页面验收待执行。

## 历史验证记录

早期独立包 [research-contract-dbt-model-20261109-standalone.zip](research-contract-dbt-model-20261109-standalone.zip) 的验证依据见[构建记录](research-contract-build-evidence.json)、[1107 离线核对](platform-1107-offline-check.json)与[大屏 SQL 核对](screen-sql-results.json)。

4 项独立范围单元测试通过；文件接入 DDL 由仓库 `FileOdsContractTest` 从已提交源码导出；隔离 dbt 构建及 14 项数据测试通过。基线、重复接入更正、空数据、恢复样例后的独立业务检查均通过。大屏 11 条 SQL、55 次筛选组合执行成功。1107 platform 原生检查 3 个可选模型，0 错误、0 警告；运行时认证信息提示保留在检查报告中。
