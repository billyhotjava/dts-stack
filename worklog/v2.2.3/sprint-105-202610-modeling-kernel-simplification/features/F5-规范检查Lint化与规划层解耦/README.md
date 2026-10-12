# F5：规范检查 Lint 化与规划层解耦

**优先级**：P1；**状态**：DRAFT；**阶段**：M1–M2
**修订**：2026-10-12（第 2 版：对齐 S104 质量策略决策和 F1-T03）；**源码基线**：`c9377b342`；**负责人/容量**：待安排

## 1. 目标

把"治理类约束"从建模生命周期中移出，改为可配置严重级别的 lint 检查，与 PowerDesigner Check Model、DataWorks 规范检查的做法一致：

- 数据标准绑定、词根命名、术语：**数据保留**，判定迁入统一判定核心（F2-T03），以 `issues[]` 输出；默认严重级别来自错误码目录。用户已决策 Q1 = A：**不提供**按检查码调整严重级别的入口。
- 分级（密级）、权限、资产身份、工程核验：属于硬条件，任何策略下都校验（S104 H06），不可降级。
- 业务质量：沿用 S104 已实现的平台级 ADVISORY/BLOCKING（默认 ADVISORY，只能由管理员手动切换，`80b98eaa1`），本 Feature 不改变。
- 外部依赖不可用时：质量服务不可读在 ADVISORY 下只提示；构建证据、分级、权限读取失败一律拒绝；未取得有效策略时拒绝，不默认 ADVISORY（F13/F14 A04）。
- 数仓规划（WarehousePlan，9 个阶段、7 个状态）退为**目录与约束来源**，加上只读的引导视图，不再作为模型发布的门禁依赖。

## 2. 现状证据

- 标准证据：`GovernanceModelSpecStandardEvidenceAdapter`；S104 C02（全字段遍历）由 S104 F1-T03 处理中（B10 已复验，门禁完整矩阵待验收），本 Feature 不重复修复。
- 质量策略：`modeling_platform_governance_policy.PLATFORM_DEFAULT`，默认 ADVISORY，管理端「基础管理 → 系统配置 → 模型发布治理」手动切换（S104 F13-T09）。
- 分级门禁：`ModelClassificationPublishGate`（608 行）。
- 规划：`service/modeling/warehouse`（22 个类，8,749 行）、`WarehousePlanStageProjectionService.StageCode`（9 个阶段）、`WarehousePlanDownstreamEvidencePort/Adapter`（规划读取下游证据，形成反向依赖）。
- 相关修复：`recover semantic sync after configuration fixes`、`fit governance quality rerun keys and keep advisory reruns non-fatal`。

## 3. 需求

| 需求 | 可观察结果 | 验收 |
|---|---|---|
| R1 判定统一且口径不变 | 标准、词根、术语、分级的判定迁入统一核心后，阻断结论与迁移前一致；不提供按检查码调整（Q1 = A） | IT-F5-01 |
| R2 故障隔离 | OM/质量服务不可用时，保存和构建可用；发布按 A04 处理（质量类在 ADVISORY 下提示，安全类拒绝） | IT-F5-02 |
| R3 规划不阻断 | 规划阶段未完成不影响模型发布；规划页仍能看到进度 | IT-F5-03 |
| R4 合规不放松 | 密级、权限相关检查的默认级别为 ERROR，且不允许租户降级 | IT-F5-04 |

## 4. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-标准词根术语分级迁为Checks.md) | 规范类检查迁入统一判定核心 | 开发 / 后端 | F2-T03；S104 F1-T03 | M | DRAFT |
| [T02](T02-外部依赖UNKNOWN降级与超时预算.md) | 外部依赖降级与超时预算 | 开发 / 后端 | T01 | M | DRAFT |
| [T03](T03-数仓规划退出发布门禁.md) | 规划退出门禁，去除反向依赖 | 开发 / 后端 | F2-T03 | M | DRAFT |
| [T04](T04-规划阶段视图只读化.md) | 规划阶段视图改为只读引导 | 开发 / 前后端 | T03 | S | DRAFT |

## 5. 完成标准

- [ ] 治理类检查全部通过统一判定核心输出，不存在单独的治理门禁类。
- [ ] 平台级 ADVISORY/BLOCKING 的行为与 S104 F13-T09 一致，F13-IT-21 不回退。
- [ ] 外部依赖故障注入下，保存和构建的成功率与无故障时一致。
- [ ] `warehouse` 包不再依赖下游证据端口。

## 6. 当前状态

NOT_RUN。
