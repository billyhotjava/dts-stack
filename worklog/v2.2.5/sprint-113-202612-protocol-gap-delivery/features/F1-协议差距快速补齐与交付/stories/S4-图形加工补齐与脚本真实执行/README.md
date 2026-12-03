# S4：图形加工补齐与脚本真实执行

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S4`）
- **编码波次**：**Wave 1（T01 排序快赢）+ Wave 2（T02 拆分 + T03 脚本真实执行）+ Wave R2-2（多目标/编排节点、脚本沙箱隔离、T04 规则匹配清洗闭环）**
- **状态**：`STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码/本机测试/文档已完成；阶段 2–4 远程构建、部署与现场验收 PENDING）`
- **涉及协议条款**：`2.3.2.2-6`（PDF p.6，GAP-12）、`2.3.2.2-8`（PDF p.6，GAP-33）；另含 P2 范围确认项 `2.3.2.2-7`（GAP-32）

## 场景与极简原则（原则二）

- `ModelTransformPipeline` 已支持 10 类算子；本 Story 补齐图形加工排序/拆分与轻量化编排层（多目标、`SCRIPT`、`BULK_LOAD`、独立 `QUERY`）、脚本真实沙箱执行及数据规则匹配清洗闭环，**保持既有单 `TARGET` 模型与 dbt 编译契约零破坏**，不引入重型 Spark/分布式计算集群。

## 本期编码 Task

| Task | 原事项 / Jira | 波次 | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-图形加工补齐独立SORT排序组件.md) | `PG-026` / [S10DC-272](https://jira.yuzhicloud.com/browse/S10DC-272) | Wave 1 | `2.3.2.2-6` (p.6) | 管道补齐独立 `SORT` 排序节点，并在二轮复核联动极简编排层补齐 `SCRIPT`/`BULK_LOAD`/独立 `QUERY` 节点 | IN_PROGRESS（P1 二轮复核复开 · GAP-12） |
| [T02](T02-图形加工补齐SPLIT拆分组件.md) | `PG-022` / [S10DC-268](https://jira.yuzhicloud.com/browse/S10DC-268) | Wave 2 | `2.3.2.2-6` (p.6) | 补齐字段拆列与条件分支拆分节点，并在二轮复核扩展多目标编译（共享暂存 + N 目标，待确认 **D-03**） | IN_PROGRESS（P1 二轮复核复开 · GAP-12） |
| [T03](T03-脚本开发替换模拟执行为受控真实执行.md) | `PG-028` / [S10DC-274](https://jira.yuzhicloud.com/browse/S10DC-274) | Wave 2 | `2.3.2.2-6` (p.6) | 替换模拟代码为真实执行，并在二轮复核抽离 `ScriptExecutionRunner` SPI 补齐容器/非 root/无网/限额沙箱隔离（待确认 **D-05**） | IN_PROGRESS（P1 二轮复核复开 · GAP-12） |
| [T04](T04-数据规则匹配清洗模型并执行闭环.md) | `PG-030` / [S10DC-276](https://jira.yuzhicloud.com/browse/S10DC-276) | Wave R2-2 | `2.3.2.2-8` (p.6) | 实现规则匹配清洗模型、预览校验、受管 ODS 事务执行与可选自动触发闭环 | TODO（P1 二轮复核新增 · GAP-33） |

## 保留追溯的已推进待端到端验收项

`PG-016～021`、`PG-023～025`、`PG-027`、`PG-078`、`PG-104`、`PG-120`、`PG-122`（原 `PG-030` 已于二轮复核升格为 `S4/T04` 编码项）。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

- **T01–T02（P1 复开 · GAP-12）**：`ModelTransformPipeline.java:22,107,123-126,406-431` 仍受单 `TARGET` 围栏（`SINGLE_OUTPUT_REQUIRED`）限制且缺少可编排的 `SCRIPT`、`BULK_LOAD`、独立 `QUERY` 节点；采用轻量解耦编排层（共享 staging + N 目标、State-Pull 按 `(scriptId, versionNo)` 引用已发布脚本、受控只读 CTE、引用 `dts-ingestion` 批任务契约）零破坏补齐。
- **T03（P1 复开 · GAP-12）**：`ScriptStudioService.java:296-299,350-444` 直接在 `dts-platform` 进程内通过 `ProcessBuilder` 启动 `python3`/`bash`，缺少容器/命名空间/非 root/网络/文件系统/cgroup 隔离；抽离 `ScriptExecutionRunner` SPI 接入独立沙箱容器执行器。
- **T04（P1 新增 · GAP-33）**：`GovernanceResource` 的 `auto-trigger`、`cleansing/preview`、`cleansing/execute` 与 `SqlRepairService` 均直接抛出 `UnsupportedOperationException("...暂未开放")`，既有 `DataCleansingService` 闲置且无规则绑定；新建 State-Pull 风格的 `QualityRuleCleansingService` 完成预览/执行/自动触发闭环。
- **P2 范围确认项（GAP-32）**：`PG-029` / `S10DC-275`（`2.3.2.2-7`）核验发现 `ModelExecutionTargetSourceFence.java:18-55` 对多源执行与目标源融合存在围栏限制，登记为 P2 范围确认项，确认跨源多库融合验收边界。
