# S6：敏感识别、批量脱敏与定时/增量备份

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S6`）
- **编码波次**：**Wave 2（Day 5–10） / Wave R2-1 & Wave R2-2**
- **状态**：`STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码/本机测试/文档已完成；阶段 2–4 远程构建、部署与现场验收 PENDING）`
- **涉及协议条款**：`2.3.2.5-1`（PDF p.7，GAP-38）、`2.3.2.5-2`（PDF p.7，GAP-15）、`2.3.2.5-3`（PDF p.8，GAP-16）

## 场景与现状消化

- **P0 账号口令与防爆破已前置至 `S0/T04`**（`PG-061/062`）。
- **本 Story 补齐 4 项安全与备份真实功能缺口**：
  1. 敏感数据识别规则库、数据值自动抽样扫描与敏感监控查询（`PG-039`）；
  2. 脱敏规则预览与批量脱敏任务定义、执行及结果查询（`PG-040`）；
  3. 备份计划与定时自动执行联动回调（`PG-041`）；
  4. 基于 PostgreSQL 17.6 原生能力的增量备份与恢复演练（`PG-042`）。

## 本期编码 Task（5 Tasks）

| Task | 原事项 / Jira | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|
| [T01](T01-敏感识别规则库自动扫描与监控查询.md) | `PG-039` / [S10DC-285](https://jira.yuzhicloud.com/browse/S10DC-285) | `2.3.2.5-2` (p.7) | 敏感正则/字典规则库、跨源真实抽样扫描（含显式抽样状态与失败透出）与敏感监控台账 | IN_PROGRESS（P1 二轮复核复开 · GAP-15） |
| [T02](T02-批量脱敏任务定义执行与结果查询.md) | `PG-040` / [S10DC-286](https://jira.yuzhicloud.com/browse/S10DC-286) | `2.3.2.5-2` (p.7) | 批量静态脱敏作业，补齐目标表独立写权限/归属校验与 `APPEND` 精确增量行数统计 | IN_PROGRESS（P1 二轮复核复开 · GAP-15） |
| [T03](T03-备份计划定时自动执行联动与界面.md) | `PG-041` / [S10DC-287](https://jira.yuzhicloud.com/browse/S10DC-287) | `2.3.2.5-3` (p.8) | 联动 Airflow 定时调度 `bin/dts-backup` 回调记录产物，并新增安全页「备份与恢复」Tab | STAGE1_DONE（待阶段2-4正式验证） |
| [T04](T04-基于PG17补齐增量备份与恢复演练.md) | `PG-042` / [S10DC-288](https://jira.yuzhicloud.com/browse/S10DC-288) | `2.3.2.5-3` (p.8) | 补齐无时间戳表 `FULL_FALLBACK`/删记录追踪、隔离 schema 回放、`app-data.tar.gz` 与 `bin/dts-backup --restore` 整栈演练 | IN_PROGRESS（P1 二轮复核复开 · GAP-16） |
| [T05](T05-全通道数据访问行列权限与脱敏策略统一收口.md) | `PG-038` / [S10DC-284](https://jira.yuzhicloud.com/browse/S10DC-284) | `2.3.2.5-1` (p.7) | 新增无状态 `DatasetRowColumnPolicyEvaluator`，统一收口 SQL/Explore/Workbench/预览/数据服务 API/BI 全通道行列权限与脱敏策略 | TODO（P1 · Wave R2-2 · GAP-38） |

## 保留追溯项

`PG-043` (`S10DC-289` 全范围备份恢复演练验收，随 `T03–T04` 闭环)、`PG-061/062`（归 `S0/T04`）、`PG-066` (`S10DC-312` PKI/USBKey 真机联调，归 `S12/T02`)。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

对照 `protocol-gap-review-20261202.xlsx` 与源码基线 `v2.2.5 @ 4f6238c41`，本 Story 由 4 Task 扩充为 **5 Task**，严格遵循 **State-Pull 零耦合、极简实现、Feature 统一测试**三大原则：
- **已完成（待阶段 2–4 正式验证）**：`T03` 定时备份计划联动与前端「备份与恢复」Tab。
- **P1 复开**：
  - `T01`（GAP-15）：修复 `SensitiveScanService` 忽略 `dataset.getSourceId()` 与异常静默降级，支持按 `InfraDataSourceRepository` + `JdbcSqlExecutor` 只读抽样并透出 `SampleResult`；
  - `T02`（GAP-15）：修复 `BatchMaskingJobService` 缺失已存在目标表写权限/归属校验及 `APPEND` 模式 `rowsProcessed` 虚高问题；
  - `T04`（GAP-16）：修复 JDBC 快照跳过无时间戳表/无法感知 `DELETE`/缺少真实回放，以及 `bin/dts-backup` 缺失应用运行数据归档与 `--restore` 恢复演练闭环。
- **P1 新增（Wave R2-2）**：`T05`（GAP-38 / `PG-038`），以单一无状态 `DatasetRowColumnPolicyEvaluator` 统一收口全平台各数据访问与导出通道的行列权限与脱敏策略。
