# 数据建模四态架构定稿（草稿 / 构建中 / 构建完成 / 构建失败）与同行评审指南（2026-11-19）

> **文档用途（方案定稿、同行评审指导与本机编码实现记录）**  
> 本文档记录 2026-11-19 与用户对齐并经外部同行评审确认后的**数据建模最终四态架构与版本管理方案**，以及本机 `v2.2.4` 代码落地与测试验证结果。  
> - 代码基线：设计基线为 `20dfafa8e`，纯构建四态和接入自动跟随实现提交为 `0e21afb64`。
> - **当前阶段状态**：**本机源码改造与单元/组件测试已完成**；包含该实现的 `fd3523ea6` 已完成 1120 正式镜像构建和归档核验。该批容器部署与真实页面验收仍待执行。
> - 前序过渡记录：[03-模型四态跨模块解耦与多人编辑/物理表协作专项 Review](03-four-state-and-multiuser-build-review-20261119.md)（其中关于“未导数/未跑数算未就绪”及“保留发布情况列显示已发布版本”的过渡规则，以本文档为准更新替代）。
> - 2026-12-04 后续规则见 [F3/S18](../features/F3-数据建模完善与模块解耦/stories/S18-模型变更联动与独立试算/README.md)。四态反映实际结构构建，依赖组合具备切换条件后任务才自动跟随。独立试算以所选模型版本和所需输入为准。

---

## 1. 一句话总纲与四态正式定义

**数据建模模块的四个状态（`ModelCurrentProgress.State`）只回答一件事：“当前这版模型设计，在目标环境把物理表建好了没有？”**

页面标签统一为 **草稿 / 构建中 / 构建完成 / 构建失败**（2026-11-19 用户确认）；后端枚举名 `NOT_READY / PROCESSING / READY / NEEDS_ATTENTION` 不改。本文及 Sprint 109 其他文档中出现的“未就绪 / 处理中 / 已就绪 / 需处理”，均按此对应为页面上的四个标签。

数据接入导没导数归「数据集成」展示，SQL 跑没跑数归「开发与运维（任务调度）」展示，质量合不合格归「质量中心」展示——不再反向改写模型的四个状态，也不再保留旧的“先建表、再点发布（`PUBLISHED`）”两段式状态。

| 状态枚举 | 页面标签 | 唯一业务含义 | 页面一句话文案（示例） | 底层物理表与外部模块行为 |
|---|---|---|---|---|
| `NOT_READY` | **草稿** | 当前设计的表结构或加工 SQL 尚未在目标环境构建 | • 从未建表：`草稿 · 待构建`<br>• 已有旧版表：`草稿 · r2 待构建（线上表 r1 生效中）`<br>• 只改加工 SQL：`草稿 · 加工 SQL 已修改，待构建` | 新模型尚无物理表；改稿模型保留原 `r1` 物理表不动，原接入任务与调度任务继续按 `r1` 读写 |
| `PROCESSING` | **构建中** | 当前设计正在创建或变更物理表结构 | `构建中 · 正在构建表结构` | 正在执行 DDL 与物理结构核验 |
| `READY` | **构建完成** | 当前设计的物理表/视图已创建并通过结构核验，加工 SQL 与最近一次成功构建一致 | `构建完成` | 物理表与当前设计一致；接入任务和调度已自动跟随到这次构建 |
| `NEEDS_ATTENTION` | **构建失败** | 本次建表/改表失败，或平台已记录的表结构异常（如 ODS 正在重建或已暂停） | • 无旧表：`构建失败 · 请查看原因`<br>• 有旧表：`构建失败 · 请查看原因（线上表 r1 仍可用）` | 失败的表保留原表和原数据，接入与调度继续按 `r1` 运行；同批已成功的表照常生效 |

“表结构异常”只依据平台自己的记录判断，列表加载不实时扫描数仓。有人直接在数仓删列、删表时，要到下一次预检、构建或接入写入时才会发现并提示。

---

## 2. 为什么要从上一轮过渡方案切到这一版？

在 `ef7292635` ～ `260480d14` 的过渡实现中，虽然去掉了独立的“定义发布”入口，但代码里还留着两处旧包袱，导致实际体验别扭：

