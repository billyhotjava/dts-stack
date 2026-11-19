# Sprint 109 模型四态跨模块解耦与多人编辑/物理表协作专项 Review（2026-11-19）

> **架构更新提示（2026-11-19 晚）**：本文保留多人构建防漂移（`expectedVersions`）、逐表跳过（`SKIP`）及 `ef7292635` / `aa99a7f44` / `260480d14` 的实现与测试记录；但其中关于“未导数/未跑数算未就绪”以及“保留发布情况列显示已发布版本”的过渡规则，已统一简化升级为**纯构建四态（未就绪=草稿、处理中=正在构建、已就绪=构建完成、需处理=构建错误）**。同行评审请直接以最新 **[04-数据建模四态架构定稿与同行评审指南](04-four-state-pure-build-architecture-and-review-guide-20261119.md)** 为准。

第 1～5 节保留实现前的分析和验收设计。首轮实际测试与部署结果见第 6、7 节，过渡复核修正见第 8 节。

- 代码与文档核对基线：`v2.2.4 @ 765eecd8dd3f0a0a4ea71a3f284fbf22580f3c5d`（含 `05d46341e` 模型四态与下游旧表复用收口提交）
- 关联范围：[F2/S12 接入独立与跨模块状态协作](../features/F2-数据集成完善与稳定性治理/stories/S12-接入独立与跨模块状态协作/README.md)、[F3 数据建模完善与模块解耦](../features/F3-数据建模完善与模块解耦/README.md)、[F4 模型工作台界面优化与重构](../features/F4-模型工作台界面优化与重构/README.md)、[2026-11-18 四态与历史流程复核](../it/f3-modeling/four-state-legacy-flow-review-20261118.md)
- 所属 Sprint：[Sprint 109 主文档](../README.md)

## 1. 评审目标与总体结论

本次专项复核聚焦两个核心问题：
1. **模型四态与跨模块解耦**：现有的 4 个模型状态（`NOT_READY` 未就绪、`PROCESSING` 处理中、`READY` 已就绪、`NEEDS_ATTENTION` 需处理）与数据集成、加工运行、质量、资产目录之间的耦合是否已真正解开；
2. **多人修改模型与物理表的关系**：多人并发修改设计、预检与建表改表交错时，是否足够简单、不阻塞无关工作，并把最终控制权明确交还给用户，不在代码里硬塞编辑锁、串行审批或整批一刀切拦截。

**总体结论：四态模型与多人乐观并发机制应当保留，无需恢复已删除的独立定义发布/结构变更计划旧链路，也无需新增第 5 种状态或编辑占锁。** Sprint 109 已经把“保存模型设计”与“变更物理表/触发计算”拆开，但跨模块与多人协作边界上仍存在 **4 处具体缺口（1 项 P1 + 3 项 P2）及 3 个相关场景**，核心风险是“用户预检看的是 `r5`，别人刚保存了 `r6`，点击构建时却可能静默按 `r6` 建表”，以及“保存 `r2` 草稿或接入瞬时不可读污染线上 `r1` 与无关模型的四态展示”。

---

## 2. 已验证成立、继续保留的设计基线

初评时，`v2.2.4` 已实现以下行为。

1. **设计保存与物理变更分离**：保存模型设计仅写入 `modeling_model_spec` 新修订快照，不触发 DDL、不自动发起模型试算；结构构建仅落物理表与结构观测，数据计算由独立运行计划触发；质量检测与资产目录登记异步消费物理/数据回执，不反向锁死模型主状态。
2. **同模型多人编辑乐观防覆盖（无编辑锁）**：打开编辑器不加锁；保存时前后端均核验打开时的 `expectedRevision` 与 `expectedChecksum`（[ModelSpecApplicationService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelSpecApplicationService.java) + [ModelSpecRepository.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/repository/modeling/ModelSpecRepository.java) `WHERE revision = :expectedRevision AND current_checksum = :expectedChecksum`），两人同时改 `r5` 时后提交者收到 `409 MODEL_SPEC_REVISION_CONFLICT`，不会静默覆盖前人修改。
3. **同张物理表多模型引用的唯一维护方约束**：多个 ODS 模型指向同一物理表时，构建预检按物理目标聚合展示，强制“同一时刻最多选定一个结构维护方”，其余兼容模型自动转为 `OBSERVE` 登记核验观测，不兼容模型及其下游依赖已具备 `SKIPPED` 传递跳过能力（[ModelStructureBuildService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelStructureBuildService.java)）。

