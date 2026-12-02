# V225-F2：模型工作台界面优化与重构

> 当前复核状态为 **IN_PROGRESS（`4f6238c41` 二轮复核）**。一轮发现的 `PARTIAL` 展示、重试端点与删除影响预检已完成修复；二轮复核发现 **T031（`2.3.2.3-2`）跨页批量发布仍可能排除他页已选模型**（翻页重置 `summaryByModel` 导致未在当前页的已选模型被判 `SUMMARY_PENDING` 跳过）。下文保留原交付和验证记录，详见 [二轮复核报告](../../review/20261202-v2-gap-review-4f6238c41.md)。

- **稳定标识**：`V225-F2`（迁移自 `v2.2.4/sprint-109-202611-protocol-ui-review/features/F4-模型工作台界面优化与重构` 剩余开发任务）
- **所属版本 / Sprint**：`v2.2.5` / [Sprint 113](../../README.md)
- **当前状态**：`IN_PROGRESS`（Stage 1 源码实现与本机单测完成；待协调者汇总构建、ARM64 正式构建/部署与真实页面验收）
- **架构约束**：State-Pull 只读状态汇总（无跨模块推送耦合）、保留全部既有菜单/路由/权限/功能入口、严格兼容 Chrome 95（禁用 `Object.groupBy`、`toSorted`、`toReversed`、`findLast`、`structuredClone`、CSS `:has()`、`@container`、原生 CSS 嵌套与 `eval`）。

## 1. 迁移范围与完成内容

### S1/T02 & T03：列表列重组 + `updatedAt` 更新时间与排序
- **后端目录投影与排序**：
  - `GET /api/modeling/model-specs/workbench` 新增可选查询参数 `sort`（支持 `updatedAt,desc`、`updatedAt,asc`、`name,asc`、`name,desc` 及 `lastModifiedAt` 兼容别名，非法排序参数返回 `400 MODEL_WORKBENCH_SORT_INVALID`）；`CatalogEntry` 新增可选 ISO-8601 `updatedAt` 字段（默认按 `coalesce(s.last_modified_date, s.created_date)` 倒序排列），旧调用方及旧构造器完全兼容。
- **前端列表列收敛与响应式适配**：
  - 将原多列收敛为 6 列：`选择`、`模型`（第 1 行可点击模型名称，第 2 行物理表名 + 类型徽标 + 分层徽标）、`数据域`（多部门账号下合并展示`数据域 / 部门`，不增宽横向列数）、`版本与更新`（设计版本 `VN` + 已发布/线上提示 + 格式化 `updatedAt`）、`结构与运行`（后端四态标签 + 单行省略说明，悬停展示完整详情）、`操作`（<= 3 项，去掉原固定 250px 宽度）。
  - 工具栏新增排序下拉（默认 `最近更新优先`），对象类型筛选收纳至 `更多筛选` 折叠面板；CSS 针对 `1366px` 及 `390px`（`<= 640px` 自动隐藏次要列）消除横向滚动条。

### S2/T01 & T02：工具栏与行操作收敛（<= 3）+ 详情页“更多操作”承接
- **列表工具栏**：常态仅保留 3 个主操作按钮：`刷新`（图标按钮，含无障碍标签）、`逆向建模`（跳转 `/data-modeling/dimensions/reverse`）、`新建模型`。
- **列表行操作**：模型行收敛为 3 个按钮：`打开`、`版本记录`（列表内直接打开 `ModelWorkbenchDialog` 版本记录并支持跳转历史修订）、`删除`（模型真删除，保留物理表；维度定义行保留 `打开 / 克隆 / 删除` 及原删除/退役规则）。
- **详情页“更多操作”**：`ModelCompactSecondaryActions` 按 `检查与分析`（设计检查、查看关联）、`版本与记录`（版本记录、发布记录、生命周期日志、刷新模型）及 `危险操作`（删除，附显式禁用原因提示）分组承接列表移入的全部能力；模型页签内删除后自动关闭页签并通过 `catalogVersion` 刷新列表。