1. **建好表还不算“已就绪”，跨模块耦合没真正断开**：
   - 现有 [ModelCurrentProgressResolver.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelCurrentProgressResolver.java) 里，ODS 模型建完表仍显示 `未就绪 · 尚未接入当前模型表`（必须等数据集成全量导完数才变 `已就绪`，接入报错还会把模型变成 `需处理`）；DWD/DWS/ADS 模型建完表仍显示 `未就绪 · 表结构已创建，尚未执行数据运行`。
   - 这导致建模列表每次加载都必须远程调用 `dts-ingestion` 并联查运行流水表，一旦外部服务慢或报错，建模页面就要跟着兜底。
2. **「构建」已经替代了「发布」，但页面和调度还卡着旧 `PUBLISHED`**：
   - 现在的构建弹窗 [ModelReleaseProgressDialog.tsx](../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelReleaseProgressDialog.tsx) 只有「创建表结构」，完成后状态是 `STRUCTURE_READY`，根本不再写旧的 `PUBLISHED` 事件。
   - 结果列表里的「发布情况」列（[ModelPublishedReleaseReadRepository.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/repository/modeling/ModelPublishedReleaseReadRepository.java)）对所有新构建的模型永远显示“未发布”——哪怕 `r1` 早已建好表在跑数，用户再编辑保存 `r2` 草稿时，页面上完全看不出“线上跑的是 `r1`、手里改的是 `r2`”。
   - 同时，运维「调度计划」（[PlanExecutionDeploymentRepository.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/repository/modeling/PlanExecutionDeploymentRepository.java)）还在只查 `status = 'PUBLISHED'`，新流程只做构建的模型在调度里反而选不到。

切到本文档的纯构建四态后，**模块边界、版本提示和调度准入一次全部理顺**。

---

## 3. 版本演进怎么管？（以“上次构建 `R1`，现在编辑 `R2` 草稿”为例）

全链路不加编辑锁、不设“发布”审批卡口，后台只维护两个现成指针：**当前设计修订（`headRevision`）** 与 **当前环境最近一次构建核验成功的版本（`deployedRevision`）**。

1. **创建 `R1` 草稿（未点构建）**：`head = r1, deployed = null` → 显示 **`未就绪 · 草稿待构建`**。
2. **对 `R1` 点「构建」并成功**：`head = r1, deployed = r1` → 显示 **`已就绪 · 构建完成`**。接入任务和调度任务绑定在 `r1` 物理版本上运行。
3. **打开模型继续编辑并保存为 `R2` 草稿**：`head = r2, deployed = r1` →
   - 判断是否需要构建时，比较的是当前设计与最近一次成功构建的**表结构指纹和加工内容**，不比修订号：
     - **只改说明（表说明、字段说明）**：表结构和加工 SQL 都没变，不需要构建，状态保持 **`构建完成`**。保存后只把字段说明同步为数仓字段注释（`COMMENT ON COLUMN`）；ODS 表的表注释里存有平台建表标记 `dts:ods:<审批ID>`，用于找回表的归属，因此**只同步字段注释，不改表注释**，表说明只在平台内显示。DWD/DWS/ADS 由 dbt 构建时按 `persist_docs` 照常写入说明。
     - **改了表结构**：状态变为 **`草稿 · r2 待构建（线上表 r1 生效中）`**。
     - **只改加工 SQL（含可视化页签的来源、字段对应、过滤、关联、聚合）**：模型修订不变、加工修订加 1，状态同样变为 **`草稿 · 加工 SQL 已修改，待构建`**。
   - **数仓物理表不动（仍是 `r1`）**，已绑定 `r1` 的数据集成任务与定时调度任务照常按 `r1` 读写，零中断。
