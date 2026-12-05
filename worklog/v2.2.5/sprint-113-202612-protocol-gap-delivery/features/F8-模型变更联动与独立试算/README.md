# V225-F8：模型变更联动与独立试算

- **稳定标识**：`V225-F8` · 分支 `v2.2.5` · 归属 [Sprint 113](../../README.md) · 状态 `DRAFT`
- **迁移来源**：由 `v2.2.4` [F3/S18 第四版](../../../../../worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/stories/S18-模型变更联动与独立试算/README.md)（`origin/v2.2.4 @ 05895b485`）迁入并升格为独立 Feature，结合 2026-12-05 源码评审补齐架构约束、状态机闭环、离线包导入、Airflow 互斥排队与 `v2.2.5` 协同边界（第五版）。
- **排期状态**：负责人、工作量估算与验收排期待 Sprint 排定。当前阶段已完成源码核实、架构评审与需求/任务定稿，新增行为与联合验收均为 `NOT_RUN`。

> 起因是 [S10DC-441](https://jira.yuzhicloud.com/browse/S10DC-441?focusedCommentId=11818#comment-11818)：明细表 `biz_dwd_contract_balance` 改到 V2 并完成结构构建后，部门汇总表 `biz_dws_contract_balance_by_dept` 仍引用 V1，加工任务无法同步，调度停摆。这只是表面现象。

## 演进与范围边界

- 第一版：在既有版本固定规则上继续叠加特判。
- 第二版：从根因重新设计，但引入预备表和单事务换表。
- 第三版：去掉预备表，直接在 PG 正式表上重算。
- 第四版（`v2.2.4 @ 05895b485`）：确立“产品构建”思路——**大模块是唯一构建单位，任一子模型改动则整个模块整体编译、全量重算；V1、V2 仅作版本记录**。
- **第五版（本版，迁入 `v2.2.5` 评审完善）**：
  1. 解决公用维表与 S17 单一物理表写方冲突（明确区分“公共只读维表/ODS 输入”与“模块私有维表”）；
  2. 补齐 D3 临时 Schema 隔离编译与 `EXPLAIN` 执行方案，禁止对正式表加回滚 DDL 锁，并修正级联错误口径；
  3. 补齐“编译失败”与“执行阶段构建失败”两类状态机差异，防止日常调度在半成品/空表上继续运行；
  4. 明确原地重建对直连 PG 大屏与 [F7 PostgreSQL 结果同步达梦](../F7-PostgreSQL结果同步达梦/README.md) 的并发/空窗边界，定义带单调 `buildNo` 的 State-Pull 状态契约；
  5. 补齐**离线 dbt 模型包导入**、**三态快照存储（草稿 / 不可变已提交 / 模块生效指针）**、**Airflow 侧互斥排队与动态拉包**、**S17 SQL 视图/触发器同步梳理**及 **`v2.2.5` 图形化编排边界**。

**范围边界（遵守 `v2.2.5` State-Pull 全局约束）**：
- `V225-F8` 只负责 PG 内的模型研发、模块编译构建、日常调度运行与隔离试算，不调用其他 Feature，也不等待其他 Feature。
- 计算结果同步到达梦由 [V225-F7](../F7-PostgreSQL结果同步达梦/README.md) 负责，`V225-F8` 仅通过只读接口/视图对外提供模块与表的状态事实（见第三节“对外提供的状态”）。
- 图形化混合管道编排（`ModelTransformPipelineOrchestrationService` / `modeling_graph_orchestration_run`）继续由 F1/F2 承接；涉及数仓建模子模型落地时，统一遵守本 Feature 的模块归属、草稿/提交与 S17 单一写方契约。

---

## 一、要达到的使用结果

1. 数据域下按**大模块**（现有数仓计划 `modeling_warehouse_plan`）管理模型，各业务模块互不依赖、互不影响。
2. 建模人员随时修改、保存子模型草稿，并可在隔离目标中随时试算（无需默认任务、无需先构建）；草稿与试算绝不改写 PG 正式表、主实现、调度或他人草稿。
3. 子模型改好后点击“提交”，生成不可变的已提交版本快照，版本号加 1（仅作记录）；离线 dbt ZIP 包导入按统一规则落地到模块。
4. 在建模工作台点击“构建模块”，系统分两步执行：
   - **先隔离编译整个模块**：在独立临时 Schema 中完成 dbt 编译、按依赖顺序空壳建表/视图与 PostgreSQL `EXPLAIN`，检查跨模块引用、循环依赖与单一写方；编译失败时 PG 正式表零改动，日常调度不受影响，并列出全部可判定错误及上游阻塞源；
   - **编译通过后全量构建**：在 PG 正式表上按依赖顺序变更结构并全量重算；构建记录写明构建号及各子模型版本号清单（如“第 N 次构建：A=V1，B=V2……”）。
5. 日常调度按模块运行，始终读取该模块最近一次成功构建（`ACTIVE`）的生效清单；未提交草稿、未构建的新提交、或仅编译失败都不会导致日常调度停摆；若原地改表后的构建执行中途失败，自动阻断该模块日常调度直至重建成功。

---

## 二、根因（源码核实，基线 `v2.2.5 @ 4cdf7e1f2`）

| # | 缺陷 | 源码证据 | 后果 |
|---|---|---|---|
| 0 | **版本号被当成各环节的关联主键**。本应只区分新旧，却被依赖、加工任务、构建记录、运行计划与 S17 视图按“模型 + 版本号”强关联，且并存设计/加工两套版本号与校验和 | `modelRevision` 分布 170+ 文件、`implementationRevision` 160+ 文件、`modelChecksum`/`implementationChecksum` 130+ 文件；9 张表带 `model_revision` / `implementation_revision`；S17 [writer_inventory_v2.sql](../../../../../source/dts-platform/src/main/resources/config/liquibase/sql/20261203_operational_writer_inventory_v2.sql#L37-L38) 亦按双版本 JOIN | 任一模型升版本，所有按旧版本号关联的环节失配，缺陷 1～5 均由此引出 |
| 1 | 旧设计假定多版本并存、旧任务切换前可用，但物理上每模型在每环境只有**一张表**，结构构建直接改写正式表 | [ModelStructureBuildService.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelStructureBuildService.java#L397) 仅做人工确认不查运行任务；[dts_structure_create.sql](../../../../../services/dts-dbt/macros/dts_platform/dts_structure_create.sql#L89) 将旧表改名为 `__dts_rebuild_*` 并新建空表 | `dev`/`postgres-primary` 即生产环境；新版本建表等于直接动生产表，旧任务读到新结构 |
| 2 | 依赖版本固定只认精确修订号，无结构兼容概念 | [GeneratedModelDependencyPins.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/GeneratedModelDependencyPins.java#L114) 与 [OperationalModelDependencies.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/OperationalModelDependencies.java#L49) | 上游仅加列或改注释，下游也必须升版本，否则无法同步 |
| 3 | 同一份依赖存了五处，彼此漂移 | 设计 `dependsOn`、加工输入 `UPSTREAM_MODEL` 六元组、`GENERATED.config.dependencySnapshot`、SQL `ref()`、历史推断 `legacyEvidence`；前端 [sqlRefDependencies.ts](../../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/services/sqlRefDependencies.ts#L114) 保留旧修订号且不清理失效引用 | SQL 实际读的表与平台记录的依赖脱节 |
| 4 | 拼装默认加工任务范围的逻辑散落五处以上，且 Airflow 定时 DAG 文件写死了旧 `deployment_checksum` | [PlanExecutionDeploymentRepository.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/repository/modeling/PlanExecutionDeploymentRepository.java#L78)、[PlanExecutionDeploymentService.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/PlanExecutionDeploymentService.java#L149)、[ModelScheduleAutoFollowService.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelScheduleAutoFollowService.java#L107)、`ModelRecomputePreviewService`、[dbt_task_factory.py](../../../../../services/dts-airflow/extra/dts_runtime/dbt_task_factory.py#L708) | 单模型构建新版本卡住整计划同步；定时 DAG 仍按旧部署包校验 |
| 5 | 存在更新的已核验构建即拒绝调度运行 | [ModelRunPlanService.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelRunPlanService.java#L572) `requireCurrentSelection` 报错 | 定时任务一起停摆，与现场故障一致 |
| 6 | 草稿保存会旁路修改主实现与 PG 列注释 | [ModelAuthoringDraftService.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/authoring/ModelAuthoringDraftService.java#L271) `save()` 调用 `promoteToImplementation`；[ModelColumnCommentSynchronizer.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelColumnCommentSynchronizer.java#L36) 直接改写 PG 正式表注释 | 未提交草稿污染主实现和正式表元数据 |
| 7 | 数据逐模型提交，错误提示误导 | [dts_data_run.sql](../../../../../services/dts-dbt/macros/dts_platform/dts_data_run.sql#L160) 逐模型提交；[PlanExecutionHealthService.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/PlanExecutionHealthService.java#L329) 把版本错配报成“上游数据尚未就绪” | 运行中断留下半新半旧状态；用户误以为 ODS 缺数 |

---

## 三、目标设计

### 领域分层

| 层 | 例子 | 负责 | 不负责 | 现有对应 |
|---|---|---|---|---|
| 数据域 | 财务、设备、采购 | 归类浏览、负责人、权限边界 | 构建和调度 | `catalog_domain`、`modeling_warehouse_plan.domain_id`、模型 `domain_id` |
| 大模块 | 合同余额、预算执行 | 编译、构建、全量重算、调度、构建号、对外状态 | — | 现有数仓计划 **`modeling_warehouse_plan`**（v2 模型必带 `plan_id`，调度任务按计划绑定；注：旧版 v1 `modeling_plan` 不再使用） |
| 子模型 | DWD 明细、DWS 汇总、ADS 视图 | SQL/可视化逻辑、字段映射、草稿与不可变版本记录 | 单独正式构建、单独调度 | `modeling_model_spec` + `modeling_model_implementation` |

整体流程：
> 编辑草稿（含离线包导入） →（可选）隔离试算与对比 → 提交子模型（生成不可变快照，版本号 +1） → 模块隔离编译 → 构建模块（PG 正式表原地改结构 + 全量重算） → `ACTIVE`（已生效）

---

### D1 模型身份是唯一关联关键，采用“三态快照”，版本号仅作记录

- 依赖、加工任务、物理表、运行记录、构建记录一律按 **模型身份（`model_spec_id` / 物理表写方身份）** 关联，**不带版本号作为外键或放行条件**。
- 每个子模型在底层维护**三层状态**（确保新提交 V2 在未构建前绝不破坏正在运行的 V1）：
  1. **草稿（Draft，可变）**：按 `(tenant_id, actor_id, model_spec_id)` 隔离存储（复用并清理 `ModelAuthoringDraftService` 体系，彻底移除 `save()` 中 `promoteToImplementation` 与列注释同步副作用）；若不同人员修改同一子模型，互不覆盖草稿，提交时以最新已提交版本号 + ETag 做乐观并发校验（冲突时提示对比合并，禁止静默覆盖）。
  2. **已提交快照（Committed Snapshot，不可变）**：每次提交生成一条不可变版本快照（`V1`, `V2`, ...），**模块编译与构建默认取各子模型最新已提交快照**。
  3. **生效指针（Active Build Manifest）**：模块最近一次成功构建记录（`buildNo`）固定指向本次构建所用的各子模型不可变快照 ID/版本号；**日常调度严格读取当前 `ACTIVE` 构建清单指向的快照**，因此有人改草稿或已提交 V2 但尚未构建模块时，日常调度继续平稳运行 V1。
- **版本号与发布定义**（见决策 2）：业务层与 UI 合并为单一逻辑版本号（`V1`/`V2`），提交时 +1；底层 `model_revision` / `implementation_revision` 列同步递增、保留为只读追溯字段不删列；S17 [writer_inventory_v2.sql](../../../../../source/dts-platform/src/main/resources/config/liquibase/sql/20261203_operational_writer_inventory_v2.sql) 与 [20261202_writer_gate.sql](../../../../../source/dts-platform/src/main/resources/config/liquibase/sql/20261202_writer_gate.sql) 同步改造，解除对双版本号 JOIN 的依赖。

### D2 大模块是唯一构建单位，公用基础维表与模块私有维表分层解耦

- 一个子模型只属于一个大模块（`plan_id` → `modeling_warehouse_plan.id`）；一张物理表只属于一个写方，严格沿用 S17 单一写方约束（`(data_source_id, database_name, schema_name, identifier)` 全局唯一）。
- **彻底解决跨模块引用与公用维表冲突（修正第四版 P0-1）**：
  - 模块内部子模型之间可自由 `ref()`；**严格禁止业务模块之间互相 `ref()`**；
  - 对多个模块共同使用的表，按职责分为两类，**禁止两个模块在同一 Schema 下生成同名表**（否则直接触发 S17 `MODEL_PHYSICAL_TARGET_CONFLICT` 且造成口径分裂）：
    1. **公共基础维表 / 主数据表**（如统一部门维表、组织人员、MDM 标准码表）：归属 **ODS / 公共基础输入层**（由接入、F5/F6 MDM 或公共基础层维护，业务模块只读引用，视同 ODS 输入，不产生模块间依赖）；
    2. **模块私有维表**（如 `dim_contract_balance_type`、`dim_eqp_milestone`）：属于对应模块内子模型，带模块业务前缀命名，遵守 S17 单一写方。
- 模块之间完全独立：同一数据域内不同模块可并行编译与构建，互不阻塞。
- 同一模块同一时间只允许一次构建；构建由有权限用户在工作台手动触发（涉及 `RECREATE` 清空重建时须弹二次确认框，列出受影响表清单与大屏短暂空窗提示），提交子模型不自动触发构建。
- 构建记录复用 `modeling_model_release_candidate` 及其条目表，新增模块级单调递增 `build_no`；已退役的 `modeling_plan_version` 不再启用。

### D3 隔离编译：独立临时 Schema 空壳建表 + `EXPLAIN`，绝不锁正式表

- **执行机制（补齐第四版 P0-2）**：
  1. 取模块内全部子模型的最新已提交快照（以及模块内 `seeds` 定义），执行 `dbt compile`；
  2. 检查**跨模块 `ref()`**（仅允许指向本模块子模型、已登记 ODS 或公共基础只读维表）、**循环依赖**与 **S17 单一写方冲突**；
  3. 在目标 PG 实例创建一次性隔离临时 Schema `__dts_compile_<runId>`，将本模块编译 SQL 中对本模块子模型的 Schema 引用重写至 `__dts_compile_<runId>`，ODS 与公共只读维表保持指向正式 Schema；
  4. 按拓扑顺序在 `__dts_compile_<runId>` 中执行 `CREATE TABLE ... AS (...) WITH NO DATA` / `CREATE VIEW ...`（仅建空壳结构，不灌业务数据）并对每层执行 `EXPLAIN`；完成后在 `finally` 块强制 `DROP SCHEMA IF EXISTS __dts_compile_<runId> CASCADE`；
  5. **严禁**通过“在正式表上做 DDL 再 `ROLLBACK`”实现编译校验（会获取 `ACCESS EXCLUSIVE LOCK` 阻塞现网大屏查询与任务并引发死锁）。
- **错误呈现口径**：
  - 独立无依赖关系的编译/语法/字段错误一次全部返回（含模型、字段、SQL 行列与编辑入口）；
  - 若上游模型 A 自身编译或空壳建表失败导致下游 B 无法获得 A 的新结构，明确将 B 标注为“受上游 `<A>` 编译失败阻塞”，不做误导性缺列猜测。
- 编译失败时 PG 正式表**零改动**，模块维持原 `ACTIVE` 状态，日常调度完全不受影响。工作台支持单独触发“编译”（不重算）。

### D4 模块全量构建：原地作用于 PG 正式表 + 严格失败态阻断

- **不设预备表的边界与前提**：
  - 草稿/试算通过 S6 隔离目标完成，与 PG 正式表对比后再决定构建；
  - 构建直接作用于 PG 正式表，去掉预备表/换表/补算到最新批次/自动加下游/跨计划变更集等复杂机制。
- **构建执行步骤**：
  1. 先完整执行 D3 隔离编译；编译未通过直接终止（状态仍为原 `ACTIVE`，记录一次 `COMPILE_FAILED` 编译记录）；
  2. 抢占该模块唯一执行锁，模块状态切换为 **`BUILDING`**；
  3. 如模块包含 `dbt seed`（如 `pjm` 映射 CSV），先按序刷新模块 `seed`；
  4. 按拓扑顺序在 PG 正式表原地改结构：复用并加固 `dts_structure_reuse` / `dts_structure_recreate` / `dts_structure_view`（[dts_structure_create.sql](../../../../../services/dts-dbt/macros/dts_platform/dts_structure_create.sql)）：
     - 将 `dts_structure_recreate` 的锁等待由裸 `NOWAIT` 改为可配置 `lock_timeout`（如 `10s`），锁超时时明确提示当前阻塞读会话而非直接静默失败；
     - 统一记录并校验模块内/外依赖视图清单；对 `dts_structure_view` 产生的历史 `__dts_archive_<oid>` 明确清理/保留策略，避免静默残留；
  5. 整个模块按拓扑顺序全量重算，所有支持批次过滤的 ODS 输入固定到同一 `inputBatchSet`（对不具备多批次快照的覆盖式 ODS，在构建记录中标注其读取时间戳，不作过强快照承诺）；大表 `INITIALIZE` 模式按 T01 数据量评估是否以 `TRUNCATE` 替代 `DELETE` 避免表膨胀；
  6. 全部成功后，写入新构建号 `buildNo` 与构建清单，模块状态切换为 **`ACTIVE`**，释放模块锁；
  7. **关键状态机闭环（补齐第四版 P0-3）**：若在步骤 3～5（已动 PG 正式表）中途失败或被取消，模块进入 **`BUILD_FAILED`** 状态——**此时 PG 正式表可能已被清空或已变为新结构，系统必须自动阻断该模块的日常调度运行**（返回明确提示“模块最近一次构建失败，物理表处于未生效态，请修复后重新构建模块”），直至下一次模块构建成功变为 `ACTIVE` 才恢复日常调度。

### D5 依赖单一来源（覆盖 `ref()` / ODS `source()` / `seed()` / 可视化草稿）

- 编译态与运行态依赖只取 dbt 编译产物 manifest：`ref()`（模块内子模型）+ `source()` / `OdsPhysicalReferenceBridge`（ODS 与公共基础只读维表）+ `seed()`（模块种子表）。
- 历史字段（`dependsOn` 修订号、`UPSTREAM_MODEL` 版本字段、`dependencySnapshot`、`legacyEvidence`）不再参与构建、编译或运行判断，仅保留只读兼容历史记录。
- 可视化模型（`DESIGNER_GENERATED`）在编译与试算前先经平台投影为标准 dbt SQL，再由同一编译链路提取依赖；未编译的草稿页面仅展示提示性静态预览，不向后端回写修订号（删除前端 [sqlRefDependencies.ts](../../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/services/sqlRefDependencies.ts#L114) 维护修订号的逻辑）。

### D6 日常运行按模块、Airflow 真正互斥排队与范围补数

- **动态拉取生效清单（补齐 P1-3）**：改造 [dbt_task_factory.py](../../../../../services/dts-airflow/extra/dts_runtime/dbt_task_factory.py#L708) 与 `PlanOperationalRuntimeSpecService`，去掉定时 DAG 文件里写死的 `deployment_checksum`；日常定时 DAG 触发时，向 `dts-platform` 动态拉取该模块当前 `ACTIVE` 构建号对应的 `projectBundleChecksum` 与快照清单，**彻底消除“同步/切换任务”动作**。
- **构建与日常运行互斥排队（补齐 P1-3）**：
  - 同一模块构建（`BUILDING`）期间触发的日常运行不得直接失败，必须通过 **Airflow 模块级单槽 Pool（`slots=1`）或 `prepare_runtime` 的 Reschedule/Sensor 等待机制**排队等待，待构建变为 `ACTIVE` 后自动续跑；配置最大等待超时与构建锁心跳/过期回收，避免构建容器异常退出造成死锁；
  - 若构建结束变为 `BUILD_FAILED`，排队中的日常运行唤醒后校验状态立即中止并告警，绝不在坏表上继续跑旧 SQL。
- **默认全量与大明细表增量例外**：
  - 日常运行默认模块全量重算；仅决策 4 批准且同时满足“明细层 + 业务键稳定 + 无物理删除”的大表允许 `INCREMENTAL`，并强制配置定期全量校准周期与告警；
  - 删除 [ModelRunPlanService.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelRunPlanService.java#L572) 的 `requireCurrentSelection` 阻断与 [ModelScheduleAutoFollowService.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelScheduleAutoFollowService.java) 自动跟随。
- **准确错误提示**：运行阶段不再报“版本不一致”；ODS 数据未就绪时明确列出具体 ODS 表名、期望批次与当前状态，替换 [PlanExecutionHealthService.java](../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/PlanExecutionHealthService.java#L329) 的误导文案。
- **范围补数**：仅用于“源数据更正且口径未变”，按模块执行；执行前校验模块内各层日期字段和粒度一致，不一致则拒绝并引导改为模块全量；取消 `ModelChangeImpactPolicy` 中“口径变更可用补数覆盖”的路径。

### D7 离线导入双通道：完整交付包 + 轻量 dbt SQL 自由导入

将原本混在一起的“正式交付包治理门禁”和“日常研发手写 SQL 导入”拆为双通道，共用同一套模块归属、三态快照与 S17 写方模型：

- **通道 A：轻量 dbt SQL / 极简压缩包自由导入（`S1/T04`）**：
  - 允许直接上传单个 `.sql`、多个 `.sql` 或仅含 `.sql` 的极简 `.zip`（**不强制** `manifest.json`、`dbt_project.yml`、`catalog.json`、`schema.yml` 与 `meta.dts`）；
  - `ref()` 在 **“本次上传集合 + 目标模块已有子模型 + 已登记 ODS / 公共基础只读维表”** 中解析，放行平台内置宏（消除 `SOURCE_PACKAGE_MISSING` / `SOURCE_MACRO_DEPENDENCY_UNVERIFIED` 误杀）；
  - 默认落盘为当前用户的**私有草稿（`Draft`）**（同名子模型显式提示“更新为该模型个人草稿”并展示差异）；缺少字段声明与粒度/消费场景等业务语义**不阻断导入**，导入后可一键经 D3 临时 Schema 空壳编译自动反推真实列与 PG 类型；
  - 严格保留 5 条安全底线：租户/部门/维护权限、文件/ZIP 安全限额、SQL/Jinja 危险语句拦截、S17 单一物理表写方门禁、绝不直接改动 PG 正式表。
- **通道 B：正式离线 dbt 交付包导入（`S1/T03`）**：
  - 保留 `ModelSpecImportPreviewService` / `ModelSpecImportApplyService` 对完整交付包（含 `manifest.json` / `package-contract.yml` / `dbt_project.yml`）的治理校验；
  - 导入绑定目标模块（`plan_id`），按不可变已提交快照落盘（版本号 +1，保留 `DBT_MANAGED` 标记），**不覆盖用户未提交的私有草稿**，且**不自动触发 PG 正式表构建**，由用户在工作台确认后执行“编译 / 构建模块”；
  - 同步执行跨模块 `ref()`（遵守 D2 公共只读维表规则）与 S17 单一写方预检；针对存量多业务线合包（如 `finance`），按 `S1/T01` 决策 5 落实保留单模块或按业务线拆分/迁移。

### 对外提供的状态（State-Pull 契约，对接 `V225-F7` 等外部消费方）

`V225-F8` 仅提供只读查询接口与只读数据库视图，不主动调用、不回调、不等待任何下游 Feature：

- **模块级状态**：`planId`、`moduleCode`、`activeBuildNo`（单调递增构建号）、`latestBuildNo`、`status`（`NEVER_BUILT` / `BUILDING` / `ACTIVE` / `BUILD_FAILED`）、`buildManifest`（各子模型 `modelSpecId` + `version` + `checksum`）、`activeBuiltAt`、`latestRunId`、`latestRunStatus`、`effectiveBatchId`、`inputBatchSnapshot`。
- **物理表级状态**：`dataSourceId`、`databaseName`、`schemaName`、`tableName`、`planId`、`modelSpecId`、`activeVersion`、`activeBuildNo`、`moduleStatus`、`isMutating`（模块是否处于 `BUILDING` 或日常 `RUNNING`）。
- **与 `V225-F7`（PG→达梦同步）的并发边界（补齐 P0-4）**：
  - F7 启动单表搬运前拉取该表状态：仅在 `moduleStatus == ACTIVE` 且 `isMutating == false` 时读取并记录本次起始 `activeBuildNo` 与 `effectiveBatchId`；
  - F7 搬运完成准备达梦对账/发布前再次复核该表状态：若期间 `activeBuildNo` 发生变化或 `moduleStatus` 变为 `BUILDING`/`BUILD_FAILED`，F7 自行放弃该次发布并在下一轮等待新 `ACTIVE` 批次重跑。
- **与现网大屏直连 PG 的窗口说明**：在 F7 及大屏切库完成前，大屏直连 PG 正式表；模块进入 `BUILDING` 期间对应 PG 重建表短暂为空或未齐，工作台发起 `RECREATE` 构建前需给出明确提示并由授权人员选择合适维护窗口执行。

---

## 四、为什么整个模块全量

仅重算部分子模型或局部日期会产生以下一致性缺陷，模块全量重算可一次规避：

| 情况 | 例子 |
|---|---|
| 只算改动模型不算下游 | 明细改了科目分类，部门汇总仍为旧分类，汇总 ≠ 明细合计 |
| 只补局部日期 | 口径规则影响全部历史，仅补 12 月导致同表新旧口径混杂 |
| 各层日期粒度不一致 | 明细按日、汇总按月或无日期列，同一日期范围删插不对齐 |
| 业务键变化 | 记录从 A 部门改到 B 部门，增量只插新键不删旧键导致重复 |
| 删除不传播 | 上游删行后逐键 `INCREMENTAL` 不处理删除，下游汇总虚高 |
| 维度变更 | 部门名或归属变更影响全部历史汇总，而非仅新增行 |
| 各模型输入时点错位 | 分批重算期间 ODS 持续入湖，上下游基于不同批次 |

模块之间互不依赖，因此不存在“整个数据域全量重算”的爆炸问题；代价仅限于多算本模块内无关分支，换取规则极简与结果可验证。

---

## 五、编辑、提交与独立试算

- **保存草稿**：有维护权限即可保存可表示的修改；引用缺失或字段不匹配不阻断保存。保留身份、租户、权限、乐观并发与 S17 单一写方校验；保存草稿**绝不调用 `promoteToImplementation`**，也不再同步 PG 正式表列注释。
- **提交子模型**：将当前用户草稿固化为不可变已提交快照，版本号 +1；提交时仅做单模型语法与结构自检（并校验乐观并发基线），跨子模型一致性交由模块编译检查。
- **独立试算**：选中单个子模型或整个模块，草稿或已提交快照均可，**无需默认加工任务、无需先执行模块构建**，复用 [S6](../F1-协议差距快速补齐与交付/README.md) 隔离目标（及 S14 节点预览）按预算试算，SQL 与可视化加工各走独立路径；试算零写入 PG 正式表、不改任务、不写生产批次，支持与 PG 正式表当前结果做行数、关键度量合计与差异行抽样对比。
- **结构构建归位**：草稿和试算阶段只在隔离目标建表；PG 正式表结构只在“构建模块”时变更。

---

## 六、决策台账

### 已确认（2026-12-05）

| # | 内容 |
|---|---|
| A | 大模块就是现有数仓计划（`modeling_warehouse_plan`），数据域只做归类与权限边界 |
| B | 业务模块之间不允许互相 `ref()`；**公用基础维表归属 ODS/公共基础输入层只读引用**，模块私有维表归属各自模块并带业务前缀，严格遵守 S17 单一物理表写方 |
| C | 子模型采用“草稿 + 不可变已提交快照 + 模块生效构建清单指针”三层状态，模块构建取最新已提交快照，日常运行取生效清单快照 |
| D | 模块构建在工作台手动触发（含 `RECREATE` 二次确认与大屏空窗提示），提交与离线包导入均不自动触发构建 |
| E | 任一子模型改动均整个模块全量重算；日常运行默认按模块全量，增量仅作为满足三条件的大明细表例外 |
| F | 不设预备表，构建直接作用于 PG 正式表；编译失败不改表、不影响调度，执行阶段构建失败自动阻断日常调度直至重建成功 |
| G | 迁入 `v2.2.5` Sprint 113 作为独立 Feature `V225-F8`；与 `V225-F7`（PG→达梦）解耦，仅通过 State-Pull 只读状态契约通信 |

### 待确认（在 `S1/T01` 逐项定夺并回写）

| # | 问题 | 评审建议 | 备选方案 |
|---|---|---|---|
| 1 | 存量迁移 | 以物理表实际结构 + 现有源码对照生成差异清单，并为每模块建立第 1 次 `ACTIVE` 构建记录；对现场曾手工改表导致无对应源码的表标为“需人工核对”不强行反推 | 以现有任务绑定为准（不建议：现场物理表与绑定版本已漂移） |
| 2 | 版本号合并与发布定义 | 业务层与 UI 合并为单一逻辑版本号（提交即 +1），底层 `model_revision`/`implementation_revision` 列同步递增不删列；“发布定义”并入提交前需确认对资产目录/数据标准挂接的影响 | 保留两套版本号，仅取消关联与放行作用 |
| 3 | 谁能构建模块 | 模块（计划）负责人及拥有该模块维护权限者；涉 `RECREATE` 时必须经二次确认弹窗（展示清空重建表清单与大屏空窗提示） | 任何能提交子模型的人均可构建 |
| 4 | 哪些表允许增量 & 全量刷新方式 | 按 `S1/T01` 盘点数据量确定增量白名单（须满足明细层、业务键稳定、无删除三条件，并配定期全量校准）；同步评估大表 `INITIALIZE` 是否用 `TRUNCATE` 替代 `DELETE` 避免 WAL/表膨胀 | 全部全量 |
| 5 | 存量跨计划 `ref()` 与大包拆分 | 按盘点清单分类处理：① 公共基础维表提升至 ODS/公共基础只读层；② 业务紧耦合计划合并为一个模块；③ 像 `finance` 多业务线合包，确认按包保留单模块还是按业务线拆分模块 | 临时放行跨计划 `ref()`（不建议：破坏模块独立性） |
| 6 | 原“同步加工任务”与工作台入口 | 遵守 `AGENTS.md` 界面约束：建模工作台提供“编译”“构建模块”；调度计划页保留既有布局与入口，原“同步加工任务”位置改为模块构建号/状态/清单展示及跳转工作台构建引导 | 把“构建模块”按钮放在调度计划页原同步位置 |

---

## 七、Story 与 Task 拆分

共 **3 个 Story、9 个 Task**，关键路径：`S1/T01 → S1/T02 → S2/T01 → S2/T02 → S3/T02`。`S1/T03`、`S1/T04`、`S2/T03`、`S3/T01` 在 `S1/T02` 范围查询与三态快照接口就绪后可并行推进。

| Story | 目标与可验收结果 | Task 数 | 依赖 | 状态 |
|---|---|---|---|---|
| [S1 决策盘点、模型身份解耦与离线包接入](stories/S1-模型身份解耦与草稿提交/README.md) | 敲定 6 项决策并完成现网盘点；取消版本号关联与放行，建立三态快照、唯一模块范围查询、S17 对齐、存量迁移、正式离线 ZIP 包适配与轻量 SQL 自由导入 | 4 | 读 25.38/84.99 需用户授权 | `DRAFT` |
| [S2 模块隔离编译、全量构建与日常调度](stories/S2-模块编译构建与日常调度/README.md) | 交付临时 Schema 隔离编译与 `EXPLAIN`、原地全量构建与失败阻断状态机、对外 State-Pull 状态契约、Airflow 互斥排队与动态拉包、默认全量与范围补数 | 3 | S1 | `DRAFT` |
| [S3 工作台交互、独立试算与全流程验证](stories/S3-工作台试算与全流程验证/README.md) | 交付工作台草稿/提交/编译/构建/独立试算与结果对比界面（Chrome 95 兼容），并完成 `F8-AC01`～`F8-AC11` 本机与授权 ARM64 全流程验证 | 2 | S1、S2 接口与 F2 布局 | `DRAFT` |

---

## 八、联合验收标准

| 编号 | 场景 | 操作与可观察结果 | 对应 Task |
|---|---|---|---|
| `F8-AC01` | 草稿隔离与并发提交 | 两人并行修改同模块上下游各自草稿互不干扰；两人改同一子模型草稿互不覆盖，后提交者收到并发基线提示不静默覆盖；保存草稿不触发 `promoteToImplementation`、不改 PG 列注释；权限与 S17 单一写方不变 | `S1/T02`, `S3/T01` |
| `F8-AC02` | 模块归属与公共维表 | 每子模型仅属一个模块；跨业务模块 `ref()` 编译报错；模块读取公共基础只读维表（ODS/MDM 层）放行；同域两模块各自私有维表不撞 S17 写门禁且可并行构建、失败互不影响 | `S1/T02`, `S2/T01` |
| `F8-AC03` | 临时 Schema 隔离编译 | 上游删列/改类型后编译：在 `__dts_compile_*` 完成检查，PG 正式表零改动、无正式表排他锁，列出全部独立错误（模型/字段/SQL 位置）并对上游阻塞的下游标明阻塞源；临时 Schema 事后彻底清理；仅加列时编译通过 | `S2/T01` |
| `F8-AC04` | 全量构建与两类失败状态机 | 编译失败时维持原 `ACTIVE`，日常调度照常；构建执行中可查 `BUILDING`，`RECREATE` 前有二次确认；执行中途注入失败进入 `BUILD_FAILED` 并自动阻断日常调度，修复后重建无需手工清理即恢复 `ACTIVE` 并产出 `buildNo` 与构建清单 | `S2/T02`, `S2/T03` |
| `F8-AC05` | 数据结果一致性 | 覆盖第四节场景（改分类、删上游行、业务键变更、维度改名、含 `seed` 表）：构建结果与“空库按本次构建清单完整重建”逐行一致 | `S2/T02`, `S3/T02` |
| `F8-AC06` | 日常调度、Airflow 排队与范围补数 | 有草稿/未构建提交时日常调度照常按 `ACTIVE` 清单执行（Airflow 动态拉包，无需切换任务）；构建期间触发的定时任务排队等待而非直接 `FAILED`，构建成功后自动续跑；仅白名单大明细表允许增量；日期粒度不一致的范围补数被拒；ODS 缺数明确指出表名和批次 | `S2/T03` |
| `F8-AC07` | 离线 dbt 模型包导入 | 导入离线 ZIP 包至目标模块生成已提交快照，不覆盖未提交草稿、不自动改正式表；执行跨模块 `ref()` 与 S17 写方预检；用户在工作台手动编译并构建后生效 | `S1/T03`, `S3/T02` |
| `F8-AC08` | 独立试算与结果对比 | 无默认加工任务、未先构建时，对单子模型或整个模块（草稿或已提交）完成隔离试算（SQL 与可视化各一条路径），可与 PG 正式表做行数/度量合计/差异行对比；正式表、任务和生产批次零写入；缺数/超预算/超时/取消各具明确结果 | `S3/T01`, `S3/T02` |
| `F8-AC09` | 复现 S10DC-441、存量迁移与 F7 状态契约 | 用现场同等漂移态（明细物理表 V2、汇总 V1、任务绑 V1）执行幂等迁移，输出漂移与跨计划 `ref()` 清单并生成第 1 次构建记录；修正汇总提交后构建一次全部恢复；对外只读状态契约返回单调 `buildNo` 与 `isMutating`，满足 `V225-F7` 读取与并发感知 | `S1/T02`, `S2/T02`, `S3/T02` |
| `F8-AC10` | 权限、界面约束与 Chrome 95 | 仅决策 3 授权角色可执行模块构建；部门范围外模型按授权显示；保留原菜单与既有入口（不裁剪导航），编译/构建进度/清单/试算对比在 Chrome 95 可完整操作 | `S3/T01`, `S3/T02` |
| `F8-AC11` | 轻量 SQL 与极简压缩包自由导入 | 仅上传 1 个手写 `.sql`（无 `dbt_project.yml`/`manifest.json`/`schema.yml`）或仅含 `.sql` 的极简 `.zip`，能解析目标模块已有 `ref()` 与平台内置宏并落为当前用户私有草稿；可通过临时 Schema 编译自动反推列结构；不改动 PG 正式表；同名覆盖显式提示差异；含 DDL/DML 危险语句、越权或跨模块写方冲突被拒绝 | `S1/T04`, `S3/T01`, `S3/T02` |

---

## 九、四阶段状态

| 阶段 | 当前状态 | 说明 |
|---|---|---|
| 阶段 1：源码、本机测试与设计文档 | **规划定稿（`DRAFT`，待决策 1～6 确认）** | 源码核实与评审修订已完成；全部编码、PostgreSQL 17.6 集成测试、Airflow 排队测试与前端 Chrome 95 构建待执行 |
| 阶段 2：远程鲲鹏 `116.204.25.38` ARM64 正式构建与交付包 | **未执行** | 须在同一干净工作区 SHA 按 `imgversion.conf` 正式构建并核对镜像 ID 与校验和 |
| 阶段 3：`116.204.25.38:/data/dts-stack` 容器部署 | **未执行** | 须经用户确认后通过正式交付包升级部署 |
| 阶段 4：真实页面与业务联合验收 | **未执行** | 须在授权环境完成 `F8-AC01`～`F8-AC11` 实机与 Chrome 95 验收并归档证据 |

---

## 十、与其他 Feature 和旧设计文档的关系

- **复用与协作**：
  - [V225-F2](../F2-模型工作台界面优化与重构/README.md)：沿用同一模型工作台列表/详情布局与 Chrome 95 规范；
  - [V225-F7](../F7-PostgreSQL结果同步达梦/README.md)：通过 State-Pull 只读状态契约解耦，互不调用；
  - `v2.2.4` 历史底座：[S6 受控试算](../../../../../worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/stories/S6-受控试算与数据运行/README.md)、[S14 节点预览](../../../../../worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/stories/S14-受控节点预览与坏行定位/README.md)、[S17 运行账本与单一写方](../../../../../worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/stories/S17-模型控制面与运行账本解耦及物理表写所有权治理/README.md)。
- **旧设计文档取代标注（由 `S1/T01` 在原文标注“已由 `V225-F8` 取代”，保留原文）**：
  - [`implementation-version-isolation-20261116.md`](../../../../../worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/assets/implementation-version-isolation-20261116.md)
  - [`definition-to-job-design-20261116.md`](../../../../../worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/assets/definition-to-job-design-20261116.md)
  - [`implementation-job-scope-20261116.md`](../../../../../worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/assets/implementation-job-scope-20261116.md)
  - [`capability-and-design.md`](../../../../../worklog/v2.2.4/sprint-109-202611-protocol-ui-review/features/F3-数据建模完善与模块解耦/assets/capability-and-design.md)