---

## 3. 发现的问题、相关源码与处理办法

### 3.1 汇总清单

| 优先级 | 问题场景与当前行为 | 关键源码定位 | 处理办法 | 承接 Task |
|---|---|---|---|---|
| **P1** | **甲预检 `r5`，乙保存 `r6`，甲点构建可能静默按 `r6` 建表。** 前端构建请求只传 `modelSpecIds`（及部分表的复用/ODS 选择），后端执行时重新解析当前最新头修订。对尚无物理表的新建下游模型（`CREATE`）、`KEEP` 模型，以及未显式传 `odsSelections` 走服务端默认决策的 ODS 表，均未校验甲预检时看到的设计与加工修订。 | [ModelReleaseProgressDialog.tsx](../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelReleaseProgressDialog.tsx) `L227-L230, L272-L277`<br>[ModelStructureBuildService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelStructureBuildService.java) `L181-L209` | 构建请求带上预检快照的 `expectedVersions`（`modelSpecId` + `revision` + `implementationRevision`，含纳入构建的上游）并由前端显式提交已解析的 ODS 默认选择。乙始终可自由保存 `r6`；版本变化时后端返回 `409` 及变化模型列表，前端只局部刷新变化表请甲核对（或选“本次跳过”），其余表原选择保留。 | F3/S4/T01<br>F3/S4/T02<br>F4/S3/T03 |
| **P2** | **线上仍用 `r1` 正常接入，乙仅保存 `r2` 草稿，页面四态与下游预检误判未就绪。** 接入写入按已生效发布单和物理对象核验可继续写 `r1`；但四态观测查询与运行预检 `unconfirmedIngestion` 硬编码对比可变头修订 `s.revision / i.implementation_revision`，导致正常运行的 `r1` 模型掉为 `NEEDS_ATTENTION`（结构未就绪/绑定失效）并阻断下游取数预检。 | [ModelProgressObservationRepository.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/repository/modeling/ModelProgressObservationRepository.java) `L66-L67, L118-L120, L129-L136`<br>[OdsPreparationRepository.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/repository/modeling/OdsPreparationRepository.java) `L148-L152`<br>[ModelCurrentProgressQueryService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelCurrentProgressQueryService.java) `L104-L105` | 四态计算、ODS 就绪批次核验及下游最近运行查询统一按当前环境**生效的已部署物理版本**判定，保持 `r1` 正常就绪状态与可运行性；草稿阶段继续使用原接入绑定。发布情况列与详情标题按实际发布单显示版本差异，见 [F4/S3/T07](../features/F4-模型工作台界面优化与重构/stories/S3-批量选择与批量操作/T07-去掉定义发布入口与旧链路.md)。 | F3/S7/T01<br>F3/S7/T02<br>F2/S12/T02 |
| **P2** | **接入服务暂时不可读时，同页无关模型也被整批标为“需处理”。** `ModelCurrentProgressResolver` 本已优先看模型自身结构与运行结果，但外层批量查询把 `dts-ingestion` HTTP 调用包在整批 `catch (RestClientException)` 中，一次超时即让本批全部模型返回 `MODEL_PROGRESS_READ_FAILED`。 | [ModelCurrentProgressQueryService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelCurrentProgressQueryService.java) `L53-L59, L96-L101`<br>[ModelCurrentProgressResolver.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelCurrentProgressResolver.java) `L74-L82` | 本批无 ODS 观测需求时不调接入接口；局部捕获 `observations(...)` 的 `RestClientException`，仅对 ODS 模型及确实等待该未读接入输入的下游模型标记 `sourceReadFailed = true`（提示“接入状态暂不可读”），其余有独立结构和运行结果的模型照常展示。 | F3/S7/T01<br>F3/S7/T02<br>F2/S12/T03 |
| **P2** | **批量构建中单张旧表或待决 ODS 表暂不想处理时，整批独立表无法提交。** 下游存量表未勾选复用或存在结构差异（`REBUILD`），以及需显式选择的 ODS 表尚未拍板时，前后端直接中止整批提交，缺少逐表跳过出口。 | [ModelReleaseProgressDialog.tsx](../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelReleaseProgressDialog.tsx) `L235-L242, L254-L261`<br>[ModelStructureBuildService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelStructureBuildService.java) `L234-L238, L259-L267, L303-L309` | 在构建确认框为“下游存量/冲突表”与“需显式选择的 ODS 表”统一提供 **“本次跳过（`SKIP`）”**；后端将其并入既有 `skipped` 依赖传播循环，列明该表及依赖它的下游跳过原因，同批其余独立表继续构建，用户稍后可单独回来处理。 | F3/S4/T01<br>F3/S4/T02<br>F4/S3/T03 |