### S3/T01, T02, T03：按动作判断的勾选规则 + 批量操作条与结果摘要
- **独立纯函数资格模块**（`modelCatalogBatchEligibility.ts`）：
  - 勾选资格按“至少存在一种可执行批量动作”判断，支持跨部门多选（上限 100，维度定义与历史只读不可选）。
  - 逐动作独立判定资格与跳过原因：`批量部署结构`（校验维护+发布+编辑权限、`CANONICAL`、`planId` 及同部门限制）、`批量发布版本`（校验维护+发布+编辑权限、`CANONICAL`、`planId` 及四态就绪状态）、`批量删除`（允许跨部门、允许草稿与已发布，校验维护+编辑权限及 `CANONICAL`），并提供按上下游依赖拓扑排序删除的纯函数。
- **粘性批量操作条与确认/结果弹窗**（`ModelWorkbenchBatchModal.tsx`）：
  - 勾选 >= 1 个模型时展示粘性批量操作条（含已选数量、全选当前筛选、取消选择、`批量部署结构`、`批量发布版本`、`批量删除` 及既有 `重算预览` 入口）。
  - 确认前明确列出 `已选 N 个，可执行 M 个，跳过 K 个` 及逐项跳过原因；批量删除预检并明确提示任务/运行影响数及“数仓物理表和数据保留”。
  - 执行时逐项调用既有单模型接口并携带并发版本令牌/幂等键（`deleteModelSpec` `If-Match`、`publishReleaseCandidate` `If-Match` + `Idempotency-Key`），不回滚已成功项、不静默重试，结束后展示逐项成功/失败/跳过结果并仅保留失败项勾选。

### S4/T01 & T02：详情页五项版本卡片头部与导航去重
- **五项版本/状态卡片条**（`ModelHeaderFactCards.tsx`）：并行只读拉取 `getModelModuleFacts` 与 `getModelWorkbenchSummaries`，展示 5 张卡片：`设计版本`、`已部署结构`、`已发布版本`、`最近运行`（附加工任务状态）、`资产与消费状态`（与后端四态摘要保持一致，读取失败显式呈现“读取失败”而不伪造就绪态）。
- **导航与状态去重**：持久化模型编辑页去掉与五项卡片重复的头部内联 `ModelProgressStatusLine`；非紧凑向导步骤标签 `构建` 统一改名 `结构与运行`；保持单层内容页签、顶部工作区页签与默认收起的对象目录，不丢失任何既有子视图。

## 2. 修改与新增文件清单

### 后端（`source/dts-platform`）
- `source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelWorkbenchCatalogContract.java`
- `source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelWorkbenchCatalogQueryService.java`
- `source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/ModelWorkbenchCatalogResource.java`
- `source/dts-platform/src/test/java/com/yuzhi/dts/platform/service/modeling/ModelWorkbenchCatalogQueryServiceTest.java`
- `source/dts-platform/src/test/java/com/yuzhi/dts/platform/web/rest/ModelWorkbenchCatalogResourceTest.java`（新增）

