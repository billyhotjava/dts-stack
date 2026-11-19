# 数据建模四态架构定稿（草稿 / 构建中 / 构建完成 / 构建错误）与同行评审指南（2026-11-19）

> **文档用途（第一步：方案收敛与同行评审指导）**  
> 本文档记录 2026-11-19 与用户对齐拍板后的**数据建模最终四态架构与版本管理方案**，供团队其他成员在进入第二步代码改造前进行评审把关。  
> - 当前代码基线：`v2.2.4 @ 8b0b845f2`（线上 84.99 运行的仍是上一轮过渡方案 `aa99a7f44`，本机最新建模提交为 `260480d14`）。  
> - **当前阶段状态**：**仅完成方案定稿与文档同步（待他人 Review）**；按本方案对应的源码改造、测试、正式构建、容器部署与真实页面验收均为 `NOT_RUN`。  
> - 前序过渡记录：[03-模型四态跨模块解耦与多人编辑/物理表协作专项 Review](03-four-state-and-multiuser-build-review-20261119.md)（其中关于“未导数/未跑数算未就绪”及“保留发布情况列显示已发布版本”的过渡规则，以本文档为准更新替代）。

---

## 1. 一句话总纲与四态正式定义

**数据建模模块的四个状态（`ModelCurrentProgress.State`）只回答一件事：“当前这版模型设计，在目标环境把物理表建好了没有？”**

数据接入导没导数归「数据集成」展示，SQL 跑没跑数归「开发与运维（任务调度）」展示，质量合不合格归「质量中心」展示——不再反向改写模型的四个状态，也不再保留旧的“先建表、再点发布（`PUBLISHED`）”两段式状态。

| 状态枚举 | 页面标签 | 唯一业务含义 | 页面一句话文案（示例） | 底层物理表与外部模块行为 |
|---|---|---|---|---|
| `NOT_READY` | **未就绪** | **草稿待构建**：当前设计修订尚未在目标环境完成建表 | • 从未建表：`草稿待构建`<br>• 已有旧版表：`草稿 r2 待构建（线上表 r1 生效中）` | 新模型尚无物理表；改稿模型保留原 `r1` 物理表不动，原接入任务与调度任务继续正常读写 `r1` |
| `PROCESSING` | **处理中** | **正在构建**：当前设计修订正在创建或变更物理表结构 | `正在构建表结构` | 正在执行 DDL 与物理结构核验 |
| `READY` | **已就绪** | **构建完成**：当前设计修订的物理表/视图已创建并通过结构核验 | `构建完成` | 物理表与当前设计一致；数据集成可绑定写表，任务调度可部署跑数 |
| `NEEDS_ATTENTION` | **需处理** | **构建错误**（或目标表结构异常）：本次建表/改表失败，或物理表被外部删改需核对 | • 无旧表：`构建失败，请查看原因`<br>• 有旧表：`构建失败，请查看原因（线上表 r1 仍可用）` | 失败事务已回滚，若此前有 `r1` 物理表及数据则原样保留、线上业务不中断 |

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
   - 模型状态自然变为 **`未就绪 · 草稿 r2 待构建（线上表 r1 生效中）`**；
   - **数仓物理表不动（仍是 `r1`）**，已绑定 `r1` 的数据集成任务与定时调度任务照常读写 `r1`，零中断、无需重绑。
4. **对 `R2` 点「构建」**：
   - 构建执行中 → **`处理中 · 正在构建表结构`**；
   - 若构建成功 → 物理表升级到 `r2`，`deployed` 切为 `r2`，状态变为 **`已就绪 · 构建完成`**；
   - 若构建失败 → 数据库事务原子回滚，物理表和 `deployed` 保持 `r1`，状态变为 **`需处理 · 构建失败，请查看原因（线上表 r1 仍可用）`**。
5. **想放弃 `R2` 草稿退回 `R1`**：在「版本记录」里选中 `r1` 点「基于此版本恢复为新草稿」（生成与 `r1` 结构一致的新修订），由于物理表本来就是 `r1`，构建预检自动识别结构一致无需重建（`KEEP`），核验后即回到 **`已就绪`**。

---

## 4. 跨模块解耦边界与 4 个关键衔接点

为防止把四态改纯后出现业务断链，以下 4 个跨模块衔接点须同步对齐：

### 4.1 数据建模 ↔ 数据集成（含旧表复用历史数据确认）
- **建模列表零远程依赖**：查询模型四态时不再请求 `dts-ingestion` 观测接口；`dts-ingestion` 超时或重启对建模列表与构建弹窗无任何影响。
- **接入写入认已构建物理表**：接入任务继续按已构建生效的目标表与实际写入列子集校验（兼容额外可空/有默认值列）。
- **删模型重导、复用非空旧 ODS 表的处理**：
  - 用户在构建弹窗确认复用原表并通过物理结构核验后，**模型四态直接变为 `已就绪（构建完成）`**，不再因为“历史数据未人工确认”把模型标成 `未就绪`。
  - 原表的 `modeling_ods_target.data_state = EXISTING_UNVERIFIED` 作为**独立数据确认属性**返回给构建弹窗与模型详情页，继续展示「原表已复用 · 历史数据待确认」提示条与「确认数据可用」按钮（空表仍拒绝人工确认）。

