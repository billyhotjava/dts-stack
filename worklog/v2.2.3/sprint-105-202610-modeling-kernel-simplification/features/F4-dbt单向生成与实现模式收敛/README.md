# F4：dbt 单向生成与实现模式收敛

**优先级**：P1；**状态**：DRAFT；**阶段**：M2
**修订**：2026-10-12（第 2 版：增加 Q2 决策门槛，对齐 S104 F12；同日用户决策 Q2 = A）；**源码基线**：`c9377b342`；**负责人/容量**：待安排

## 1. 目标

消除"可视化设计 ↔ dbt 代码"的双向同步，事实源只有一个：

- **ModelSpec Revision 是唯一事实源**，dbt 工程是它的确定性编译产物（与 PowerDesigner 生成 DDL、DataWorks 从模型生成代码一致）。
- **实现模式只有两种**：`VISUAL`（可视化映射，由编译器生成 SQL）和 `CUSTOM_SQL`（人工维护 SQL，字段契约仍由 ModelSpec 声明，构建后校验实际产出与契约是否一致）。
- **反向导入**（已有 dbt 工程或模型包）只作为一次性的接入向导：导入后生成 Revision，此后不再持续同步。

## 1.1 决策门槛与 S104 对齐

- **用户决策 Q2**：S104 近期的修复（`7b8f96d85` 代码编辑后保留只读的可视化设置、`cb7bf034e` 按保存的文件内容检测代码变化）说明，产品目前允许"改代码后仍保留可视化设置"。单向生成会改变这一行为。**用户已于 2026-10-12 确认 Q2 = A（接受单向）**：T01–T05 均按单向方案实施；切换实现模式时必须明确提示用户，原可视化配置保留在历史 Revision 中可找回。
- **S104 F12（ZIP 导入）**：T02 进行中，T03–T07 已顺延；S10DC-51 刚修复字段导入和来源对应关系持久化（`7b74bbbed`）。T04 只清理"持续同步/三方对账"，不改 F12 的一次性导入主线和 F12 冻结的包契约。
- **S104 F1-T04**（复合粒度键与质量测试一致）、F1-T07（输入方式与执行能力边界）的结论是编译器的既有约束，T02 的 golden 用例要覆盖它们。

## 2. 现状证据

- 正向：`ModelingDbtCompiler`（989 行）、`ModelSpecCompilerProjection`（549 行）。
- 反向/双向：`dbtdraft/DbtCanonicalProjectReconstructor`、`DbtModelFieldProjector`、`DbtImplementationDraftService` 等 10 个类，共 5,202 行。
- 导入：`imports/*`，约 17.9k 行（converter、preview、apply、reconciliation，以及三方对账 `ModelSpecImportThreeWayReconciler`）。
- 相关修复：`retain read-only visual settings after code edits`、`keep summary aggregate outputs as measures after dbt commit`。

## 3. 需求

| 需求 | 可观察结果 | 验收 |
|---|---|---|
| R1 编译确定 | 同一 Revision 每次编译出的 dbt 文件字节一致 | IT-F4-01 |
| R2 模式清楚 | 每个模型的实现模式明确；切换模式有提示，不会静默丢失配置 | IT-F4-02 |
| R3 契约守护 | CUSTOM_SQL 构建后，字段名、类型、键与 ModelSpec 不一致时，Run 的 TEST 步骤失败并指出差异 | IT-F4-03 |
| R4 导入一次性 | 导入向导完成后生成 Revision；不存在后台持续同步任务 | IT-F4-04 |

## 4. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-实现模式契约VISUAL与CUSTOM_SQL.md) | 实现模式契约与迁移规则 | 设计+开发 / 后端 | F1-T01 | M | DRAFT |
| [T02](T02-编译器确定性与golden测试接入.md) | 编译器确定性，接入 golden 测试 | 开发 / 后端 | F8-T02 | M | DRAFT |
| [T03](T03-构建后字段契约校验.md) | CUSTOM_SQL 构建后的契约校验 | 开发 / 后端 | T01；F3-T03 | M | DRAFT |
| [T04](T04-反向导入收敛为一次性接入向导.md) | 导入收敛为一次性向导 | 开发 / 前后端 | T01；S104 F12-T02 | L | DRAFT |
| [T05](T05-下线双向重建路径.md) | 删除反向重建和投影代码 | 清理 / 后端 | T01、T04 | M | DRAFT |

## 5. 完成标准

- [ ] 主代码中不再存在从 dbt 工程反推可视化配置的调用路径（GitNexus 证据）。
- [ ] `dbtdraft` 与 `imports` 合计代码量下降 50% 以上（F0-T01 度量）。
- [ ] golden 编译测试覆盖全部 `kind` 和关键特性（JOIN、过滤、聚合、日期维度、SCD 配置、复合键）。

## 6. 当前状态

NOT_RUN。