---

### 3.2 逐项技术细节与边界核对

#### （1）P1：预检快照修订锁定（`expectedVersions`）与局部刷新
- **原因**：
  1. 用户甲点击“检查模型”拿到预检快照 `snapshot`（模型 M 处于设计 `r5`、加工实现 `impl_r3`）；若甲未点“检查模型”直接点“创建表结构”，`ModelReleaseProgressDialog.tsx:227-230` 甚至会在 `build()` 内部隐式拉取最新检查结果并直接往下走，用户完全没机会肉眼审阅刚刚变化的新字段。
  2. 用户乙在另一会话保存模型 M 为 `r6`（`impl_r4`）。
  3. 甲点击“创建表结构”时，`startReleaseProgressBuild` 请求体仅包含 `{ environment, modelSpecIds, odsSelections?, reuseTargets? }`。对于尚无物理表的新建下游模型（`TargetAction.CREATE`，无 `reuseTarget`）以及已满足现有结构被判为 `KEEP` 的模型，请求中没有任何版本基线；`ModelStructureBuildService.java:181` 重新调用 `dependencies.resolvePlan(...)` 读取最新 `r6` 生成候选单与 DDL。
  4. **同样受影响的场景**：当本批 ODS 目标全部命中默认决策（如新建缺失表或满足默认复用条件）导致前端未传非空 `odsSelections` 时，`ModelStructureBuildService.java:204-209` 会基于刚重读的 `r6` 自动填充 `decisions`，使 ODS 表也绕过 `r5` 版本核验直接按 `r6` 建表。
- **处理规则**：
  - 未完成首次预检展示前，“创建表结构”按钮应先展示预检结果供用户过目，或明确分步确认，不在后台静默代跑预检后直接建表。
  - `StructureBuildCommand` 新增 `expectedVersions: List<ExpectedModelVersion>`（字段：`modelSpecId`、`revision`、`implementationRevision`），覆盖预检快照中的全部目标模型（含 `WITH_MISSING_UPSTREAMS` 自动纳入的上游构建项）；前端同时显式回传每张受检 ODS 表的决策与 `baseline`，移除服务端空列表自动取最新修订默认值的隐式分支。
  - 后端在 `lockPlanForCandidate` 后核对每个非 `SKIP` 模型的当前修订与 `expectedVersions`：若不一致，抛出 `409 MODEL_BUILD_PREVIEW_VERSION_CHANGED`（附 `changedModelSpecIds`）。前端捕获后仅刷新变化行的预检摘要与待确认项，保留未变化表已勾选的复用/归属/跳过选择。乙可在甲检查物理表期间继续编辑和保存。

