# F1：建模领域对象与职责契约

**优先级**：P0；**状态**：DRAFT；**阶段**：M0–M1（G1）
**修订**：2026-10-12（第 2 版，按 S104 复审修订）；**源码基线**：`c9377b342`；**负责人/容量**：待安排

## 1. 目标

第 1 版提出新建 Plan/Run 三对象内核，与 S104 的 H01（不建平行台账）、H02（F15 六类模块职责）冲突，已撤销。第 2 版的目标是：**在 F15 已确定的模块职责上，把每个模块对应的领域对象、它的状态、它的身份标识和不变量写成冻结契约**，并用代码结构加以守护。

| 模块（F15） | 领域对象 | 现有载体 | 状态归属 | 身份 |
|---|---|---|---|---|
| M1 建模与版本 | 模型规格 + Revision | `modeling_model_spec(_revision)`、`modeling_model_implementation(_revision)`、编写草稿 | 设计态 | `(modelSpecId, revision, checksum)` + `(implementationRevision, checksum)` |
| M2 构建执行 | 构建尝试 | `modeling_materialization_dispatch` 及流水行 | 构建状态（未开始/执行中/待确认/完成/失败） | 构建尝试 id = 派发 id = `pipeline_run_group_id`（tbd 阶段 1） |
| M6a 版本发布 | 发布单 | `modeling_model_release_candidate(_entry/_command)`（收窄后） | 发布状态 | 发布单 id；`version` 只作并发令牌（tbd 阶段 2） |
| M6b 部署与运行 | 执行绑定 + 运行记录 | `modeling_plan_execution_binding(_entry)`、`modeling_operational_run_dispatch`（F15 已拆分部署、启用） | 部署状态、每次运行的状态 | 绑定 version + `scope_checksum`；运行 id |
| 参考对象 | 概念维度 | `modeling_dimension_definition(_revision)` | 自身修订 | `(dimensionDefinitionId, revision)` |

M3 数据资产、M4 数据质量、M5 分析服务不属于建模内核，只通过 F15 的 K3/K6 与内核交互。

## 2. 需求

| 需求 | 可观察结果 | 验收 |
|---|---|---|
| R1 契约冻结 | 对象、状态归属、三类标识、不变量、兼容策略经评审冻结；与 F15 K1–K6、F13/F14 A01–A05 无冲突 | IT-F1-01 |
| R2 Revision 可信 | 已提交的 Revision 不可修改；checksum 只有一种算法；草稿基线是不可拆分的版本对 | IT-F1-02 |
| R3 依赖单向 | 内核包不依赖质量、目录、分析、OM、Ranger、Airflow 的实现；ArchUnit 守护 | IT-F1-03 |
| R4 维度关系清楚 | 维度与维度表的创建、保存、引用路径分离 | IT-F1-04 |

## 3. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-领域对象职责与标识契约.md) | 对象、标识、不变量 ADR | 设计 / 架构师 | F0-T02、F0-T05；S104 F13/F14 M0 | M | DRAFT |
| [T02](T02-Revision不可变性与checksum统一.md) | Revision 不可变、checksum 统一、编写态单一版本链 | 开发 / 建模后端 | T01 | M | DRAFT |
| [T03](T03-内核包结构与依赖守护.md) | 包结构与 ArchUnit 规则 | 开发 / 建模后端 | T01 | M | DRAFT |
| [T04](T04-概念维度与维度表关系收口.md) | 概念维度与维度表关系收口 | 开发 / 前后端 | T01 | S | DRAFT |

## 4. 完成标准

- [ ] ADR A1–A10 评审通过并归档；后续 Feature 引用 ADR 编号。
- [ ] 版本标识注册表（S104 tbd 阶段 0）随 ADR 发布，成为契约链的一部分。
- [ ] 内核依赖规则在 CI 生效；黄金路径（F0-T03）保持通过。

## 5. 当前状态

NOT_RUN。
