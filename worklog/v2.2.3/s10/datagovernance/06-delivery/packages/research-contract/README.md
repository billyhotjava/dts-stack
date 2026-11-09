# 科研采购合同执行情况 · 独立交付

本次使用 [research-contract-dbt-model-20261109-standalone.zip](research-contract-dbt-model-20261109-standalone.zip)。这是专用独立项目，不包含旧财务四张大屏的模型；财务综合包等待后续需求及 platform 优化后再统一构建。

## 文件

- `research-contract-dbt-model-20261109-standalone.zip`：逆向建模导入包，4 个 SQL 模型、3 个可选模型、0 个外部来源；附同名 `.sha256`。
- `ods_finance_research_contract.xlsx`：14 行验收样例，真实使用时按实际业务数据替换内容。
- `s10-fin-research-contract.json`：下午修正版大屏，与 `05-applications/finance/current/` 原文件逐字一致。
- `research-contract-build-evidence.json`：源码、镜像、输入文件哈希及独立业务对账结果。
- `platform-1107-offline-check.json`：1107 platform 原生离线检查结果。
- `screen-sql-results.json`：大屏 SQL 在隔离样例数据上的结果。

## 模型与操作

独立 dbt 项目 `research_contract_analytics`。导入独立建设方案时选择：

1. `ods_finance_research_contract`（来源）
2. `biz_dwd_research_contract`（明细）
3. `biz_dws_research_contract_by_unit`（汇总）

`stg_fin__research_contract` 为技术节点，随依赖携带。业务归属可沿用财务数据域及科研采购合同业务过程，ZIP 不携带客户规划记录 ID。

先创建本包的新 ODS，绑定并接入新合同工作簿，确认数据就绪，再加工本包并导入大屏。无需执行 `finance-06patch-expand.sql`，无需更新 platform，也无需接管或重算旧四张财务屏。不要将旧财务综合 ZIP 一起导入。

如果先前试导入综合包已留下这三个同名草稿，请核对其所属方案和目标，避免同时构建两套同名表；不删除已有业务数据。本独立包保持下午大屏的表名，后续综合包需明确复用关系。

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

所有金额均为万元；同一年度同一合同重复接入时取最新记录。大屏年度未选时取最新年度。加工时间使用上海时区的普通 timestamp，已通过 1107 导入规则检查。

## 验证状态

4 项独立范围单元测试通过；文件接入 DDL 由仓库 `FileOdsContractTest` 从已提交源码导出；隔离 dbt 构建及 14 项数据测试通过。基线、重复接入更正、空数据、恢复样例后的独立业务检查均通过。大屏 11 条 SQL、55 次筛选组合执行成功。1107 platform 原生检查 3 个可选模型，0 错误、0 警告；运行时认证信息提示保留在检查报告中。

当前仅完成开发目录交付与隔离验证，没有导入运行平台、修改现场数据库、部署镜像或完成真实页面验收。部署环境保持 1107。
