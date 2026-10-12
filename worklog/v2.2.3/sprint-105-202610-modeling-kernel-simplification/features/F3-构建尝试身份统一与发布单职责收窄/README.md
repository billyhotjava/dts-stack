# F3：构建尝试身份统一与发布单职责收窄

**优先级**：P0；**状态**：DRAFT；**阶段**：M1–M3
**修订**：2026-10-12（第 2 版，替代第 1 版"Plan/Run 合并"）；**源码基线**：`c9377b342`；**负责人/容量**：待安排

## 1. 为什么替代第 1 版

第 1 版要新建 Plan/Run 表，并把构建、发布放进同一次 Run 的步骤。复审 S104 后确认：

- 这违反 S104 已确认的 H01（不建平行台账和流程引擎）和 H02/H03（构建、发布、部署、运行是不同模块的不同动作）。
- F15 已经在代码中把构建与发布分开（`450fe82ca`），把部署、启用移到运维中心（`0badfc4e8`）。
- 真正没解决的是 S104 `tbd.md` 已经分析清楚的核心问题：**候选单 `version` 同时充当并发令牌和构建身份**（P1），系统迁移和用户迁移共用同一个 CAS 入口（P2），一次构建没有唯一主键（P3），执行身份绑定在候选单版本上（P7）。以及 F15 留下的"候选单仍兼做构建载体"。

因此本 Feature 改为：**落地 tbd 阶段 1–2，再让候选单退出构建载体，收窄为 M6a 发布单**。

## 2. 目标形态

| 对象 | 身份 | 谁来写 | 状态 |
|---|---|---|---|
| 构建尝试（M2） | 构建尝试 id = 派发 id = `pipeline_run_group_id`；恢复另有 operationId（F14 A03） | 派发、回调、恢复，经 `transitionForAttempt` | 构建状态（未开始/执行中/待确认/完成/失败） |
| 发布单（M6a，现候选单） | 发布单 id；`version` 只作 ETag | 用户命令，经 `ModelReleaseCandidateService` 命令事务（A01） | 只保留发布相关状态 |
| 部署与运行（M6b） | F15 已实现：绑定 version + `scope_checksum`，`activation_required` | 运维中心命令 | 不变 |

## 3. 现状证据

- tbd §1：候选单 `version` 每次迁移 +1（`ModelReleaseCandidateRepository`）；派发固定 `candidate_version`；系统迁移期望版本的来源不一致（`ModelMaterializationDispatchService` 对 `ModelMaterializationRunArtifactService`、`ModelMaterializationRunRepository`）；构建身份有两种生成规则（`ModelMaterializationBuildRepository`）；`ModelingExecutionAuthorization.candidate(tenant, candidate, version, "BUILDING")` 按版本反查发起人。
- 当前代码仍有临时守卫 `isCandidateBuilding`（`8e98ecdf8` 止血），尚无 `current_build_attempt_id`、`transitionForAttempt`。
- `DeliveryStatus` 16 值中 BUILDING/BUILD_FAILED/BUILT 属于构建，QUALITY_* 由 F13 处理，REVIEW_*/APPROVED/PUBLISHING/PUBLISHED/PARTIAL/ROLLED_BACK 属于发布。
- F15 §7：`ModelMaterializationStartService` 通过候选单状态转移启动构建，"候选可作兼容载体，不能仍以总状态决定建模成败"。

## 4. 需求

| 需求 | 可观察结果 | 验收 |
|---|---|---|
| R1 一次构建一个身份 | 回调、对账、重试、放弃、恢复都用同一个构建尝试 id 定位；不再按候选单版本查找 | IT-F3-01 |
| R2 系统迁移不误伤 | 候选单被用户操作（如刷新为 STALE）后，迟到的系统迁移幂等忽略，不回滚事务、不陷入循环 | IT-F3-02 |
| R3 并发令牌单纯 | 前端 `If-Match` 只用 ETag；用户看到的版本冲突只来自真实的并发写 | IT-F3-03 |
| R4 构建与发布各自持有状态 | v3 构建失败、v2 已发布、运行中，三者分别从各自的记录读取（F15 R2） | IT-F3-04 |
| R5 平滑升级 | 升级时在途构建被正确回填；旧 Airflow 运行 id 不改写 | IT-F3-05 |

## 5. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-构建尝试身份统一.md) | 构建尝试 id、`transitionForAttempt`、删除临时守卫 | 开发 / 建模后端 | F1-T01；Q4 = A；S104 F13/F14 M0；F14-T04/T05 合入 | L | DRAFT |
| [T02](T02-候选单version回归并发令牌与发起人按尝试记录.md) | ETag、发起人按构建尝试记录 | 开发 / 前后端 | T01；S104 F11 身份结论 | M | DRAFT |
| [T03](T03-候选单退出构建载体.md) | 构建状态迁出候选单，候选单收窄为发布单 | 开发 / 建模后端 | T01；F2-T01；S104 F13/F14 M4、F15-T05 | L | DRAFT |
| [T04](T04-派发与运行记录收敛.md) | 派发、计划运行、流水记录的身份与职责收敛 | 开发 / 建模后端 | T01；S104 F15 | M | DRAFT |
| [T05](T05-发布回退语义统一.md) | 复用 F15 发布回退，统一审计和回退语义 | 开发 / 前后端 | T03 | S | DRAFT |
| [T06](T06-旧链路与临时兼容代码下线.md) | 删除临时守卫、旧身份规则、旧字段用法 | 清理 / 后端 | T01–T05；F7-T02 调用量为 0 | M | DRAFT |

建议顺序：T01 → T04 → T02 → T03 → T05 → T06（tbd 建议顺序 0 → 1 → 2 → 3 → 5 → 4 中与本 Feature 相关的部分）。

## 6. 完成标准

- [ ] 代码中不存在把候选单 `version` 作为系统路径期望版本的用法（F0-T04 Z6 白名单清零）。
- [ ] `isCandidateBuilding` 守卫已删除，tbd 中 09-19 两个缺陷的场景在去掉守卫后仍然正确。
- [ ] 候选单上不再写入 BUILDING/BUILD_FAILED/BUILT。
- [ ] 黄金路径、S104 F13/F14 联合系统用例、F15-IT-01–18 不回退。

## 7. 当前状态

NOT_RUN。