4. **对 `R2` 点「构建」**：
   - 构建执行中 → **`构建中 · 正在构建表结构`**；
   - 若构建成功 → 物理表升级到 `r2`，`deployed` 切为 `r2`，状态变为 **`构建完成`**；同时该环境内**所有包含该模型的调度和绑定该表的接入任务从下一次执行起自动跟随这次构建**（见第 4.1、4.2 节）。对于构建重叠时的在途接入执行，按 PostgreSQL 物理表锁先后分两种确定结果：① 若在途 `r1` 已持有目标表写锁且在 `lock_timeout` 内完成提交，则 `r1` 按原版本跑完后再执行 `r2` 改表（若 `r1` 慢写超过 `lock_timeout`，`r2` 构建快速报锁冲突提示稍后重试，绝不中断正在写的 `r1`）；② 若 `r1` 尚在排队或灌装暂存表（未拿最终目标表锁）而用户已确认先把 `r2` 构建完：属兼容演进（如新增可空列）时在途 `r1` 按实际写入列列名继续成功提交；属破坏性删列/收窄且触及 `r1` 写入列时，在途 `r1` 在提交前校验干净中止回滚并提示目标表结构已变更，目标表数据零污染；
   - 若构建失败 → 失败的表保留原表和原数据（ODS 有损改表在单事务内回滚；DWD/DWS/ADS 由 dbt 逐表构建，失败表不替换原表），`deployed` 保持 `r1`，调度与接入不切换，状态变为 **`构建失败 · 请查看原因（线上表 r1 仍可用）`**。一批中部分成功时，只有成功的模型切换。
5. **想放弃 `R2` 草稿退回 `R1`**：在「版本记录」里选中 `r1` 点「基于此版本恢复为新草稿」，生成与 `r1` 内容一致的新修订 `r3`。若 `r3` 的表结构与加工 SQL 都和已构建的 `r1` 一致，按第 3 步规则直接显示 **`构建完成`**，无需再点构建；若此前 `r2` 已构建成功，则 `r3` 需要再点一次构建（表结构回到 `r1` 的样子），成功后调度与接入自动跟随 `r3`。

---

## 4. 跨模块解耦边界与 4 个关键衔接点

为防止把四态改纯后出现业务断链，以下 4 个跨模块衔接点须同步对齐：

### 4.1 数据建模 ↔ 数据集成（含旧表复用历史数据确认）
- **建模列表零远程依赖**：查询模型四态时不再请求 `dts-ingestion` 观测接口；`dts-ingestion` 超时或重启对建模列表与构建弹窗无任何影响。
- **接入任务自动跟随模型构建（2026-11-19 用户确认；执行启动拉取解耦）**：判断权在模型。为避免平台构建事务跨服务同步调用 `dts-ingestion` 造成反向耦合，建模构建成功只更新平台自身的已构建生效台账；`dts-ingestion` 在每次**启动新执行**时向平台拉取该模型在当前环境的最新成功构建版本（如 `r2`），校验实际写入列子集兼容后，将本次实际采用的 `r2` 快照（含 `modelRevision`、`candidateId`、`objectId`、`physicalVersion`）**冻结写入当次 `ingestion_execution` 执行记录**（若相对任务上次快照发生变化，顺带更新任务展示快照并记录前后版本与触发构建信息）。`AtomicModelRefreshService` 的 `prepare / commit / cleanup` 全程统一读取当次 `execution` 冻结的目标快照，不再在中途或 `cleanup` 时读取可变的 `task.destinationConfig.modelTarget`，防止运行期间版本演进触发 `MODEL_REFRESH_STAGE_COLLISION` 留下孤儿暂存表。
- **构建预检负责提前暴露不兼容**：因为改绑是自动的，构建预检必须列出会受影响的接入任务字段映射（如 R2 删掉了任务仍在写的列、新增了无默认值必填列），由用户当场决定修改映射或本次跳过该表；跳过的表不构建、不改绑。
- **删模型重导、复用非空旧 ODS 表的处理**：
  - 用户在构建弹窗确认复用原表并通过物理结构核验后，**模型四态直接变为 `已就绪（构建完成）`**，不再因为“历史数据未人工确认”把模型标成 `未就绪`。
  - 原表的 `modeling_ods_target.data_state = EXISTING_UNVERIFIED` 作为**独立数据确认属性**返回给构建弹窗与模型详情页，继续展示「原表已复用 · 历史数据待确认」提示条与「确认数据可用」按钮（空表仍拒绝人工确认）。

