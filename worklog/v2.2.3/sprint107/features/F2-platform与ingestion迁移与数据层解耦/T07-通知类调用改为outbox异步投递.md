# T07：通知类调用改为 outbox 异步投递

类型：后端开发（含真实 PG 测试）；负责人：后端（待指派）；状态：**DRAFT**（缺 D11 与 platform 接口幂等现状）。
粗估：3–5人日。
需求/设计依据：R11；C22；设计 §7.1、§7.2。通用约束见 [F2 README §3](README.md#全部-task-的通用约束)；设计见 [解耦设计](../../assets/05-platform与ingestion解耦设计.md)。
输入依赖：T02 的 D11；platform 血缘/质量运行接口是否支持幂等的核对结果。输出消费方：T11/T12。

## 目标和范围

ingestion 向 platform 上报血缘、OpenLineage、质量运行结果改为与业务写入同事务落 outbox、后台投递；platform 不可用时 ingestion 任务照常完成，恢复后每个事件只生效一次。

## 技术设计

- **输入契约**：`PlatformInfraClient` `:185`/`:232`（质量运行）、`:312`（血缘）、`:449`（OpenLineage）的调用点与载荷。
- **输出契约**：`ingestion_platform_outbox`（字段见设计 §7.2）；投递时带 `Idempotency-Key`；状态 PENDING/DELIVERED/DEAD；DEAD 产生告警与审计。
- **错误路径**：platform 4xx（非幂等冲突）→ DEAD 并记录；5xx/超时 → 退避重试；重复投递 → platform 去重；outbox 积压超阈值 → 告警。
- **复用点**：`RollbackCompletionOutboxService` 的模式；是否合表由本任务决定，禁止第三套。
- **不改**：数据源运行时详情、质量预检（同步门槛，见 T08）。

## Ready 条件

D11 冻结；platform 相关接口幂等现状已核对（不支持的接口在本任务内补上或列为依赖）；impact 完成。

## 完成标准与验证

TC52：停 platform 执行任务 → 任务完成、事件入 outbox；恢复后各投递一次；重复投递不产生重复血缘/质量记录。

## 实际结果

尚未执行。