#### （2）P2：已生效物理版本与当前设计草稿分离（四态及运行预检）
- **原因**：
  - 接入侧 [ModelTargetGuard.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ModelTargetGuard.java) 校验的是绑定对应的候选发布单状态与物理表 `objectId`/列子集兼容，因此乙保存 `r2` 草稿后，绑定 `r1` 的接入任务依然正常写入。
  - 但平台侧存在三处读取将“当前健康度”绑死在可变头修订 `modeling_model_spec.revision` 上：
    1. `ModelProgressObservationRepository.java:66-67, 118-120, 129-136`：`current_structure` 要求 `i.model_revision = s.revision` 且候选单 `ce.revision = s.revision`，`pin(binding)` 要求接入绑定 JSON 内的 `modelRevision` 等于当前头 `s.revision`；
    2. `OdsPreparationRepository.java:148-152`：`unconfirmedIngestion(...)` 同样要求 `batch.binding->>'modelRevision' = s.revision::text`，否则将已就绪 ODS 目标视为未确认接入（`WAITING_INGESTION`），直接在下游生成运行计划时报错拦截；
    3. `ModelCurrentProgressQueryService.java:104-105`：拉取下游模型 `moduleFacts.currentRuns(...)` 时传入的是头修订 `root.revision()`、头校验和 `root.checksum()`，导致乙仅保存下游模型 `r2` 草稿、尚未重跑时，列表上看不到线上 `r1` 正在生效的成功运行状态。
- **处理规则**：
  - 模型在指定 `environment` 下的生效基准版本，取该环境最近一次结构/发布已生效的候选条目版本（若该模型从未在该环境构建生效，才回退到当前头修订展示“尚未创建表结构”）。
  - `ModelProgressObservationRepository`、`OdsPreparationRepository.unconfirmedIngestion` 与 `ModelCurrentProgressQueryService` 统一按该环境**生效版本**核验 `current_structure`、`current_binding`、`READY_INGESTED` 证据和最近运行事实。
  - 只保存草稿时继续显示生效版本的运行结果。一旦当前修订开始构建或运行，状态显示本次进度。版本差异按发布记录显示在发布情况列和详情标题旁。

#### （3）P2：接入事实读取异常的细粒度故障隔离
- **原因**：
  - `ModelCurrentProgressResolver.java:59-85` 的领域状态机本身是解耦的：下游模型若自身表结构未建则返回 `NOT_READY`，自身最近运行为 `RUNNING / FAILED / SUCCEEDED` 则直接返回 `PROCESSING / NEEDS_ATTENTION / READY`，只有当下游处于“表已建、尚无成功运行、正在等待上游 ODS 数据”时，才会检查 `sourceReadFailed`。
  - 问题出在应用服务层 `ModelCurrentProgressQueryService.java:53-59`：一次请求查询同页多个模型时，`observations.observations(...)` 抛出的 `RestClientException` 被最外层 `try-catch` 兜住，直接把 `requests` 里所有模型一律替换为 `MODEL_PROGRESS_READ_FAILED`。
- **处理规则**：
  - 当 `odsIds.isEmpty()` 时直接跳过 `observations.observations(...)` 远程调用；
  - 将 `observations.observations(...)` 单独包裹 `try-catch (RestClientException)`：异常时记一条带环境与 `odsIds.size()` 的 `WARN` 日志，将该环境的接入观测记为“来源不可读”标记，继续执行本地数据库中的下游结构与 `currentRuns` 查询；
  - 组装逐模型结果时，仅对 `root.ods() == true` 或 `!request.waitingFor().isEmpty()` 且命中不可读来源的模型传入 `sourceReadFailed = true`（复核后的提示为“未就绪 · 接入状态暂不可读，请稍后刷新”，对应 `MODEL_ODS_SOURCE_UNAVAILABLE`）；其余模型按自身本地事实正常返回四态。本地数据库 `DataAccessException` 仍保留原错误处理。