### 4.2 数据建模 ↔ 开发与运维（任务调度与运行计划）
- **建表不卡数据，跑数才查数据**：
  - 点击「构建」创建下游 `DWD/DWS/ADS` 表结构时，只要求上游物理表已存在且字段匹配，**不要求上游表里已经有数据**（0 行空表同样允许建好整条链的表结构并全部达到 `已就绪`）。
  - 真正到「开发与运维 → 调度计划」生成「运行计划」执行数据计算时，才由运行预检核对上游表是否有已提交接入批次或已确认历史数据（核验基准取已构建生效版本 `r1`，不被 `r2` 新草稿打断）。
- **调度部署准入从旧 `PUBLISHED` 改为“已构建完成”**：
  - `PlanExecutionDeploymentRepository` 查询可部署模型时，改为读取该环境最近一次构建核验完成的候选记录（`STRUCTURE_READY`，同时兼容历史遗留的 `PUBLISHED` 记录），无需再走已废弃的候选单“发布”步骤。
- **调度自动跟随模型构建（2026-11-19 用户确认）**：调度只负责执行，不判断版本。某模型在某环境构建成功后，该环境所有包含它的调度条目自动换成这次构建的模型修订与加工修订；正在运行的那次按原版本跑完，下一次运行起用新版本。每次切换记录调度、前后版本、触发的构建与操作人，供审计追溯。
  - 现有调度条目上的版本字段（`published_release_id`、`definition_publication_id`）指向发布记录，需改为指向构建记录并迁移存量数据；T07 的“查看调度范围”弹窗改为显示当前跟随的构建版本。
  - 构建预检必须列出会受影响的下游模型：如 R2 删掉了下游 SQL 仍在使用的列，用户当场决定一起修改下游或本次跳过，避免调度切换后下游下一次运行失败。

### 4.3 数据建模 ↔ 质量中心 & 资产目录
- 质量检测按物理表与数据批次独立运行，检测失败只在质量中心和详情面板呈现，不改模型四态。
- 资产目录异步登记与准入同样认已构建完成的物理版本（兼容历史 `PUBLISHED`），登记失败不回退模型的 `已就绪` 状态。

### 4.4 工作台界面收敛（与 F4 对齐）
- **去掉旧「发布情况（未发布/已发布）」列**：前端最后一处发布调用已在 `1f90957c1`（2026-11-17）移除，新模型不会再产生 `PUBLISHED`，该列对新模型永远显示“未发布”。列表不再保留这一列；线上版本与当前草稿的差异统一由 `草稿` 状态的提示语表达，T07 加在详情页标题旁的 `ModelPublishedRevisionHint` 同步改为“线上表 rN 生效中”。
- **解除历史 `PUBLISHED` 模型的只读锁**：列表行按钮对所有有维护权限的正式模型（`compatibilityMode === "CANONICAL"`）统一开放「编辑」（不再要求 `model.status === "DRAFT"`），保存后直接生成下一版草稿修订。后端现有“派生”（`createDraftFromPublished`）本来就是同一模型 ID、修订号加 1、状态改回草稿，前端在模型为 `PUBLISHED` 时直接走这条路径即可，不影响逆向导入。`DRAFT / PUBLISHED` 今后只对历史模型有意义，页面不再展示。
- **详情页承接跨模块事实**：需要查看关联接入任务或最近数据运行记录时，在模型详情页的各环节记录面板（`ModelModuleFactsPanel`）按需查看，不在列表行状态里混排。

---

## 5. 多人编辑与物理表协作规则（保留已验证机制）

