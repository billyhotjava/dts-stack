# F2：状态机收敛与门禁 Checks 化

**优先级**：P0；**状态**：DRAFT；**阶段**：M1–M2
**修订**：2026-10-12（第 2 版，按 S104 复审修订）；**源码基线**：`c9377b342`；**负责人/容量**：待安排

## 1. 目标

把"多处各自判定、多条状态轴互相牵连"收敛为：

- **每个对象只持有自己的状态**（F15 H02）：设计态在模型规格上，构建状态在构建尝试上，发布状态在发布单上，部署与运行状态在 M6b 上。构建相关状态迁出候选单由 F3-T03 负责；本 Feature 负责映射矩阵和设计态中间值的退役。
- **一个判定核心**：门禁、准入、阶段检查都基于 S104 F5-T03 的"先批量加载上下文、再调用无数据库访问的判定核心"，输出统一的 `issues[]`。现有 8 个 Gate 类迁入该核心。
- **一个新鲜度裁决**：≥ 15 个漂移/过期错误码由一个服务统一裁决，输出 `CURRENT | STALE(原因) | FENCED(原因)`（S104 tbd 阶段 3）。
- **一个错误码目录**：每个码登记阶段、类别、可否重试、用户文案和处置入口；前端映射做穷举测试（S104 整体评审 D3）。

## 2. 第 1 版的修订

| 第 1 版 | 问题 | 第 2 版 |
|---|---|---|
| 新建 `Check{code,severity,status}` 结构和 `CheckPolicy` | 与 F5-T03 的 `issues[]` 重复（H09）；`CheckPolicy` 超出平台级 ADVISORY/BLOCKING 决策（H05） | 扩展 `issues[]`（补 `severity`、`stage`、`retryable`），严重级别以平台策略和错误码目录为准 |
| T02 用前向 changeSet 把中间态归并为 DRAFT | F5 明确要求先完成四项兼容核对（H10） | T02 改为退役兼容任务；用户已决策 Q3 = A（核对通过后删除） |
| T04 让 DeliveryStatus 改由 Run 投影 | F13/F14 规定发布总状态本期保留；F15 已分离构建查询 | 移到 F3-T03"候选单退出构建载体"；本 Feature 的 T04 改为新鲜度裁决与错误码目录 |

## 3. 现状证据

- 状态轴：`ModelSpecContract.ModelStatus`（6 值）、`ModelSpecStageGateService.Stage`（4 值）、`ModelLifecycleContract.DeliveryStatus`（16 值，含 `TRANSITIONS`）、`WarehousePlanContract.LifecycleStatus`（7 值）。
- Gate 类：`ModelSpecStageGateService`、`ModelClassificationPublishGate`、`ModelReleaseCandidateRetryDriftGate`、`EltLayerGate`、`GoldenChainModelReleaseGateService`、`GoldenChainGovernanceGateService` 等。
- 漂移码（S104 tbd P5）：`MODEL_RELEASE_CANDIDATE_STALE/_SCOPE_STALE/_DRIFT_REQUIRED`、`MODEL_MATERIALIZATION_RETRY_SNAPSHOT_STALE`、`MODEL_UPSTREAM_PIN_STALE`、`MATERIALIZATION_ARTIFACT_BUNDLE_DRIFT`、`MATERIALIZATION_SCOPED_BUNDLE_DRIFT`、`FAILED_STALE`、`MODEL_SOURCE_AVAILABILITY_FENCE_ACTIVE`、`MODEL_MATERIALIZATION_PLAN_STALE`、`MODEL_DBT_RUN_IDENTITY_MISMATCH` 等。
- 错误码分散（S104 评审 D3）：`DbtRuntimeTargetException`（DBT_TARGET_*）、`ModelMaterializationSourceAvailabilityGuard`、Stage gate（MODEL_SPEC_*）、F8 质量码；`ModelMaterializationRuntimeFailureRecorder` 用字符串比较分流；前端 `materializationFailureReason.ts` 手工映射。
- 可复用：F5-T03 统一准入判定与 `detail.issues[]`；F13/F14 共同故障表达 `stage/code/category/message/correlationId/occurredAt/retryable/allowedActions`。

## 4. 需求

| 需求 | 可观察结果 | 验收 |
|---|---|---|
| R1 映射冻结 | 27 个状态枚举的每个值都有去向 | IT-F2-01 |
| R2 中间值退役安全 | 四项兼容核对完成后才执行退役；旧客户端和离线包不受影响 | IT-F2-02 |
| R3 判定统一 | 所有门禁和准入输出同一 `issues[]` 结构；Gate 类不再各自判定 | IT-F2-03 |
| R4 新鲜度与错误码统一 | 漂移判定只有一个入口；每个错误码都在目录中，前端没有未映射的码 | IT-F2-04 |
| R5 页面一致 | 工作台展示与 F15 一致（设计版本、最近构建、已发布版本），另有统一的问题面板 | IT-F2-05 |

## 5. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-状态清单与新旧映射矩阵.md) | 新旧状态映射矩阵 | 设计 / 架构 | F1-T01 | S | DRAFT |
| [T02](T02-设计态中间值退役兼容.md) | 设计态中间值退役的兼容核对与实施 | 开发 / 后端 | T01、T03 | M | DRAFT |
| [T03](T03-统一判定核心与门禁迁移.md) | 统一判定核心及 Gate 迁移 | 开发 / 后端 | T01；S104 F5-T03 | L | DRAFT |
| [T04](T04-新鲜度统一裁决与错误码目录.md) | 新鲜度裁决服务与错误码目录 | 开发 / 前后端 | T03；F3-T01 | L | DRAFT |
| [T05](T05-前端状态展示与Checks面板.md) | 前端问题面板与状态展示 | 开发 / 前端 | T03、T04；S104 F15-T04 | M | DRAFT |

## 6. 完成标准

- [ ] Gate 类数量从 8 个降为 0 个（只剩委托或已删除）。
- [ ] 漂移/过期判定只有一个入口（GitNexus 证据）；错误码目录覆盖率 100%。
- [ ] 黄金路径、S104 F5/F15 相关 IT 不回退。

## 7. 当前状态

NOT_RUN。