#### （4）P2：批量构建中的逐表“本次跳过（`SKIP`）”
- **原因**：
  - `ModelStructureBuildService.java:259-267` 已经实现了基于 `skipped` 映射的 DAG 下游传递跳过与逐表原因汇总（返回 `TargetAction.SKIPPED`，前端 `ModelReleaseProgressDialog.tsx:281-286` 也已支持展示已跳过模型及原因）。
  - 但目前只有“同一 ODS 表存在多模型不兼容定义时的落选方”能进入 `skipped`；对于 ① 下游已存在旧表但用户暂不想勾选复用或字段有差异需后续处理（`reuseTarget` 未确认 / `TargetAction.REBUILD`），以及 ② ODS 预检要求显式选择（`explicitChoiceRequired`）但用户本轮暂不处理或无跨部门授权的表，前后端均强制整批阻断。
- **处理规则**：
  - 前端在 `ModelReleaseProgressDialog` 中：
    - 对带 `reuseTarget` 或 `REBUILD` 提示的下游表提供显式二选一/勾选之外的“本次跳过”选择；
    - 对需显式决策的 ODS 表下拉选项统一增加 `SKIP`（“本次跳过，稍后处理”）。
  - 后端在 `ModelStructureBuildService` 中接受 `SKIP` 选择，在进入 `problems`、`ods.blockers` 与 `unsafe (TargetAction.REBUILD)` 拦截检查之前，先将用户显式跳过的 `modelSpecId` 写入 `skipped`（原因记为“用户选择本次跳过”），复用第 `259-267` 行的循环自动将其下游依赖一并归入 `skipped`（原因记为“等待上游模型：`<name>`”）。若全部选中模型均被跳过，则不创建空候选单，直接返回各表跳过明细。

---

## 4. 优先验收场景：双人交错编辑、接入续写与局部构建验收（`TC-F3-COLLAB-01`）

登录后的双人业务验收使用以下一条端到端双人场景串联验收（同时覆盖 [TC-F2-29](../it/f2-data-integration/README.md)、[TC-F2-48](../it/f2-data-integration/README.md) 与 [TC-S10-T01](../features/F3-数据建模完善与模块解耦/stories/S10-分层验证与联合验收/T01-验证状态契约版本并发与权限.md) 的关键交集）：

1. **前置基线**：同一规划下有已上线生效的 `ODS_A (r1)` → `DWD_A (r5)`，以及相互独立的 `DWD_B (r1)` 和已有历史旧表的 `DWS_OLD (r1)`；绑定 `ODS_A (r1)` 的接入任务正常写入首批数据，工作台列表四态显示 `ODS_A`、`DWD_A` 均为“已就绪”。
2. **草稿隔离与持续写入核验**：
   - 会话乙打开 `ODS_A` 修改字段描述或新增草稿字段保存为 `r2`（不构建部署）；
   - 触发原 `r1` 接入任务再次写入一批数据：验证写入成功、行数累加；
   - 刷新工作台列表与 `DWD_A` 运行计划预检：验证 `ODS_A` 四态仍为“已就绪”、状态列只显示进度；若 r1 已发布，发布情况列显示“当前设计 r2，已发布 r1”，`DWD_A` 运行预检不被 `unconfirmedIngestion` 误拦。