本部分在首轮改造（`ef7292635`）中已实现并通过测试，继续保留不变：
1. **多人编辑不加锁**：两人同时打开 `r5` 编辑，后保存者通过 `expectedRevision + expectedChecksum` 数据库 CAS 校验收到 `409` 冲突提示，不静默覆盖前人修改。
2. **预检到点击构建防版本漂移（`expectedVersions`）**：构建请求携带预检时看到的设计与加工修订；若点击构建前别人刚保存了 `r6`，后端返回 `409 MODEL_BUILD_PREVIEW_VERSION_CHANGED` 及变化模型列表，前端只局部刷新变化表供当前用户重新核对，未变化表的确认与跳过选择原样保留。
3. **逐表「本次跳过（`SKIP`）」**：批量构建中某张存量旧表或待决 ODS 表暂不想处理时，可直接勾选「本次跳过」，系统仅跳过该表及依赖它的下游模型并说明原因，其余独立模型照常建表。
4. **同表唯一维护方与单事务有损变更**：多模型指向同一张 ODS 表时任一时刻只选一个结构维护方；删列/缩窄类型经有权限用户确认后，在 PostgreSQL 单事务受控锁超时内完成备份与 `ALTER TABLE`，报错或超时原子回滚，原物理表 `OID` 与已写入数据完整保留。
   - 规模限制：备份是锁表后全表复制，当前语句超时 30 秒（`OdsTargetSchemaInspector`）。千万行级表大概率超时失败，期间接入写入最多被挡 30 秒；须按 F2 预算 N14 在真实规模上实测，并补充 `_dts_ods_backup_*` 备份表的清理规则。

---

## 6. 第二步代码改造范围清单（供开发与 Code Review 对账）

待本方案评审通过后，代码层按以下最小闭环修改：

| 模块 | 目标文件 | 计划改动点 |
|---|---|---|
| 建模四态计算 | [ModelCurrentProgressResolver.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelCurrentProgressResolver.java)<br>[ModelCurrentProgressQueryService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelCurrentProgressQueryService.java) | 移除四态查询对 `dts-ingestion` 观测和 `currentRuns` 运行流水的耦合依赖；严格按当前修订构建状态 + 已生效物理构建版本（`deployedRevision`）输出四态与“线上表 `rN` 生效中/仍可用”说明 |
| 构建进度与旧表数据确认 | [ModelReleaseProgressService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelReleaseProgressService.java)<br>[ModelReleaseProgressDialog.tsx](../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelReleaseProgressDialog.tsx) | 将复用非空旧 ODS 表的“历史数据待确认”拆为独立字段（如 `historyConfirmationRequired`），使模型显示 `已就绪` 的同时，弹窗与详情仍正常渲染 `<OdsHistoricalDataConfirmation>` 确认入口 |
| 调度与资产准入 | [PlanExecutionDeploymentRepository.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/repository/modeling/PlanExecutionDeploymentRepository.java)<br>[PlanExecutionDeploymentService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/PlanExecutionDeploymentService.java) | 可部署模型范围支持已构建核验通过的 `STRUCTURE_READY` 候选记录（兼容历史 `PUBLISHED`），不再因缺少旧“发布”动作卡住新模型进调度 |
| 是否需要构建的判断 | [ModelCurrentProgressQueryService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelCurrentProgressQueryService.java)<br>[ModelSpecApplicationService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelSpecApplicationService.java) | 按表结构指纹与加工内容（`implementation_revision`/校验和）对比最近一次成功构建，不比修订号；只改说明时保持“构建完成”，并只同步字段注释（ODS 不改表注释，保留 `dts:ods:` 建表标记） |
| 调度与接入自动跟随 | [PlanExecutionDeploymentRepository.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/repository/modeling/PlanExecutionDeploymentRepository.java)<br>[ModelIngestionTargetService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelIngestionTargetService.java)<br>[ModelStructureBuildService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelStructureBuildService.java) | 构建成功后在同一环境自动切换调度条目与接入写入目标并记录切换；调度条目版本字段改指构建记录并迁移存量；构建预检列出受影响的下游模型与接入映射 |
| 历史模型编辑衔接 | [ModelSpecApplicationService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelSpecApplicationService.java)<br>[ModelWorkbenchCatalogList.tsx](../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWorkbenchCatalogList.tsx) | 放开历史 `PUBLISHED` 正式模型直接编辑保存为新 `DRAFT` 修订；列表去掉遗留「发布情况」列，编辑页标题旁提示同步改为显示 `线上表 rN 生效中` |

---