### 4.2 数据建模 ↔ 开发与运维（任务调度与运行计划）
- **建表不卡数据，跑数才查数据**：
  - 点击「构建」创建下游 `DWD/DWS/ADS` 表结构时，只要求上游物理表已存在且字段匹配，**不要求上游表里已经有数据**（0 行空表同样允许建好整条链的表结构并全部达到 `已就绪`）。
  - 真正到「开发与运维 → 调度计划」生成「运行计划」执行数据计算时，才由运行预检核对上游表是否有已提交接入批次或已确认历史数据（核验基准取已构建生效版本 `r1`，不被 `r2` 新草稿打断）。
- **调度部署准入从旧 `PUBLISHED` 改为“已构建完成”**：
  - `PlanExecutionDeploymentRepository` 查询可部署模型时，改为读取该环境最近一次构建核验完成的候选记录（`STRUCTURE_READY`，同时兼容历史遗留的 `PUBLISHED` 记录），无需再走已废弃的候选单“发布”步骤。

### 4.3 数据建模 ↔ 质量中心 & 资产目录
- 质量检测按物理表与数据批次独立运行，检测失败只在质量中心和详情面板呈现，不改模型四态。
- 资产目录异步登记与准入同样认已构建完成的物理版本（兼容历史 `PUBLISHED`），登记失败不回退模型的 `已就绪` 状态。

### 4.4 工作台界面收敛（与 F4 对齐）
- **去掉旧「发布情况（未发布/已发布）」列**：列表不再保留只读旧 `PUBLISHED` 事件的列，避免出现“表已建好却一直显示未发布”或两列版本号不一致；线上版本与当前草稿的差异统一由 `未就绪` 状态的提示语（及编辑页标题旁提示）表达。
- **解除历史 `PUBLISHED` 模型的只读锁**：列表行按钮对所有有维护权限的正式模型（`compatibilityMode === "CANONICAL"`）统一开放「编辑」（不再要求 `model.status === "DRAFT"`），保存后直接生成下一版草稿修订。
- **详情页承接跨模块事实**：需要查看关联接入任务或最近数据运行记录时，在模型详情页的各环节记录面板（`ModelModuleFactsPanel`）按需查看，不在列表行状态里混排。

---

## 5. 多人编辑与物理表协作规则（保留已验证机制）

本部分在首轮改造（`ef7292635`）中已实现并通过测试，继续保留不变：
1. **多人编辑不加锁**：两人同时打开 `r5` 编辑，后保存者通过 `expectedRevision + expectedChecksum` 数据库 CAS 校验收到 `409` 冲突提示，不静默覆盖前人修改。
2. **预检到点击构建防版本漂移（`expectedVersions`）**：构建请求携带预检时看到的设计与加工修订；若点击构建前别人刚保存了 `r6`，后端返回 `409 MODEL_BUILD_PREVIEW_VERSION_CHANGED` 及变化模型列表，前端只局部刷新变化表供当前用户重新核对，未变化表的确认与跳过选择原样保留。
3. **逐表「本次跳过（`SKIP`）」**：批量构建中某张存量旧表或待决 ODS 表暂不想处理时，可直接勾选「本次跳过」，系统仅跳过该表及依赖它的下游模型并说明原因，其余独立模型照常建表。
4. **同表唯一维护方与单事务有损变更**：多模型指向同一张 ODS 表时任一时刻只选一个结构维护方；删列/缩窄类型经有权限用户确认后，在 PostgreSQL 单事务受控锁超时内完成备份与 `ALTER TABLE`，报错或超时原子回滚，原物理表 `OID` 与已写入数据完整保留。

---

## 6. 第二步代码改造范围清单（供开发与 Code Review 对账）

待本方案评审通过后，代码层按以下最小闭环修改：

| 模块 | 目标文件 | 计划改动点 |
|---|---|---|
| 建模四态计算 | [ModelCurrentProgressResolver.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelCurrentProgressResolver.java)<br>[ModelCurrentProgressQueryService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelCurrentProgressQueryService.java) | 移除四态查询对 `dts-ingestion` 观测和 `currentRuns` 运行流水的耦合依赖；严格按当前修订构建状态 + 已生效物理构建版本（`deployedRevision`）输出四态与“线上表 `rN` 生效中/仍可用”说明 |
| 构建进度与旧表数据确认 | [ModelReleaseProgressService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelReleaseProgressService.java)<br>[ModelReleaseProgressDialog.tsx](../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelReleaseProgressDialog.tsx) | 将复用非空旧 ODS 表的“历史数据待确认”拆为独立字段（如 `historyConfirmationRequired`），使模型显示 `已就绪` 的同时，弹窗与详情仍正常渲染 `<OdsHistoricalDataConfirmation>` 确认入口 |
| 调度与资产准入 | [PlanExecutionDeploymentRepository.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/repository/modeling/PlanExecutionDeploymentRepository.java)<br>[PlanExecutionDeploymentService.java](../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/PlanExecutionDeploymentService.java) | 可部署模型范围支持已构建核验通过的 `STRUCTURE_READY` 候选记录（兼容历史 `PUBLISHED`），不再因缺少旧“发布”动作卡住新模型进调度 |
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

## 8. 验证状态声明

- **源码/测试**：`NOT_RUN`（本步按用户指令先更新 Sprint 109 方案与评审指导文档，尚未按新四态定稿修改代码或运行测试）。
- **正式构建/交付包**：`NOT_RUN`。
- **容器部署**：`NOT_RUN`。
- **真实页面验收**：`NOT_RUN`。