3. **预检后他人改模型（Preview-to-Build 防漂移）与局部跳过核验**：
   - 会话甲勾选新建下游 `DWS_A (r5)`、独立新模型 `DWD_B (r1)` 与存量旧表模型 `DWS_OLD (r1)`，打开构建弹窗完成预检；
   - 甲点击构建前，会话乙将 `DWS_A` 新增一个计算字段并保存为 `r6`（验证乙保存无锁、立即成功）；
   - 会话甲在弹窗中将暂不处理的 `DWS_OLD` 选为“本次跳过”，其余保持原状并点击“创建表结构”：
     - 验证第一次提交被 `409` 拦截并准确指出仅 `DWS_A` 版本已由 `r5` 变为 `r6`，不会静默按 `r6` 建表；同时 `DWD_B` 与 `DWS_OLD`（“本次跳过”）的原选择保留；
     - 甲核对刷新后的 `DWS_A (r6)` 字段差异（既可确认按 `r6` 构建，也可将 `DWS_A` 改为“本次跳过”），再次点击提交：验证 `DWD_B`（及确认后的 `DWS_A`）建表成功，`DWS_OLD` 及其下游明确列为“本次跳过”且原物理表 `OID` 与数据零改动。
   - 在同一环境查看当前修订从建表中到失败的过程，再单独验证建表成功后数据运行失败的情况。列表和构建弹窗应分别显示“处理中”“需处理”“需处理”。记录新修订的构建和运行 ID；详情标题和发布情况列仍取最近已发布版本。
4. **接入读取故障隔离核验**：
   - 在隔离验证环境模拟 `dts-ingestion` 观测接口超时/不可达，刷新同一列表页：验证已有独立成功运行记录的 `DWD_A` 仍显示“已就绪”，仅建表的 `DWD_B` 仍提示“尚未执行数据运行”，仅 `ODS_A` 及正在等待未读接入输入的模型提示“接入状态暂不可读”。

---

## 5. 初次只读评审的验证范围

- **源码/测试**：`NOT_RUN`（初评仅核对了 `765eecd8d` 的源码和工作记录）。
- **正式构建/交付包**：`NOT_RUN`。
- **容器部署**：`NOT_RUN`。
- **真实页面验收**：`NOT_RUN`。


## 6. 本轮实现与本机验证（2026-11-19）

- 工作台的构建进度和直接建表入口都接收预检中的设计修订、加工修订、旧表复用确认、ODS 维护方选择和本次跳过项。第一次点击展示预检。用户确认后，服务先检查物理表，再在登记候选单的事务中复核版本。发生并发修改会返回 `409 MODEL_BUILD_PREVIEW_VERSION_CHANGED` 和变化的模型 ID。工作台重新预检，标出变化的修订，保留其余表的确认和跳过选择。
- 跳过采用统一的逐模型选择。工作台同时显示随上游跳过的模型。服务按依赖传播跳过，独立模型继续，全部跳过时返回明细。复用已有表仍需用户确认对应物理基线。
- 四态按目标环境和执行目标的逐模型构建证据、物理对象、接入回执及运行记录计算。首轮实现在状态提示中附加了设计和物理版本；第 8 节记录了复核后的显示规则。部分构建失败时，仅有独立物理核验记录的成功表能够沿用回执。接入状态读取失败只影响依赖该事实的模型。手动选择的 SQL 上游版本在保存含动态引用的草稿时继续保留。
- 数据库回归使用独立 PostgreSQL 测试库，覆盖双连接交错保存、草稿变更后的接入回执、目标环境隔离和部分成功的物理核验。浏览器回归使用模拟 API，在普通 HTTP 的 Chromium 95 上以 1366 和 390 像素宽度运行构建入口。首轮 ARM64 构建和容器部署结果见第 7 节。第 4 节的双人整栈接入写入和登录后的页面验收仍待执行。
- 本机通过 16 组后端测试，共 243 项，失败、错误及跳过均为 0。前端 4 组共 21 项、Chromium 95 浏览器 2 项及前端兼容构建通过。

## 7. 鲲鹏编译与容器重建（2026-11-19）