## 7. 同行评审指导清单（请 Reviewer 重点核对以下 5 项）

审阅本文档及关联 Sprint 109 Feature 时，请重点评估并反馈以下 5 个问题：

1. **四态职责纯化**：模型列表的四个状态只反映“当前设计有没有建好物理表”，不再因为“还没配接入导数”或“还没跑调度任务”把建好表的模型标成「未就绪」，导数和跑数各自回「数据集成」「任务调度」（及模型详情面板）查看——是否符合日常建模与运维协作习惯？
2. **草稿与线上表并存展示**：`R1` 已构建完成后，继续编辑保存 `R2` 草稿时，去掉原「发布情况」列，直接在状态列显示 **`未就绪 · 草稿 r2 待构建（线上表 r1 生效中）`**（编辑页顶部同步提示）——信息是否足够直观，是否还需要单独保留一列版本列？
3. **调度部署准入切换**：运维「调度计划」直接消费已构建完成（`STRUCTURE_READY`）的模型部署任务，彻底取消建表之后的二次“候选单发布”动作——是否有任何现场管控或审计场景仍要求保留独立的人工“发布”卡口？
4. **存量历史模型直接编辑**：线上现有的历史 `PUBLISHED` 模型放开直接点「编辑」保存为新草稿修订（原已构建表和运行中任务不受影响），不再强制走“克隆/派生”——是否会影响逆向导入或其他已有引用？
5. **复用旧表的数据确认位置**：删模型重导并确认复用非空旧 ODS 表后，模型本身直接标为 `已就绪（构建完成）`，“确认历史数据可供下游跑数”作为独立提示保留在构建弹窗/详情页并在下游运行计划预检时兜底——这条操作路径是否顺畅无死角？

---

## 8. 2026-11-19 用户补充决定

| 事项 | 决定 |
|---|---|
| 页面标签 | 草稿、构建中、构建完成、构建失败；后端枚举不改 |
| 只改说明 | 不重新构建，只同步字段注释；ODS 表不改表注释 |
| 只改加工 SQL | 算作待构建，显示“草稿 · 加工 SQL 已修改，待构建” |
| R2 构建成功后的调度 | 自动切换到 R2，调度只是执行者，判断权在模型 |
| 接入任务 | 同样自动改绑到最近一次成功构建，不再要求人工改绑 |

第 7 节第 1～4 问据此已有结论；第 5 问（复用旧表的数据确认）仍按第 4.1、4.2 节执行，联合验收必须严格按 **「复用非空旧 ODS 表（显示构建完成）→ 保持『历史数据待确认』不点确认 → 先构建下游表成功 → 发起下游跑数时获得待确认提示 → 在详情/构建页点确认 → 再次发起下游跑数通过」** 的顺序实测，确保建下游表不会被误拦截。

## 9. 验证状态声明

- **源码/测试**：**已完成（本机 `v2.2.4`）**。
  - `dts-platform`：Spotless 格式检查（2,737 文件）通过；建模四态、结构指纹、列注释同步、下游影响预检、直接编辑历史 `PUBLISHED`、调度准入与自动跟随、内部接入目标解析及服务鉴权共 21 个测试类 **329 项单元测试全部通过**。
  - `dts-ingestion`：拉取式 `modelTarget` 自动跟随、独立修订封存、变更日志审计、全量暂存表冻结修订清理与列交集校验共 8 个测试类 **64 项单元测试全部通过**。
  - `dts-platform-webapp`：四态标签（`草稿 / 构建中 / 构建完成 / 构建失败`）、列表列收敛、历史数据确认独立渲染与调度范围展示共 6 个 Vitest 测试文件 **59 项前端组件测试 + 源码契约测试全部通过**。
  - 注：需真实 PostgreSQL / Testcontainers 的集成测试与跨服务并发重叠用例待远程鲲鹏环境联调执行。
- **正式构建/交付包**：`fd3523ea6` 正式 ARM64 镜像和归档已核验，见 [1120 镜像清单](../../s10/20261120-disc-images.json)。
- **容器部署**：`NOT_RUN`（待用户确认后部署）。
- **真实页面验收**：`NOT_RUN`。
