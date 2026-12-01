# S4：图形加工补齐与脚本真实执行

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S4`）
- **编码波次**：**Wave 1（T01 排序快赢）+ Wave 2（T02 拆分 + T03 脚本真实执行）**
- **状态**：DRAFT
- **涉及协议条款**：`2.3.2.2-6`（PDF p.6，GAP-12）

## 场景与极简原则（原则二）

- `ModelTransformPipeline` 已支持 10 类算子；本 Story 仅补齐剩余 3 项真实代码缺口（`SORT`、`SPLIT`、脚本真实执行），**保持现有单 `TARGET` 模型与 dbt 编译契约零破坏**，不引入重型 Spark/分布式计算集群。

## 本期编码 Task

| Task | 原事项 / Jira | 波次 | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-图形加工补齐独立SORT排序组件.md) | `PG-026` / [S10DC-272](https://jira.yuzhicloud.com/browse/S10DC-272) | Wave 1 | `2.3.2.2-6` (p.6) | 管道补齐独立 `SORT` 排序节点、SQL 渲染与前端最简配置 | DRAFT |
| [T02](T02-图形加工补齐SPLIT拆分组件.md) | `PG-022` / [S10DC-268](https://jira.yuzhicloud.com/browse/S10DC-268) | Wave 2 | `2.3.2.2-6` (p.6) | 补齐字段拆列与条件分支拆分节点（保持单 `TARGET` 零破坏，待确认 **D-03**） | DRAFT |
| [T03](T03-脚本开发替换模拟执行为受控真实执行.md) | `PG-028` / [S10DC-274](https://jira.yuzhicloud.com/browse/S10DC-274) | Wave 2 | `2.3.2.2-6` (p.6) | 彻底替换模拟代码，SQL 走 `PgStatementExecutor`，Python/Shell 走受控实跑（待确认 **D-05**） | DRAFT |

## 保留追溯的已推进待端到端验收项

`PG-016～021`、`PG-023～025`、`PG-027`、`PG-030`、`PG-078`、`PG-104`、`PG-120`、`PG-122`。