- 建模修复提交为 `ef72926359478bbe90db5ebbc7780fb2dbe5af0f`。首次正式打包触发分支已有的产品共享服务 Modernizer 检查，4 处 Optional 取值在 `aa99a7f44c627ba80a5445a7b20e53b46c1168ff` 修复。本机 Maven 打包和 3 项产品共享 PostgreSQL 集成测试通过。
- 在 `116.204.84.99:/opt/prod/s10/v2.2.4` 的干净工作区快进到 `aa99a7f44`，以该完整 SHA 执行 `builds/dts-build.sh --image dts-platform dts-platform-webapp --legacy --no-save`。31 项交付契约检查通过。构建清单为 `builds/legacy-dist/build-manifest-20261119135301.conf`，SHA256 为 `60e27267b6985c4ee9fb4be5f6c650611b638a89723eeaa9da1f27014aacad41`。构建日志在鲲鹏服务器 `/var/tmp/s109-aa99a7f44-arm64-build.log`。
- 两张镜像均为 `linux/arm64`，revision 均为上述构建 SHA。标签已与已提交的 `imgversion.conf`、部署目录的版本配置、`.env` 及 Compose 实际解析值核对。按本次要求跳过备份、镜像归档和交付包。

| 镜像 | 重建前镜像 ID（SHA256） | 重建后镜像 ID（SHA256） |
| --- | --- | --- |
| `dts-platform:1.0.0` | `7fa9123ae8b6198f435f3df42108c1ead6a5ffbed13749ddb5c6eea4efb53a7a` | `6ae3011c23a41fb90ec234b1a92631211ac5f43bbe1d07bc947908d8d1ba606d` |
| `dts-platform-webapp:1.0.0` | `a24af615e992eeed4cb7c99c7a4f037de0d3503978a6ead10d392059d60991b7` | `db7daf81627fd64cfada7b422fa35f45216f417834ead6fc26773e15578b1bba` |

- 在 `/data/dts-stack` 用原项目 `dts-stack` 和 `docker-compose.legacy.yml` 逐个执行 `up -d --no-deps --no-build --force-recreate`。后端健康为 `UP` 后切换前端。部署配置文件哈希、目标服务挂载及其余 19 个运行容器的 ID 核对一致。平台数据库随服务启动执行已有的 `product_sharing` 迁移一次。
- 13:59（北京时间）两个目标容器重启次数均为 0。前端切换瞬间网关曾返回一次 404；随后使用现场 CA 通过 HTTPS 复核，首页和两个入口 JS 均为 200，后端健康接口为 200 / `UP`。本轮运行态验证覆盖网关、资源和健康接口；登录后的双人建模业务验收仍待执行。

## 8. 复核后的状态与版本显示规则

- 当前环境只有新草稿时，工作台继续显示已生效版本的运行结果。当前设计有建表或数据运行记录时，显示该次进度。建表中为“处理中”，建表或数据运行失败为“需处理”，仅建好表且尚未执行数据运行为“未就绪”。
- “当前状态”只显示进度和原因。版本差异只在列表“发布情况”和详情标题旁显示，取最近一次实际发布。例如设计为 r4、物理表已建到 r3、最近发布为 r1 时，显示“当前设计 r4，已发布 r1”。尚无发布记录时，发布情况显示“未发布”。
- 接入暂时不可读时，依赖该事实的模型显示“未就绪 · 接入状态暂不可读，请稍后刷新”。上游查询超过 500 个模型时，显示“需处理”并提示缩小查询范围。已有独立构建或运行结果的模型继续显示自身状态。
- 本轮本机通过 37 项后端状态与读取接口回归、17 项 PostgreSQL 查询回归和 27 项前端组件测试。数据库用例覆盖运行记录的修订和执行目标匹配，以及旧修订建表记录与当前修订之间的隔离。
- 本节修正的 ARM64 构建、部署和登录后的双人业务验收均为 `NOT_RUN`。双人用例的结果登记在 [F3 测试计划](../it/f3-modeling/README.md#双人建模验收)。