### 前端（`source/dts-platform-webapp/src/pages/data-modeling`）
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/modelCatalogBatchEligibility.ts`（新增）
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWorkbenchBatchModal.tsx`（新增）
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWorkbenchCatalogList.tsx`
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelHeaderFactCards.tsx`
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelCompactEditorActions.tsx`
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWizardFrame.tsx`
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWorkbenchTabScope.tsx`
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelWorkbenchTabs.tsx`
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/useModelingWorkbenchController.tsx`
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelingWorkbenchBody.tsx`
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/modelWorkbenchLayout.css`
- `source/dts-platform-webapp/src/pages/data-modeling/prototype/modeling-workbench.css`
- 测试文件：`modelCatalogBatchEligibility.test.ts`（新增）、`ModelWorkbenchBatchModal.test.tsx`（新增）、`ModelWorkbenchCatalogList.test.tsx`、`ModelWorkbenchCatalogList.permissions.test.tsx`、`ModelingWorkbenchPage.modal-refresh.test.tsx`、`ModelHeaderFactCards.test.tsx`、`ModelWorkspaceConvergence.test.tsx`、`ModelWizardCompletion.test.tsx`、`prototypeReplacement.source-contract.test.ts`

## 3. 分阶段验证记录

### Stage 1：源码、类型、Chrome 95 静态核查与单测（本机，已完成）
- **后端 Maven 单测**：
  - 命令：`mvn -f source/dts-platform/pom.xml -B test -Dtest="ModelWorkbenchCatalogQueryServiceTest,ModelWorkbenchCatalogResourceTest,ModelDeliveryStatusQueryServiceTest,ModelSpecResourceTest"`
  - 结果：**64/64 通过**（0 失败，0 错误；Spotless 格式检查通过）。
- **前端 TypeScript 检查**：
  - 命令：`corepack pnpm@10.28.0 --dir source/dts-platform-webapp exec tsc --noEmit`
  - 结果：**通过**（退出码 0）。
- **前端定向 Vitest 套件（本次新增及全部受影响测试）**：
  - 命令：`corepack pnpm@10.28.0 --dir source/dts-platform-webapp exec vitest run src/pages/data-modeling/prototype/modelCatalogBatchEligibility.test.ts src/pages/data-modeling/prototype/ModelWorkbenchBatchModal.test.tsx src/pages/data-modeling/prototype/ModelWorkbenchCatalogList.test.tsx src/pages/data-modeling/prototype/ModelWorkbenchCatalogList.permissions.test.tsx src/pages/data-modeling/prototype/ModelingWorkbenchPage.modal-refresh.test.tsx src/pages/data-modeling/prototype/ModelHeaderFactCards.test.tsx src/pages/data-modeling/prototype/ModelWorkspaceConvergence.test.tsx src/pages/data-modeling/prototype/ModelWizardFrame.tabs.test.tsx src/pages/data-modeling/prototype/ModelWizardCompletion.test.tsx src/pages/data-modeling/prototype/ModelWorkbenchTabs.test.tsx src/pages/data-modeling/prototype/useCatalogActions.test.ts src/pages/data-modeling/prototypeReplacement.source-contract.test.ts --maxWorkers=2`
  - 结果：**12/12 测试文件通过，87/87 用例通过**（0 失败）。
- **前端全量 `data-modeling` 目录回归**（178 测试文件）：
  - 本次修改及新增全部测试无回归；全目录扫描中观察到 4 个未触碰文件的既有基线失败（`ModelModuleFactsPanel.test.tsx` 1 项、`ModelProgressStatusLine.test.tsx` 3 项、`relationshipGraphProjection.test.ts` 1 项、`planningProjectionService.test.ts` 2 项），与本次改动无关。
- **Chrome 95 兼容性静态检查**：
  - 对全部新增及修改的 TS/TSX/CSS 文件扫描 `Object.groupBy` / `.toSorted(` / `.toReversed(` / `.findLast(` / `structuredClone(` / `:has(` / `@container` / `eval(`，结果 **0 命中**。

### Stage 2：正式构建 / 交付包（未执行）
- 待 Wave A 合并后由协调者执行 `pnpm build`、提交并同步至远程鲲鹏构建机完成 ARM64 正式构建。

### Stage 3：容器部署（未执行）
- 待正式镜像与交付包产出并经用户确认后执行。

### Stage 4：真实页面验收（未执行）
- 待部署完成后在 1366×768、390×844 及 Chrome 95 环境下逐项验收列表、批量操作与五项版本卡片。

## 剩余工作与验收

- **T031 跨页批量发布补拉摘要（Wave R2-1，纯前端零后端改动）**：在 `ModelWorkbenchCatalogList.tsx:347-423` 中对 `selectedIds` 相对当前页 `summaryByModel` 的差集，复用现有批量接口 `getModelWorkbenchSummaries`（按 `MODEL_WORKBENCH_SUMMARY_LIMIT` 分块）按需拉取并合并入 `effectiveSummaryByModel`，翻页时保留仍处于 `selectedIds` 且 `revision:checksum` 未变的条目，打开批量发布弹窗前确保已选集合全部加载完毕，消除 `modelCatalogBatchEligibility.ts:206-214` 误判 `SUMMARY_PENDING` 排除跨页模型的问题。
- **阶段 2–4**：经旧鲲鹏 `116.204.25.38` 正式构建与 `/data/dts-stack` 部署后，在 1366×768、390×844 与 Chrome 95 下实机验收跨页/跨部门混合批量发布、失败重试与永久删除预检。 [Sprint 113 补齐计划](../../remaining-work.md#3-f2f6-核心能力剩余清单)
