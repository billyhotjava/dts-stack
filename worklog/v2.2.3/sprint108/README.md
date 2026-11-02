# Sprint108：大屏重构与数据建模完善

> 2026-11-02门户规划调整：新增[F3 大屏门户与管理一体化](features/F3-大屏门户与管理一体化/README.md)，承接原F1/S4并补充管理列表接入；原治理F3顺延为[F4](features/F4-数据治理后续优化/README.md)。本轮只写规划，不改变下列F2实施和发布结果。

> 2026-11-02 最新发布记录：源码 948f65a2b 已正式构建并部署 platform/ingestion/admin/platform-webapp，容器与归档核验一致，关键页面冒烟完成。F2 仍待完整业务验收；以下未构建/未部署描述为早先记录。详见[本次构建部署与待完善项](it/20261102-F2-build-deploy/README.md)。


> 最新源码检查点已提交：0f465e21d（F2恢复/模型工具/协同及review整改）。源码清单核对无差异，最终TypeScript通过，提交后工作区干净。platform选定283项、ingestion选定82项通过；前端整目录881通过、1项失败修正后相关6项复验通过，5项既有跳过。各轮有交集，不合计为独立测试数。
>
> 以下“未提交/测试进行中”为该检查点之前的过程记录。当前尚未推送、正式构建、部署或真实页面验收；F2及尚缺集成/验收证据的审查项保持IN_PROGRESS，不把源码检查点写成全部交付完成。


## 当前实施状态（2026-11-02 后续指令，覆盖旧阶段安排）

用户已经要求实现 F2 全部 6 Story / 24 Task，先完成整体编码，再统一测试。此前“只先做数仓规划”的描述属于历史阶段安排，不再排除其他 F2 内容；F4（治理候选）继续后排，F1 状态不变。

后端检查点 1f6557e9a、前端检查点 0a62a574d 已推送；S2/S4/S5 与本次审查修复仍在工作区，尚未提交、统一验证、正式构建或部署。当前全部 F2 Task 已进入设计、编码或测试准备，保持 IN_PROGRESS，DONE=0。状态不代表全部测试已执行。

当前唯一实施进展：[实施记录](it/20261102-F2-implementation/README.md)。审查项：[代码与 worklog 审查](features/F2-ODS兼容迁移与重建/review/20261102-F2代码与worklog审查.md)。发布约束：[发布与运维说明](assets/06-F2发布与运维说明.md)。


版本：`v2.2.3`；规划日期：2026-10-28；状态：**IN_PROGRESS**（2026-10-28 开始编码；源码/测试进度见 [it/README.md](it/README.md)；还没有正式构建、部署和页面验收）。

目标：现场导入新版大屏 JSON 时，现场在编辑器里做过的调整自动保留，两边都改过的地方逐条确认；大屏 ID、授权、公开链接、菜单跳转都不变，人工设置的最低密级保留，实际密级按合并后的数据来源重新计算。编辑器表单里没有的配置项，现场可以直接改组件配置。甘特图用哪些列、状态怎么判、明细显示什么，都在编辑器里配置，不再靠改前端代码；所有甘特图的今日线、延期天数和明细弹窗都按数据库当天日期计算，不用电脑时间。

ODS目标：在现有建模流程中检查旧表结构，默认保留数据完成允许的兼容迁移；需要重建时逐表确认影响与恢复条件，完成文件/API/数据库来源的回补、核验与下游续建。

2026-10-31 范围补充：新增 S4“数据门户分层浏览与领导首页”，让领导先看总览、再进入部门和业务明细；保留数据域归类、已有门户与大屏身份。S4 尚未编码，不改变 S0–S3 的历史完成记录。

## 历史阶段范围（已被后续全部F2授权替代）

按用户要求，当前数据相关工作先集中于[数仓规划整改](../s10/datagovernance/01-planning/index.html)：分类与数据域、域内业务过程、数仓分层、集市内分析主题、建模归属联动和维护返回，承接 F2/S4/T01 的规划部分。

此前扩出的术语/关键数据项、共享维度与主数据、指标标准、质量运营、责任整改、来源 SLA、血缘和保留制度移入[F4 数据治理后续优化](features/F4-数据治理后续优化/README.md)。F4 为 DRAFT、待排期，0 Story/0 Task，不占本轮整改资源，也不作为本轮局部整改完成条件。F1 与 F2 既有任务编号、状态和历史证据保持不变；本次仅调整文档范围，没有程序实现或验收结果。

## 背景

现场是离线环境。现在每导入一次新版大屏 JSON，都要到现场用大屏编辑器重新调整。编辑器缺的功能只能回到外面生成新 JSON 再导入，之前在现场调好的大屏就作废了，重复劳动很多。原因有三个（证据见 §5）：

1. **导入只能新建大屏。** 列表页导入只允许“创建为新大屏”（L1、L2）。系统不记录大屏是从哪个文件导入的，也就不知道现场改了什么。新建以后，授权、公开链接、菜单跳转都要重做。
2. **现场改动回不到源头。** 大屏 JSON 是开发侧用脚本生成的，现场改的只存在现场库里，下一版还是从旧源头生成（L25–L27）。
3. **甘特图的取数和规则写在代码里。** 列名、状态规则、明细字段都写在前端（L11–L14）。编辑器只能改显示开关、颜色、列宽和文字（L10）。

用户决定（2026-10-28）：06patch 会退役，现在以 v2.2.3 为主。本 Sprint 只在 v2.2.3 实施，不移植 06patch。

本 Sprint 的既有工作由 [F1 大屏重构](features/F1-大屏重构/README.md) 与 [F2 数据建模工作区完善与ODS兼容迁移重建](features/F2-ODS兼容迁移与重建/README.md) 管理；另登记 [F4 数据治理后续优化](features/F4-数据治理后续优化/README.md) 为候选、未排期范围。
2026-11-01 按用户要求将原 Sprint107 的 ODS 候选方案迁入 F2；只补规划归属与任务单，迁入时尚未编码；11-02后续已进入实施。

编号约定：S0–S3、R1–R9、D1–D21、TC01–TC34归F1；原门户S4、R10–R15、D22–D26、TC35–TC58现归F3/S4；F2 使用 F2/Sx/Txx、ODS-R01–R10、ODS-TC01–TC22、决策 F2-UD1–UD5，避免不同 Feature 的局部编号混淆。

F1当前下设四个Story（原门户S4已迁F3）：

- **S0-基线与大屏来源**：证明能验收；导入→保存→导出不丢内容；大屏 JSON 改回 v2.2.3 `it/` 维护，并保证组件 ID 稳定。
- **S1-导入新版保留现场调整**：用三份配置比较后合并；导入记录可以撤回；列表页能认出同一来源的大屏；导入时一次选好查询数据库。
- **S2-组件配置直接编辑与跨大屏复制**：直接编辑组件配置 JSON 和全局变量 JSON；组件可以跨大屏复制，也可以粘贴 JSON 片段。
- **S3-甘特图按配置取数与显示**：字段对应、状态规则、明细弹窗字段可配置；所有甘特图改用数据库当天日期；现有大屏不改配置时，显示不变。


F2下设六个Story：S0旧ODS画像与实施基线（2Task）、S1保留数据兼容迁移（4）、S2目标表重建与数据回补（3）、S3统一建模工作区与字段编辑（6）、S4规划标准指标与关系协同（5）、S5模型导入导出与辅助工具（4）；累计24Task。新增15Task已进入实施，尚未排定人员/交付时间。
F2 的既有 ODS 设计路线先覆盖文件/API/数据库来源到 PostgreSQL 数仓的默认保留数据迁移，再开放经过恢复能力验证的逐表显式重建；当前资源顺序以“当前优先范围”为准，数仓规划整改先行；不将导入 ZIP 等同于改表，也不将建成空表等同于接入数据完成。

## 1. 阅读入口

| 文档 | 回答的问题 |
|---|---|
| [F1 大屏重构 Feature（EPIC）](features/F1-大屏重构/README.md) | 统一范围、五个Story、依赖、历史编号映射与最终验收 |
| [F2 数据建模完善与ODS迁移重建（EPIC）](features/F2-ODS兼容迁移与重建/README.md) | 6Story/24Task，旧ODS流程与dm原型补齐统一组织 |
| [本轮数仓规划整改](../s10/datagovernance/01-planning/index.html) | 当前六项整改与八个待执行验收场景 |
| [F3 大屏门户与管理一体化](features/F3-大屏门户与管理一体化/README.md) | 双视图、门户设置、列表加入与入口查询、统计及唯一实施归属 |
| [F4 数据治理后续优化](features/F4-数据治理后续优化/README.md) | 迁入治理扩展设计，DRAFT / 待排期，0Story/0Task |
| [ODS 流程与共享设计](assets/03-ODS兼容迁移与重建流程设计.md) | 现有两条建模入口、结构预检、兼容迁移、显式重建和接入/下游恢复 |
| [F2 ODS验收](it/F2-ODS兼容迁移与重建验收.md) / [DM验收](it/F2-dm原型补齐验收.md) | ODS22+DM24独立用例，全部NOT_RUN；原UI88和原型审阅不代替 |
| [dm原型差距与工作区设计](assets/04-dm原型差距与建模工作区补齐设计.md) | 24项差距、15条需求、控件/契约/取舍与S3–S5 |
| [合并规则与示例](assets/01-合并规则与示例.md) | 三份配置怎么比较，什么情况自动合并，什么情况要人工确认，默认怎么选；双方新增同一 ID、连续撤回、底稿清理、并发保存、密级怎么处理 |
| [非功能预算](assets/nfr-budget.md) | 大小上限、耗时、保留条数、浏览器兼容、并发和撤回怎么验证 |
| [S0 Story 与 Task](features/F1-大屏重构/stories/S0-基线与大屏来源/README.md) | 验收前提、往返不丢内容、大屏源头切换 |
| [S1 Story 与 Task](features/F1-大屏重构/stories/S1-导入新版保留现场调整/README.md) | 接口、表、界面、走查步骤、7 个任务 |
| [S2 Story 与 Task](features/F1-大屏重构/stories/S2-组件配置直接编辑与跨大屏复制/README.md) | 直接编辑配置和跨大屏复制的界面与规则 |
| [S3 Story 与 Task](features/F1-大屏重构/stories/S3-甘特图按配置取数与显示/README.md) | 甘特图的逻辑字段、配置项、兼容规则 |
| [F3/S4 Story 与 Task](features/F3-大屏门户与管理一体化/stories/S4-数据门户分层浏览与领导首页/README.md) | 门户浏览范围、十个任务、实施顺序和验收 |
| [门户分层浏览设计](assets/02-数据门户分层浏览设计.md) | 已有门户复用、默认规则、接口／数据、安全和异常协作 |
| [测试计划](it/README.md) / [交付基线](it/baseline.md) | TC01–TC58 与验收环境；S4 细节见 [门户验收计划](it/F3-大屏门户与管理验收.md) |

## 2. 基线与范围

- 代码基线：`origin/v2.2.3` `8a454ab02`（2026-10-28）。
- 开发与构建目录：84.99 `/opt/prod/s10/v2.2.3`；部署目录：`/data/dts-stack`。按项目 CLAUDE.md 走正式构建和发布，部署、升级前须用户确认。
- 范围内：
  - `source/dts-platform-webapp/src/analytics/pages/screens/`、`.../project-cockpit/`；
  - `source/dts-analytics` 的 `ScreenResource` 和新表 `analytics_screen_import`；S4 扩展已有 `DataPortalService/Resource`、门户目录／绑定及最小设置存储；
  - S4 复用前端 `DataPortalPage`、编排抽屉和运行时；必要的菜单可达性／审计登记走 dts-admin 现有事实源，不直接改部署库；
  - `worklog/v2.2.3/s10/datagovernance/05-applications/` 的大屏交付文件与 `worklog/v2.2.3/s10/_tools/datagovernance/validators/` 的检查脚本（D15 开始前，大屏 JSON 先改 06patch `it/` 再同步，S3-T07 按此执行）。
- 范围外：见 §13。

## 3. 需求与业务结果

| # | 需求 | 业务结果 |
|---|---|---|
| R1 | 导入新版时保留现场调整 | 现场没改的地方用新版；现场改过、新版没改的保留现场；两边都改的逐条选 |
| R2 | 导入新版不换大屏 | 同一个大屏 ID，授权、公开链接、菜单跳转都不变；人工最低密级保留，实际密级按新数据来源重新计算，可能变化 |
| R3 | 合并可以撤回 | 导入后发现不对，可以一键回到导入前的草稿；连续导入过多次时，可以从最新一次起逐次撤回 |
| R4 | 现场已有的老大屏也能合并 | 没有存过底稿时，可以另选上一版 JSON 当底稿，或者逐项确认 |
| R5 | 导入时一次选好查询数据库 | 不再逐个组件绑定 `{{DATABASE_ID}}` |
| R6 | 表单里没有的配置项现场也能改 | 直接编辑组件配置 JSON，改完能撤销 |
| R7 | 组件能跨大屏复制 | 开发侧只带一个组件的 JSON 片段到现场即可 |
| R8 | 甘特图取数、状态、明细可配置 | 编辑器里配置；现有大屏不配置时显示不变；所有甘特图按数据库当天日期，不用电脑时间 |
| R9 | 交付侧前提 | 大屏 JSON 在 v2.2.3 `it/` 维护；生成脚本保持组件 ID 稳定；导入→保存→导出不丢内容 |
| R10 | 门户分层浏览 | 数据域归类保留，按总览／部门／明细组织可复用内容，不强制每条目录三层 |
| R11 | 领导默认首页 | 服务端按角色／部门、门户默认和合法首项选择，显式链接先验证目标 |
| R12 | 业务可维护导航 | 目录、别名、层级、顺序、默认页可编排，原内容不复制，写入冲突不覆盖 |
| R13 | 门户不扩大权限 | 只呈现已发布可读内容，未共享屏仅创建人和系统管理员可查，撤销后移除入口 |
| R14 | 三级下钻与恢复 | 受控传递年度／部门／项目，返回和刷新保留合法上下文，后端限制数据范围 |
| R15 | 存量与交付兼容 | 目录／绑定／大屏ID和ACL不变，兼容S1、旧链接、Chrome95和离线升级回退 |

### F2 需求与业务结果

本轮dm工作区补齐另按[设计04](assets/04-dm原型差距与建模工作区补齐设计.md)的DM-R01–R15追溯，归S3–S5；[DM-TC01–TC24](it/F2-dm原型补齐验收.md)独立于ODS22场景，全部NOT_RUN。

ODS-R01–R10 只维护于[共享设计 §1](assets/03-ODS兼容迁移与重建流程设计.md#1-能力目标与范围)：两条建模入口统一预检；导入不改表；默认保留数据迁移；逐表授权与归属；显式重建；结构/数据就绪分开；模型与接入任务共同保护目标；幂等恢复；按真实执行目标判定同名。
本次纳入规划不代表字段类型、回补、权限和锁/超时协议已经冻结，关键未知由 F2/S0 和 F2/S2/T01 处理。

## 4. 时间盒与容量

人员和时间盒待排期。以下是初步估算，不能据此承诺工期：

| Story | 初估（人日） | 说明 |
|---|---|---|
| S0 | 3–5 | 不含现场收集画像的时间 |
| S1 | 17–24 | 含联调、QA、正式交付；含 D18 的边界处理（行锁、`_conflict` 补三项、双方新增同一 ID、连续撤回） |
| S2 | 4.5–6 | 纯前端 |
| S3 | 10–15 | 前端为主，另改一张交付大屏的 SQL（T07，D21）；含 D19 的日期处理和 D20 所有甘特改用数据库日期（T06）；T05 只做评估 |
| F3/S4（历史估算） | 24–37 | 复用已有门户，含设计、开发测试、兼容、联调、QA与交付支持；不含Sprint107-F3/F4安全前置实现；待T01核容量 |
| F1 合计 | 59–87.5 | 原S0–S3为35–50.5，新增S4为24–37；未锁定人员和日期，不能沿用旧交付承诺 |

F2累计6Story/24Task，原ODS9Task加本轮dm补齐15Task；人员、容量、估算与本时间盒选取范围待排期，不能据此承诺全部交付。须包含设计、开发含单测、真实PG/文件/计算集成、QA、缺陷回归、正式交付及验收支持。
原59–87.5人日是迁移前F1历史范围；当前F1为35–50.5，F3历史门户24–37加新增范围待重估，不含F2/F4，不能据此合计整个Sprint，也不据此承诺 F2 或整个 Sprint 的完成日期。

## 5. 现状勘察账本 (Context Ledger)

勘察日期 2026-10-28，基线 `8a454ab02`。前端路径相对于 `source/dts-platform-webapp/src/analytics/pages/`，后端路径相对于 `source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/`。下游任务直接引用 `L#`，不要重复勘察；需要新事实时追加到表尾。

| # | 事实 | 证据(文件:行) |
|---|---|---|
| L1 | 导入弹窗有三种动作：`replace`/`create-screen`/`register-template`。编辑器模式定义了“替换当前大屏”，但没有任何调用方用编辑器模式 | `screens/components/ImportPreviewModal.tsx:5,43-56`；调用方只有 `screens/ScreensPage.tsx:1507-1519`（`mode="list"`）和 `screens/components/TemplateGallery.tsx:997`（`mode="marketplace"`） |
| L2 | 列表页导入确认只接受 `create-screen`，其他动作直接报错 | `screens/ScreensPage.tsx:807-829` |
| L3 | `normalizeScreenConfig` 保留 JSON 里的组件 `id`，缺失时生成 `comp_autogen_*` | `screens/screenSpec.ts:444`、`:177`（normalizeComponent）、`:192` |
| L4 | 全局变量规范化只保留 key/label/type/defaultValue/description，会丢掉类型里定义的 `dependsOn`（已知缺陷） | `screens/screenSpec.ts:159-175`；`screens/types.ts:32` |
| L5 | 两方比较 `diffScreenConfigs` 按组件 id、变量 key 建表，再逐属性比较；跳过 `_` 开头的键和 `id`；数组超过 50 项只记整体变化 | `screens/screenConfigDiff.ts:141`、`:53-55`、`:72-85` |
| L6 | 编辑器剪贴板是页面内存状态，换页面就没了；粘贴时生成新 id，并偏移 20px | `screens/ScreenContext.tsx:8`（generateId）、`:229`（DUPLICATE）、`:256-280`（PASTE）、`:431,460,533-536` |
| L7 | 编辑器有 `baselineConfig`，由 `MARK_BASELINE` 在加载和保存后更新 | `screens/ScreenContext.tsx:52,145,152-155,549` |
| L8 | 属性面板里能直接写 JSON 的只有少数字段（tooltip、markLines、轮播内容等）；插件字段用 `window.prompt` 改 JSON | `screens/configSchema/schemas/common.ts:15-16`、`basic.ts:156,174`、`datav.ts:52-53,69,101,126-127`；`screens/components/propertyPanel/PluginSchemaFieldsSection.tsx:143-176` |
| L9 | 甘特图渲染入口：`renderMode=board-hierarchical` 时走 `BoardHierarchicalGanttWithModal`；`detailColumns` 只认 `planRange` | `screens/renderers/echarts/specialCharts.tsx:28-57`、`:48` |
| L10 | 甘特图配置表单：`hierarchyMode` 只有“项目汇总/设备父子层级”；分为工具栏、左侧表格、文字、明细弹窗四组；配置项都是显示开关、颜色、列宽、文字 | `screens/configSchema/schemas/charts.ts:206-214,218-221,245,254-299,310` |
| L11 | 设备模式的取数列名写死在 `pick(row, ...)` 候选列表里（device_no/task_no/设备编号、parent_device_no/父设备编号、plan_finish_date/计划完成日期等）；明细弹窗字段名（子项目、类型、计划开始日期……完成情况）也在这里拼装 | `project-cockpit/utils/equipmentGanttAdapter.ts:53,59-62,71-134` |
| L12 | 设备状态规则写死：30 天临期，风险分高/中/低，5 种状态文字；按数据源当天日期计算 | `project-cockpit/utils/equipmentRuntimeStatus.ts:4-28` |
| L13 | 项目模式的取数列名写死在 `firstIndex(...)` 里；层级按 major_project/subproject 汇总 | `screens/hooks/cardDataMapper.ts:162-207`；`project-cockpit/utils/majorProjectAggregator.ts` |
| L14 | 两种模式在弹窗组件里分支；`HierarchicalGantt` 用 `equipment` 开关决定左宽 720、行高 72、颜色等默认值 | `project-cockpit/components/ProjectDetailGanttModal.tsx:58,69-76,101-103`；`project-cockpit/components/HierarchicalGantt.tsx:50,102-112,171-172` |
| L15 | 甘特外观和视图选项的解析函数 | `project-cockpit/components/projectGanttBoard.helpers.ts:64`（resolveGanttStyleOptions）、`:128`（resolveGanttViewOptions） |
| L16 | 已超过 800 行的文件：`ComponentRenderer.tsx` 1745、`ScreensPage.tsx` 1523、`componentLibrary.ts` 1575、`screenHeader/ScreenHeader.tsx` 1170；接近上限的：`ProjectGanttBoard.tsx` 701、`PropertyPanel.tsx` 687、`charts.ts` 651、`HierarchicalGantt.tsx` 640 | `wc -l` |
| L17 | 大屏接口前缀 `/api/screens`。POST 创建：`:793`，`validateForWrite` 在 `:799`，强制密级在 `:806-819`，审计在 `:871`。PUT 保存：`:876`，编辑锁检查在 `:896`。另有发布 `:973`、回滚 `:1040`（审计 `screen.rollback`，`:1089`）、版本列表 `:283`、版本比较 `:305` | `web/rest/ScreenResource.java:70` 等 |
| L18 | 只有发布和回滚时写版本（`screenVersionRepository.save` 只在 `:1025`、`:1082`），创建、导入、保存草稿都不写版本 | `web/rest/ScreenResource.java` |
| L19 | 表 `analytics_screen` 以 text 存 `components_json`/`variables_json`/`pages_json`/`carousel_json`/`v2_spec_json`，另有 classification、domain_id、owner_dept_code、updated_at。`analytics_screen_version` 结构相同，另加 version_no、status | `domain/AnalyticsScreen.java:18`；`domain/AnalyticsScreenVersion.java:14` |
| L20 | 本模块 Liquibase 用四位序号命名：最新是 `0055_audit_outbox.xml`，`master.xml` 有 55 个 include | `src/main/resources/config/liquibase/` |
| L21 | 后端写入校验 | `service/ScreenSpecValidator.java`（validateForWrite） |
| L22 | 审计写法：`screenAuditService.log(screenId, userId, action, before, after, requestId)`；已有动作包括 `screen.create`、`screen.migrate`、`screen.rollback`。在 dts-admin 资源中没有搜到 `screen.*` 的登记 | `web/rest/ScreenResource.java:871,1089` |
| L23 | 交付 JSON 用 `"databaseId": "{{DATABASE_ID}}"` 占位（设备跟踪屏有 15 处）；前端没有批量替换；后端遇到未替换的占位不会悄悄丢掉 SQL；交付步骤写的是“导入大屏，把 `{{DATABASE_ID}}` 绑定到实际查询数据库” | `worklog/v2.2.3/s10/datagovernance/05-applications/eqp/current/gpmc-eqp-tracking-20261026-r3.json`；`service/AnalyticsConsumerClassificationService.java:758`；`worklog/v2.2.3/s10/_tools/datagovernance/reports/legacy/README-before-reorganization.md:39` |
| L24 | 交付大屏共 19 个 JSON（PJM 12 张 + 旧设备屏 1 张、EQP 2 张、财务 4 张），每张 13–66 个组件，组件 id 全部是固定英文名，没有自动生成的 id。顶层 `id` 除两个设备跟踪屏为空外都有值（如 `gpmc-overview-v4`、`s10-fin-research-fund`），全部是 schemaVersion 1。最大的文件 86,856 字节（`gpmc-strategic-overview-v4.json`） | `worklog/v2.2.3/s10/datagovernance/05-applications/{pjm,eqp,finance}/current/`（盘点时的旧设备副本已合并，历史配置从 Git 追溯） |
| L25 | `it/README.md` 目前写着“大屏以 06patch 为准”：由 `sync_screens_from_06patch.py` 逐字节复制，`check_content.py` 发现复制件被改会报错 | `worklog/v2.2.3/s10/_tools/datagovernance/reports/legacy/README-before-reorganization.md:31-33` |
| L26 | `check_screens.cjs` 用本分支前端的导入流程校验大屏 JSON | `worklog/v2.2.3/s10/_tools/datagovernance/reports/legacy/README-before-reorganization.md:53` |
| L27 | 生成脚本：`generators/finance/build_finance_screens.py`；`generators/eqp/build_risk_screen.py` 只作历史保留 | `worklog/v2.2.3/s10/_tools/datagovernance/` |
| L28 | 可复用的前端部件：`components/DatabaseIdPicker.tsx`、`components/CreateScreenIntakeModal.tsx`、`components/VersionHistoryPanel.tsx`（512 行）、`components/GlobalVariableManager.tsx`；配置表单的自定义编辑器 `configSchema/editors/`（AxisConfigEditor、LegendConfigEditor、ColumnStyleEditor、`columnStyleSourceColumns.ts`） | `screens/` 下对应文件 |
| L29 | 大屏密级分两层：`manual_classification_floor` 是人工设置的最低密级；`classification` 是实际密级，按大屏引用的数据来源向平台重新计算，不低于人工最低密级。创建、PUT 保存、回滚后都调用 `prepareScreenClassification` → `prepareScreenDraft`。来源没识别出来（如 `{{DATABASE_ID}}` 未绑定）记为 `BLOCKED_UNRESOLVED`，上游来源密级未定记为 `BLOCKED_UPSTREAM`，其他失败记为 `BLOCKED_SOURCE`；这时实际密级取“原实际密级”和“人工最低密级”中较高的，快照清空，导出被拒，预览和消费要求快照有效。编辑器里的密级只表示人工最低密级，走 `PATCH /{id}/classification`，后端拒绝降到实际密级以下。PUT 请求体里的 `classification` 不会被读取 | `web/rest/ScreenResource.java:806-819,962,1366-1409,2533-2547`；`service/AnalyticsConsumerClassificationService.java:245,291-355,407`；前端 `screens/components/screenHeader/ScreenHeader.tsx:581-600` |
| L30 | 并发保存现状：编辑锁按用户判断（`currentBlockingLock(screenId, userId)`），同一用户在另一个标签页不受限。编辑器保存总带 `_conflict`（基线的 `updatedAt`、组件、变量、画布属性）；后端发现大屏的 `updatedAt` 晚于基线时，按组件做三方合并（组件增删也能正确处理），改到同一组件或同一属性时返回 409 `SCREEN_UPDATE_CONFLICT`。这套检查只覆盖组件、全局变量和画布的 7 个属性；`pages`、`carouselConfig`、`v2Spec`、`domainId` 不在内，旧基线保存时直接用请求体里的值。`ScreenResource` 类上有 `@Transactional`，但实体没有 `@Version`，保存时也不锁行 | `web/rest/ScreenResource.java:71,893-905,1868-1960,2041-2075`；`domain/AnalyticsScreen.java:19`；前端 `screens/components/screenHeader/ScreenHeader.tsx:568-572`、`screenHeader/helpers.ts:30-49` |
| L31 | 设备甘特按数据库当天日期工作：`useEquipmentDay` 对同一个查询数据库、同一个查询上下文执行 `SELECT CURRENT_DATE AS equipment_today`，每 30 秒和窗口获得焦点时刷新；读不到时显示“无法读取数据源当前日期”，不退回电脑时间。日期通过 `EquipmentDateContext` 传给今日线、`resolveEquipmentTaskDates`（逾期/延期/提前天数）和明细弹窗。查询结果有计划完成、实际完成两列时，适配器按数据库当天重算状态，覆盖模型列 `delay_days`、`is_overdue_open` 等；没有这两列时才读模型列 | `project-cockpit/utils/useEquipmentDay.ts:10-60`；`project-cockpit/components/ProjectDetailGanttModal.tsx:69-86`；`project-cockpit/components/equipmentGanttDates.helpers.ts:17-40`；`project-cockpit/utils/equipmentGanttAdapter.ts:54-57,98-110` |
| L32 | 除设备方式外，甘特图都在用电脑时间：项目汇总方式和 `renderMode=board` 的实际条“至今”终点、今日线用 `Date.now()`，时间轴也会拉到电脑当天；普通甘特图（不设 `renderMode`）用 `new Date()` 和 `Date.now()`。`resolveEquipmentTaskDates`、`buildEquipmentGanttProjects` 的 `now` 参数默认值是 `Date.now()`，漏传时会悄悄用电脑时间。只有数据库数据源的查询结果带 `databaseId`；组件库默认甘特是写在配置里的静态任务，项目管理指挥中心模板的甘特用接口数据源，两者都没有数据库可查日期。三张交付大屏的甘特都是数据库数据源，每屏一个。`specialCharts.tsx` 已有 787 行 | `project-cockpit/components/ProjectGanttBoard.tsx:471,480`；`HierarchicalGantt.tsx:154,473`；`GanttTimeline.tsx:77,145`；`equipmentGanttDates.helpers.ts:17`；`equipmentGanttAdapter.ts:52`；`screens/renderers/echarts/specialCharts.tsx:57-77,91,106-107`；`screens/hooks/useCardDataSource.ts:572`；`screens/componentLibrary.ts:67-78`；`screens/projectManagementCommandCenterTemplate.ts:636-643` |
| L33 | 项目汇总甘特的延期天数取自模型列，前端不重算：交付屏 SQL 取 `COALESCE(d.delay_days, 0) AS "延期天数"`。`biz_dwd_project_node_v2` 是物化表，`delay_days` 在构建时算：已完成为“实际完成 − 计划完成”；未完成且计划日已过时为 `COALESCE(last_update_time, current_date) − plan_date`。没填过更新时间的未完成节点，延期天数停在构建那天 | `worklog/v2.2.3/s10/datagovernance/05-applications/pjm/current/gpmc-execution-board-v4.json`（甘特 SQL）；`.../it/pjm/models/current/models/dwd/biz_dwd_project_node_v2.sql:1,32-39` |
| L34 | 还有别的组件读建模当天的 `delay_days`、`is_due`：执行看板屏的逾期排行表 `gpmc-execution-top-overdue`（`delay_days`）、逾期率卡 `gpmc-execution-kpi-overdue-rate`（`is_due`）；战略总览屏 5 个组件；执行下钻屏 4 个组件。模型里的是否完成、是否超期完成、是否未完成来自完成情况字典，不依赖日期。执行看板屏现在的源头是 06patch `it/pjm/screens/gpmc-execution-board-v4.json` | `.../it/pjm/screens/current/project-management/gpmc-execution-board-v4.json`、`gpmc-strategic-overview-v4.json`、`gpmc-drill-execution-v4.json`；`biz_dwd_project_node_v2.sql:72-83`；`.../it/screens-from-06patch.json:74-75` |
| L35 | 2026-10-31 S4调查基线为 `f00edb66e`，与L1–L34的历史基线分开。GitNexus CLI可启动，但门户query未给出可用执行流；本轮逐项读源码，未修改产品符号 | 84.99 `/opt/prod/s10/v2.2.3`；根AGENTS；S4共享设计§1 |
| L36 | 大屏管理仍按domainId筛选；门户已有左侧目录、右侧已发布内容和全屏容器 | `screens/ScreensPage.tsx`、`DataPortalPage.tsx`、`PortalPreviewFrame.tsx` |
| L37 | 已有门户目录和内容绑定实体／表，0053迁移和/api/data-portal CRUD；深度6、200目录、1000绑定为现有上限 | `domain/AnalyticsDataPortalDirectory.java`、`AnalyticsDataPortalItem.java`；`service/DataPortalService.java`、`web/rest/DataPortalResource.java` |
| L38 | 已有门户编排抽屉、树构建和兼容路由；别名、角色首页和显式排序UI需补齐，未指定目标不自动选角色首页 | `screens/DataPortalEditorDrawer.tsx`、`dataPortalTree.ts`、`DataPortalPage.tsx`；前端 `routes/sections/dashboard/static-routes.tsx` |
| L39 | 门户GET当前返回原始snapshot，前端与已发布可读内容求交；需补服务端过滤、统一首页／深链和撤销处理 | `DataPortalResource.get`、`DataPortalService.snapshot`、`buildDataPortalTree` |
| L40 | 大屏与门户菜单有既有分离迁移；必须保留菜单ID和可见性；已有跨屏选择和内部视图钻取可复用 | admin `20260830-01_separate_screen_management_and_data_portal.xml`；`ScreenJumpPicker.tsx`、`ScreenRuntimeContext.tsx` |
| L41 | 本会话已确认未共享屏仅创建人和系统管理员可查；导航首页／目录不能自动授权；S1同ID合并是门户引用的兼容前提 | 用户共享规则；`ScreenPermissionService`；本Sprint R2、D1、S4设计§3 |
| L42 | 部门数据隔离与唯一deptCode已有Sprint107-F3/F4规划，台账仍DRAFT；Sprint107-F3首批只覆盖项目执行屏与同源驾驶舱，S4不能假设全部屏已有部门隔离 | [Sprint107-F3](../sprint107/features/F3-同一大屏按部门显示数据/README.md)、[Sprint107-F4](../sprint107/features/F4-全平台统一部门编码/README.md)；S4共享设计§1.1 |

**开放问题**（勘察没有定论，需要用户或实施期确认）：

- **Q1** 现场能否把导出的大屏 JSON 带出来？这决定 S0-T02 怎么做。
- **Q2** D15“大屏源头改回 v2.2.3”从什么时候开始？是不是现场升级到 v2.2.3 后就停用 `sync_screens_from_06patch.py`？
- **Q3** 现场现在怎么绑定 `{{DATABASE_ID}}`：逐个组件选，还是导入前改文件？只影响 S1-T06 的说明和培训，不影响实现。
- **Q4** 甘特图状态现在由前端按数据源当天日期算（L12）。新屏改成由模型输出状态列（S3-T03 的 `column` 方式）、老屏继续用内置规则，是否接受？不管答复如何，今日线、延期天数和明细弹窗都按数据库当天日期计算（D19，已定）；Q4 只决定状态文字和颜色从哪里来。
- **Q5** 分析服务的 `screen.*` 审计动作要不要在 dts-admin 审计字典登记（不变量 D2）？勘察没在 dts-admin 找到现有登记，实施前先确认现有 `screen.*` 审计是怎么分类的。
- **Q6** 现场什么时候升级到 v2.2.3？这决定 S1-T07 的现场验证时间。
- **Q7**（2026-10-28 已答复：按建议做，见 D21、S3-T07）项目汇总甘特的延期天数是构建那天的值（L33），不符合 D19。

F2 的 C01–C24 现状证据见[ODS 共享设计 §2](assets/03-ODS兼容迁移与重建流程设计.md#2-已核实的现状页面为起点)；源码勘察基线 2d332fcfb 保留，2026-11-01 从候选方案迁入。
F2已在前轮执行旧表局部画像和现有部署页面审计，但新功能未验收；本轮dm原型35状态仅为审阅。新需求/差距见[设计04](assets/04-dm原型差距与建模工作区补齐设计.md)，不借F1或旧UI结果声称已实现。

## 6. 架构决策 (ADR)

状态：“建议”表示开工前需要用户确认，“已定”表示用户已经决定。

| # | 决策 | 选择 | 理由 | 影响 | 状态 |
|---|---|---|---|---|---|
| D1 | 导入新版的方式 | 合并到当前大屏，更新同一个大屏 ID，不新建 | 新建会丢掉现场调整、授权、公开链接和跳转引用（L1、L2） | S1 全部 | 建议 |
| D2 | 比较什么 | 三份配置：**底稿**（上次导入的原始 JSON，未绑定数据库）、**现场版**（当前草稿）、**新版**（这次导入的 JSON）。组件按 id、变量按 key、页面按 id 对应；组件内部按属性路径比较；数组当作一个整体值 | 组件 id 稳定（L24）；数组逐项合并容易出错，而且组件里的数组都很短 | S1-T01 | 建议 |
| D3 | 合并在哪里算 | 前端算，复用 `screenConfigDiff.ts` 里的组件表和变量表工具，新文件 `screenConfigMerge.ts`。后端只保存底稿，并按现有写入校验保存合并结果，一个事务完成 | 规范化和比较代码都在前端（L3、L5），不再另写一套比较引擎（A4） | S1-T01/T02 | 建议 |
| D4 | 底稿存在哪里 | 新表 `analytics_screen_import`，每次导入一行，最新一行就是当前底稿；不复用 `analytics_screen_version` | 版本表只记发布和回滚（L18），混进去会让发布历史和回滚列表出现没发布过的内容。导入记录描述的是“上游给了什么”，和版本不是同一件事，不算另造一套版本系统 | S1-T02 | 建议 |
| D5 | 合并结果写到哪里 | 写入草稿，不自动发布；发布照常走现有发布门禁。导入记录同时保存导入前的草稿，用于撤回 | 现场要先看效果再发布；撤回不能依赖发布版本 | S1-T02/T05 | 建议 |
| D6 | 怎么认出同一来源 | 用 JSON 顶层 `id` 作为来源标识 `sourceKey`（ASCII，`^[a-z0-9][a-z0-9._-]{0,127}$`）；两个设备跟踪屏补上 `gpmc-eqp-tracking`；`revision` 取文件名去掉扩展名 | 18 张已有顶层 id（L24）；不往 JSON 里加新字段，避免被规范化丢掉 | S0-T03、S1-T02/T04 | 建议 |
| D7 | 老大屏没有底稿怎么办 | 可以另选“上一版 JSON”当底稿；也没有时按两方比较，所有不同之处都要确认，并提供按类别批量选择。默认值：位置大小、外观文字、其他用现场；数据与 SQL、交互用新版 | 现场已有大屏都是在本功能之前导入的。默认值按“开发侧主要改数据，现场主要改外观”设定，S0-T02 有画像后再复核 | S1-T01/T03 | 建议 |
| D8 | 密级 | 分两层处理（L29）：**人工最低密级**不参与合并，保留现场值，文件里的 `classification` 不写入，合并和撤回都不会降低它。**实际密级**不承诺不变：合并或撤回保存后，和 PUT 一样按新的数据来源重新计算并校验，可能升高，也可能降低（不低于人工最低密级）；来源识别不了或上游密级未定时，大屏进入“密级受阻”，导出被拒，直到补齐。抽屉事先提示“合并后会重新计算实际密级”；保存后显示前后对比，受阻时显示原因；导入记录和审计记下前后值。新版文件标注的密级高于人工最低密级时，提示到现有密级入口提高，不自动改 | 用户 2026-10-28 规则：“保留人工设置的最低密级，但新数据来源仍须重新派生、校验，不能承诺实际密级始终不变”；密级是独立的合规控制（不变量 D1） | S1-T01/T02/T03/T05 | 已定 |
| D9 | 数据库占位 | 已有组件按普通规则处理（底稿和新版都是占位、现场已绑定时，自然保留现场值）。新增组件的占位：本屏只用一个数据库时自动用它，用了多个就让用户选。新建导入时统一选一次数据库 | 现在 15 处占位要逐个绑定（L23） | S1-T01/T06 | 建议 |
| D10 | 编辑原始配置 | 属性面板加“编辑配置 JSON”：id 和 type 只读；应用前跑前端规范化并显示差异；走现有更新组件的操作，可以撤销；不加新页面 | 表单没有的配置项不必回外面生成整屏（L8） | S2-T01 | 建议 |
| D11 | 跨大屏复制 | 复制时同时写本浏览器 `localStorage`，系统剪贴板能用时也写；在另一张大屏粘贴时读 `localStorage`；另提供“粘贴组件 JSON”文本框。粘贴总是生成新 id | 现在的剪贴板是页面内存（L6）；现场若是 HTTP，Chrome 95 的系统剪贴板接口不能用，只能当增强 | S2-T03 | 建议 |
| D12 | 甘特图取数列 | 保留“项目汇总/设备父子层级”两种方式作为预设；新增“字段对应”配置 `ganttFields`（逻辑字段 → 列名）。不配置时按现有候选列名取，老大屏显示不变 | 先解决“列名写死”（L11、L13），不在本 Sprint 重写层级结构 | S3-T01/T02 | 建议 |
| D13 | 甘特图状态 | 新增 `ganttStatusMode`：`builtin`（默认，现有规则，临期天数可配 `ganttDueSoonDays`，默认 30）或 `column`（读 SQL 输出的状态列，按“值 → 颜色/文字”表上色）。`column` 方式只决定状态文字和颜色，时间相关的计算见 D19 | 业务规则放进模型，改规则不必改前端（L12） | S3-T03 | 建议（Q4） |
| D14 | 明细弹窗字段 | 新增 `ganttDetailFields`（有序列表：列名 + 显示名）；不配置时用现有固定字段 | 弹窗字段现在写死（L11） | S3-T04 | 建议 |
| D15 | 大屏 JSON 的源头 | 改回 v2.2.3 `it/` 维护，停用 06patch 单向复制和复制件禁改检查 | 用户 2026-10-28：“现场06patch会退役，现在以v2.2.3为主” | S0-T03 | 已定方向，开始时间待 Q2 |
| D16 | 分支 | 只在 v2.2.3 做，不移植 06patch | 同上 | 全部 | 已定 |
| D17 | 组件 ID 稳定 | 生成脚本里组件 id 固定，不按序号生成；`check_screens.cjs` 和上一交付版比较组件 id，删除或改名的组件必须写进交付说明 | 合并靠组件 id 对应，id 一变就会被当成“删一个、加一个” | S0-T03 | 建议 |
| D18 | 合并与撤回的边界 | 按[合并规则 §10](assets/01-合并规则与示例.md#10-边界情况) 处理四类边界：① 底稿没有、现场和新版都有同一 ID：内容相同当作一个；类型相同就逐属性比较、差异都要确认；类型不同必须人工选，没有默认值。② 连续撤回：只能撤回“当前底稿”那一条，撤回后上一条成为当前底稿，可以继续撤回，每一步都要核对草稿没再改过；不支持“撤回的撤回”，要重新应用就再导入一次。③ 历史底稿清理：只按没撤回的记录计数，最近 20 条保留两段 JSON，第 21 条额外保留原始文件，已撤回的记录清空两段 JSON，保证连续撤回到底时底稿还在；底稿仍然缺失时按“没有底稿”处理。④ 并发保存：合并、撤回、PUT 共用一个写入步骤，先锁大屏这一行再检查和写入；合并核对 `updatedAt` 和底稿，撤回核对草稿内容 sha256；合并或撤回后编辑器重新加载并重置基线；其他标签页的旧基线保存交给现有 `_conflict` 机制，并把它补到页面、轮播、v2 扩展三项（L30 的缺口），否则旧标签页一保存就会把新版的页面改回去 | 用户 2026-10-28 规则：“补齐双方独立新增同一 ID、连续撤回、历史底稿被清理、并发保存等边界” | S1-T01/T02/T03/T05 | 规则已定，做法建议 |
| D19 | 甘特图时间 | 今日线、逾期/延期天数、临期判断、明细弹窗里的偏差，一律按数据库当天日期计算（复用 `useEquipmentDay`，L31），不读模型里构建当天算好的延期列，也不退回电脑时间；读不到数据库日期时和现在一样显示提示。改用状态列（D13 的 `column`）后也不例外 | 用户 2026-10-28 规则：“即使改为读取状态列，今日线、延期和弹窗仍须保持数据库时间口径” | S3-T03/T04 | 已定 |
| D20 | 其他甘特图的日期 | 所有甘特图都改用数据库当天日期：项目汇总方式、`renderMode=board`、普通甘特图和设备方式一样复用 `useEquipmentDay`（L31），今日线、实际条“至今”的终点、时间轴右端都用它，不再用电脑时间（L32）。读日期时和读不到时的表现和设备方式一样。数据源不是数据库（静态任务、接口数据源）时没有数据库日期可读：不画今日线，进行中的任务不画到“今天”，也不用电脑时间。数据库数据源的甘特在电脑日期和数据库日期相同时显示不变。项目汇总方式的延期天数见 D21 | 用户 2026-10-28 决定“都改用数据库日期”；现场电脑时间可能不准，同一张屏上不能有两个“今天” | S3-T06 | 已定 |
| D21 | 项目汇总的延期天数 | 交付屏 SQL 用模型里的同一个公式在查询时算：已完成为“实际完成 − 计划完成”；未完成且计划日已过为 `COALESCE(last_update_time, CURRENT_DATE) − plan_date`。只把建模时的 `current_date` 换成查询时的 `CURRENT_DATE`，“填过更新时间的按更新时间截止”不变；前端不重算，模型不改。同一张执行看板屏上的逾期排行表、逾期率卡也读建模当天的值（L34），一并改。战略总览屏、执行下钻屏不在本 Sprint | 用户 2026-10-28 同意 Q7 的建议；符合 D19；同一张屏上只有一个“今天” | S3-T07 | 已定 |
| D22 | 门户业务分层 | 数据域保留，采用总览→部门→明细默认阅读路径，允许专题少一层；不复制部门／项目屏 | 用户2026-10-31认可分析并要求新增Story | S4全部 | 已定方向 |
| D23 | 入口与复用 | 大屏入口双视图复用已有DataPortalPage业务；保留旧/bi/portal路径、菜单ID与受众，不增加第三套门户 | L36–L40，兼顾领导入口与既有菜单分离 | S4-T01/T05 | 实现方案待T01冻结 |
| D24 | 首页与下钻 | 按合法角色／部门首页、门户默认、首个可读项选择；显式目标先验权；受控传参、面包屑与历史恢复 | R11/R14；参数不能变成权限来源 | S4-T01/T03/T04/T07 | 详细规则建议，见共享设计 |
| D25 | 门户权限 | 复用原ACL、发布态、密级和数据范围；编排不授权；未共享只允许创建人／系统管理员；撤销后台即时拒绝，浏览器≤60秒清理 | 用户既定共享规则，L39/L41 | S4-T04/T05/T09 | 权限原则已定；刷新预算待实测 |
| D26 | 存储与版本 | 扩展原目录／绑定和最小首页设置，保持ID；配置按现有保存方式生效，不新增门户发布／资产登记引擎 | L37，A3/A4；S1更新仍用同一屏 | S4-T01/T03/T08 | 复用原则已定；物理字段待T01 |

F2 维度建模页面决策（2026-11-02）：依据[dm原型一致性审查](features/F2-ODS兼容迁移与重建/review/20261102-dm原型一致性审查.md) §4，原则是"尽量与 dm 原型一致，模型设计页面保持简单"。下表"选择"列是审查给出的建议，用户确认前不得按"已定"实施。

| # | 决策 | 选择 | 理由 | 影响 | 状态 |
|---|---|---|---|---|---|
| F2-UD1 | 模型编辑方式 | 同页编辑，只有一个"保存"（定义和加工配置一起存），去掉 4 个步骤按钮；旧链接 `step`/`view` 只定位区块 | 原型是一页直接编辑；后端首次保存已能一次提交，已有模型补一次保存接口（审查 B01）即可。会推翻设计 04"保留业务分步"的选择 | F2/S3/T01、T03 | 建议（待用户确认） |
| F2-UD2 | 构建与发布入口 | 工具栏一个"发布"按钮，弹窗左侧页签为"检查 → 构建（物化）→ 发布版本"；目标数据源/Schema 只读，不提供"覆盖目标表" | 外观照原型；顺序按 DTS 规则先构建后发布；ODS 默认保留数据 | F2/S3/T05 | 建议（待用户确认） |
| F2-UD3 | 汇总/应用表修饰词 | 先不做；基本信息只显示统计粒度和统计周期 | 后端模型没有修饰词字段，新增需改模型定义和导入导出（审查 B03） | F2/S3/T03 | 建议（待用户确认） |
| F2-UD4 | 整页模型列表 | 不再作为默认页签；批量构建、发布、归档放进对象树顶部的"批量操作"入口 | 原型默认是对象树 + 编辑器；批量功能仍需保留 | F2/S3/T02 | 建议（待用户确认） |
| F2-UD5 | "导出""模型开发"按钮 | "模型开发"作为代码模式入口；"导出"等 F2/S5/T03 完成后再加，完成前不显示 | 不放会让人误以为能用的按钮 | F2/S3/T05、F2/S5/T03 | 建议（待用户确认） |

## 7. 端到端接口约定

主流程：编辑器“导入新版” → 前端合并 → 后端保存草稿和导入记录。

| 层 | 位置 | 要点 |
|---|---|---|
| UI 入口 | 大屏编辑器顶部“更多 → 导入新版”；列表页“导入”发现同来源时提示合并；版本历史面板加“导入记录”页签 | 不加菜单，不加页面（B1） |
| 前端计算 | `screens/screenConfigMerge.ts`：`mergeScreenConfigs(base, local, incoming)` → `MergeResult`；`applyMergeChoices(result, choices)` → `ScreenConfig` | 见 [合并规则](assets/01-合并规则与示例.md) |
| API | `GET /api/screens/{id}/imports/latest`、`GET /api/screens/{id}/imports`、`POST /api/screens/{id}/imports`、`POST /api/screens/{id}/imports/{importId}/revert`、`GET /api/screens/import-sources/{sourceKey}`；`POST /api/screens` 增加可选 `importSource` | 请求和响应字段见 [S1 README](features/F1-大屏重构/stories/S1-导入新版保留现场调整/README.md#接口约定) |
| Service | `service/ScreenImportService`（新）；把 PUT 的写入步骤抽成可共用的方法，PUT、导入合并、撤回都用它，不复制 | 先锁大屏这一行，再做编辑锁、`updatedAt`/内容 sha256 检查、`validateForWrite`；保存后按新数据来源重新计算实际密级（L29、D8）；边界见 D18 |
| 数据 | `analytics_screen_import` | `idx(screen_id, id desc)`、`idx(source_key)`；外键关联 `analytics_screen(id)` |
| 迁移 | `0056_screen_import.xml`，加入 `master.xml` | 只建新表，不改已有表 |
| 审计 | `screen.import.create`、`screen.import.merge`、`screen.import.revert` | 是否要在 dts-admin 登记见 Q5 |

S2、S3 只改前端，保存走现有 PUT，不加接口。

S4复用 `/api/data-portal`，扩展运行态／管理态、编排和首页规则；完整草案、前后端数据职责和参数安全见[门户分层浏览设计](assets/02-数据门户分层浏览设计.md#4-页面数据与接口草案)，编码前由S4-T01冻结。不能将下面S1的G1通过状态扩展解释为S4接口已通过。

F2 沿用现有构建计划预览、模型发布单和导入批次构建入口，拟扩展 ODS 准备信息、真实目标/结构指纹、映射版本与恢复状态，详见[ODS 设计 §7](assets/03-ODS兼容迁移与重建流程设计.md#7-后端职责接口和恢复约束)。
S1 的接口/状态需由 F2/S0 冻结，重建/位点/恢复需由 F2/S2/T01 验证；上文 F1 的接口通过记录不能扩展解释为 F2 已通过。

## 8. Gate Registry

| Gate | 项目 | 状态 | 证据 | 未过则关联 Task |
|---|---|---|---|---|
| G0 | 交付基线 | GAP | [it/baseline.md](it/baseline.md) | S0-T01 |
| G0 | 领域与数据画像（现场实际改了什么） | GAP | `assets/domain-profile.md`（待建） | S0-T02 |
| G0 | 领域不变量自检 | PASS | §9 | - |
| G1 | 接口约定贯通 | PASS | §7、S1 README | - |
| G1 | 非功能预算 | GAP | [assets/nfr-budget.md](assets/nfr-budget.md)，已写，验证待 S1-T07 | S1-T07 |
| G3 | 发布安全 | PENDING | `assets/release-plan.md`（S1-T07 产出） | S1-T07 |
| G4 | 可运维性 | PENDING | `assets/runbook.md`（S1-T07 产出：导入合并操作说明与撤回） | S1-T07 |
| G4 | DoD 验收 | PENDING | `it/` | S1-T07 |
| G0 | S4角色、实例、三层屏及存量门户样本 | GAP | [S4基线](it/baseline.md#s4-增量基线2026-10-31) | S4-T02 |
| G1 | S4详细设计／接口／测试与预算 | GAP | [共享设计](assets/02-数据门户分层浏览设计.md)、[S4验收](it/F3-大屏门户与管理验收.md) | S4-T01/T02 |
| G2 | S4实现、开发验证和评审 | IN_PROGRESS | 尚未实现 | S4-T03–T09 |
| G3 | S4正式交付与恢复演练 | PENDING | 尚未构建／演练 | S4-T08/T10 |
| G4 | S4 QA、页面／业务验收及运维 | PENDING | TC35–TC58全部NOT_RUN | S4-T10 |

| G0 | F2 旧 ODS/接入画像与可验收基线 | GAP | [F2 基线](it/baseline.md)、[共享设计](assets/03-ODS兼容迁移与重建流程设计.md) | F2/S0/T01–T02 |
| G1 | F2 结构迁移与目录/标签/引用/文件协议 | GAP | 设计03/04有待冻结字段、容量和恢复规则 | F2/S0、S2/T01、S3/T01、S4/T02、S5/T01 |
| G2 | F2 实现与开发验证 | IN_PROGRESS | S1–S5已进入实施，最新改动待统一验证，新功能测试未执行 | F2/S1–S5 |
| G3 | F2 正式交付、部署与恢复演练 | PENDING | 未执行 | F2/S1/T04、F2/S2/T03 |
| G4 | F2 QA 与真实页面/业务验收 | PENDING | ODS22+DM24全部NOT_RUN | F2/S1/T04、S2/T03、S3/T06、S4/T05、S5/T04 |

上述既有 PASS 仅覆盖列出的 F1 范围，F2 按自身 Gate 独立判断。

## 9. 领域不变量自检

| 不变量 | 本 Sprint 的做法 |
|---|---|
| A1 改符号前跑 `gitnexus_impact` | 各任务列出要分析的符号；编码前必须执行upstream impact，HIGH/CRITICAL先报告，过期索引先更新。S0–S3历史工具记录保留；S4当前CLI可启动但定位有盲区（L35），补源码调用证据，不豁免工具要求或宣称零影响 |
| A4 不造平行实现 | 合并复用 `screenConfigDiff.ts` 的组件表和变量表工具（D3）；保存复用 PUT 的写入步骤；底稿表的理由见 D4 |
| A5 提交前 `gitnexus_detect_changes` | 每次提交前检查staged范围；S4仅文档也须执行，不用历史工具限制豁免 |
| B1 复用既有入口 | S0–S3仍用编辑器／列表／版本面板；S4以共享组件支持大屏双视图并保留旧门户路由，不新增全局菜单或重复门户，必要可达性变更走admin事实源 |
| B4 分页 | 导入记录列表每页 10 条 |
| B5 单文件不超过 800 行 | `ComponentRenderer.tsx`、`ScreensPage.tsx`、`ScreenHeader.tsx` 已经超标（L16），本 Sprint 不让它们继续增长，新逻辑放新文件 |
| B6 Chrome 95 | 系统剪贴板只作增强（D11）；sha256 由后端计算，不依赖 `crypto.subtle`（HTTP 下不能用） |
| B7 同步 `*.source-contract.test.ts` | 改到 ScreensPage、ImportPreviewModal、PropertyPanel 时同步更新对应的 source 测试 |
| C1/C5/C6 迁移命名、索引、ASCII 编码 | 沿用本模块的四位序号命名（L20）；建表时写明索引；`sourceKey` 校验 ASCII |
| D1 密级与业务标签分离 | 人工最低密级不参与合并；实际密级只由现有密级计算得出，合并和撤回不直接写它（D8） |
| D2 审计登记 | 新增三个审计动作，登记方式见 Q5 |
| D4 权限粒度 | 沿用 read/write/export：读导入记录要 read，导入合并和撤回要 write（即现有 `canEdit`） |
| E3/E4 查询与批量 | 导入记录列表分页；新版 JSON 大小上限 2 MB |

## 10. Feature（EPIC）与Story列表

| Feature（EPIC） | Story数 | Task数 | 状态 |
|---|---|---|---|
| [F1 大屏重构](features/F1-大屏重构/README.md) | 4 | 20 | IN_PROGRESS；统一验收未完成 |
| [F2 数据建模完善与ODS迁移重建](features/F2-ODS兼容迁移与重建/README.md) | 6 | 24 | IN_PROGRESS；S0实测/设计中，S1–S5已进入实施，最新改动待统一验证 |
| [F3 大屏门户与管理一体化](features/F3-大屏门户与管理一体化/README.md) | 2 | 12 | DRAFT；承接S4，新增S0；READY=2、DRAFT=10 |
| [F4 数据治理后续优化](features/F4-数据治理后续优化/README.md) | 0 | 0 | DRAFT；仅候选范围，未排期 |

以下首先列出 F1 的四个 Story，门户Story已单独归F3，不再计入F1。F2 的 Story 另表列出。

| ID | Story | Task 数 | 优先级 | 状态 |
|---|---|---|---|---|
| [S0](features/F1-大屏重构/stories/S0-基线与大屏来源/README.md) | 基线与大屏来源 | 3 | P0 | IN_PROGRESS（T01 源码完成，TC02 等测试账号；T02、T03 等 Q1、Q2） |
| [S1](features/F1-大屏重构/stories/S1-导入新版保留现场调整/README.md) | 导入新版保留现场调整 | 7 | P0 | IN_PROGRESS（T01、T02 DONE；T03–T06 源码完成；T07 DRAFT） |
| [S2](features/F1-大屏重构/stories/S2-组件配置直接编辑与跨大屏复制/README.md) | 组件配置直接编辑与跨大屏复制 | 3 | P1 | IN_PROGRESS（T01–T03 源码完成） |
| [S3](features/F1-大屏重构/stories/S3-甘特图按配置取数与显示/README.md) | 甘特图按配置取数与显示 | 7 | P1 | IN_PROGRESS（T01 DONE；T02、T04、T06 源码完成；T07 READY；T03 等 Q4；T05 只做评估） |

F2 Story：

| ID | Story | Task 数 | 建议优先级 | 状态 |
|---|---|---|---|---|
| [F2/S0](features/F2-ODS兼容迁移与重建/stories/S0-旧ODS画像与实施基线/README.md) | 旧 ODS 画像与实施基线 | 2 | P0 | IN_PROGRESS |
| [F2/S1](features/F2-ODS兼容迁移与重建/stories/S1-保留数据兼容迁移/README.md) | 保留数据兼容迁移 | 4 | P0 | IN_PROGRESS |
| [F2/S2](features/F2-ODS兼容迁移与重建/stories/S2-目标表重建与数据回补/README.md) | 目标表重建与数据回补 | 3 | P1 | IN_PROGRESS |
| [F2/S3](features/F2-ODS兼容迁移与重建/stories/S3-统一建模工作区与字段编辑/README.md) | 统一建模工作区与字段编辑 | 6 | P1 | IN_PROGRESS |
| [F2/S4](features/F2-ODS兼容迁移与重建/stories/S4-规划标准指标与关系协同/README.md) | 规划标准指标与关系协同 | 5 | P1 | IN_PROGRESS |
| [F2/S5](features/F2-ODS兼容迁移与重建/stories/S5-模型导入导出与辅助工具/README.md) | 模型导入导出与辅助工具 | 4 | P2 | IN_PROGRESS |

F3 Story（S4沿用原编号，未新建重复任务）：

| ID | Story | Task数 | 优先级 | 状态 |
|---|---|---|---|---|
| [F3/S0](features/F3-大屏门户与管理一体化/stories/S0-管理列表与门户接入/README.md) | 管理列表与门户接入 | 2 | P1 | DRAFT |
| [F3/S4](features/F3-大屏门户与管理一体化/stories/S4-数据门户分层浏览与领导首页/README.md) | 数据门户分层浏览与领导首页 | 10 | P1 | DRAFT；T01/T02 READY |

**F2 既有 ODS 依赖顺序（不替代当前数仓规划优先安排）**：S0-T01/T02 → S1-T01 → S1-T02/T03 → S1-T04；S2-T01 可先设计，S2-T02/T03 的实际重建以 S1 稳定和来源恢复能力验证为前提。人员/时间盒待确认。
**F1 顺序**：S0-T01 → S1-T01、S1-T02 并行 → S1-T03 → S1-T04/T05/T06 → S1-T07 集中交付。S2 可以和 S1-T03 并行（S2-T02 等 S0-T01 修好 dependsOn）。S3 独立，可以和 S1 并行。S0-T02、S0-T03 等 Q1、Q2 有答复再开始。

**F3/S4顺序**：T01与T02并行开展设计 → T03/T04接口与权限 → T05/T06最小配置到浏览路径 → T07跨屏下钻；T08方案提前写、真实演练等实现 → T09开发联调 → T10独立QA／业务验收／正式交付。不能等全部下钻完成才首次集成。部门参数复用依赖Sprint107-F3/F4实际交付与启用证明（L42）；前置未满足时禁用受限路径，完整S4不能DONE。

**统计（2026-11-02 F3/F4调整后）**：4 Feature（含治理候选F4）、12 Story、56 Task；DONE=3、IN_PROGRESS=35、READY=3、DRAFT=15、BLOCKED=0。F1为4Story/20Task，F2仍6Story/24Task，F3为2Story/12Task，F4为0Story/0Task。原54项Task状态不变，只新增F3/S0两项DRAFT；新F3未编码或部署。

## 11. 追溯矩阵

下表R1–R9归F1，R10–R15归F3/S4；F2 使用 ODS-R01–R10，独立追溯如下。

| 需求 | Story | 关键 Task | 测试 | 证据位置 |
|---|---|---|---|---|
| R1 | S1 | T01、T03 | TC05–TC10、TC16、TC28、TC31 | `it/` |
| R2 | S1 | T02、T03 | TC11、TC26、TC27 | `it/` |
| R3 | S1 | T02、T05 | TC13、TC26、TC29、TC30 | `it/` |
| R4 | S1 | T01、T03 | TC07、TC16 | `it/` |
| R5 | S1 | T06 | TC08、TC18 | `it/` |
| R6 | S2 | T01、T02 | TC19、TC20 | `it/` |
| R7 | S2 | T03 | TC21 | `it/` |
| R8 | S3 | T01–T04、T06、T07 | TC22–TC25、TC32–TC34 | `it/` |
| R9 | S0 | T01、T03 | TC01–TC04 | `it/` |
| R10 | F3/S4 | T01、T05、T06 | TC35、TC38、TC52 | `it/F3-大屏门户与管理验收.md`，全部NOT_RUN |
| R11 | F3/S4 | T01、T03–T05 | TC35–TC37、TC47 | 同上 |
| R12 | F3/S4 | T03、T06 | TC38–TC40、TC54 | 同上 |
| R13 | F3/S4 | T04、T05 | TC40–TC44、TC47、TC51 | 同上 |
| R14 | F3/S4 | T01、T04、T07 | TC48–TC50 | 同上 |
| R15 | F3/S4 | T08–T10 | TC45、TC46、TC51–TC58 | 同上 |

F2 的需求→设计→Story/Task→22 个用例映射见[Feature](features/F2-ODS兼容迁移与重建/README.md)和[验收计划](it/F2-ODS兼容迁移与重建验收.md#3-验证层次数据和需求追溯)：
S0 建立全部用例输入与预期；S1 覆盖 ODS-TC01–TC14、TC21–TC22 的适用部分；S2 补齐 TC15–TC20 并回归全链。原 ODS-T01–T09 只是历史别名，不重复统计。

## 12. 完成标准

按项目 CLAUDE.md，分四项报告：源码/测试、正式构建/交付包、容器部署、真实页面验收。没做的阶段不能说完成。

- [ ] 源码/测试：TC01–TC15、TC22、TC24、TC27–TC30 的单元和后端测试通过，TC31–TC33 的单元和后端部分通过，TC34 的 SQL 核对通过；`check_screens.cjs` 对 19 张屏通过往返和组件 ID 检查。
- [ ] 正式构建/交付包：从干净工作区、已推送的提交构建；记录提交 SHA、镜像 ID 和包的校验和。
- [ ] 容器部署：84.99 按正式流程部署（须用户确认），`0056` 迁移在已有库上执行成功。
- [ ] 真实页面验收：在 Chrome 95 完成 TC16–TC21、TC23、TC25、TC26 的走查，以及 TC31–TC34 的页面部分，截图存入 `it/`；TC26 证明合并后公开链接和授权不变、人工最低密级不变、实际密级已重新计算，并且可以撤回。

- [ ] S4：TC35–TC58按[验收计划](it/F3-大屏门户与管理验收.md)分层执行；领导首页→部门→明细→返回、权限撤销、旧门户／S1兼容均验收；正式包、容器部署、真实页面／业务分别留证，未执行不得借用S0–S3结果。

- [ ] F2：按[独立验收计划](it/F2-ODS兼容迁移与重建验收.md)证明两条入口、三类来源、保留数据迁移、显式重建/回补及失败恢复；ODS-TC01–TC22 逐项出证据。表结构成功不等于数据就绪，代码/历史测试不能代替正式交付、部署或页面/业务验收。

## 13. 非目标

- 不做多人同时编辑时的实时合并。
- 不做组件内部数组的逐项合并。
- 不移植 06patch。
- 不新增全局菜单或重复门户；S4复用现有页面业务补双视图，保留原路由／菜单ID；不改内容发布门禁，不改PKI登录。
- 不支持在配置里写脚本（例如在 JSON 里写 JS 函数）。
- 图表组件专项只改甘特图；S4做门户编排和浏览，不重写图表渲染器；其他写死的组件（如finance-kit插件）按现场需要往后排。
- 甘特图“项目汇总改用父 ID 树”只做评估（S3-T05），不实施。
- 战略总览屏、执行下钻屏里的延期数仍是建模当天的值（L34），本 Sprint 不改。

- F2 首批只对 PostgreSQL 目标落地表实施迁移；不自动修改外部业务源表，不因复杂差异自动 DROP，不编造历史来源或重置增量位点；其他目标引擎与未验证回补能力不冒称支持。

## 14. 修订记录

| 日期 | 修订 |
|---|---|
| 2026-10-28 | 建立。依据当天讨论：现场离线，导入新版就要重新调整，甘特图等组件写死；用户确认 06patch 退役、以 v2.2.3 为主。只有文档。 |
| 2026-10-28 | 按用户给的三条规则修订：① 密级只保留人工最低密级，实际密级合并后重新计算（D8 改为已定，L29）；② 补齐双方新增同一 ID、连续撤回、历史底稿清理、并发保存四类边界（D18，合并规则 §10，L30）；③ 甘特图改用状态列后，今日线、延期和弹窗仍按数据库当天日期（D19 已定，D20 建议，L31、L32）。新增 TC27–TC32。 |
| 2026-10-28 | 用户确认 D20“都改用数据库日期”：D20 改为已定，范围扩大到项目汇总方式、`renderMode=board`、普通甘特图；数据源不是数据库时不画今日线。拆出 F3-T06，F3-T03 不再等 D20。补充 L32，新增 L33、Q7（项目汇总的延期天数是构建那天的值）、TC33。初估改为 34–49 人日。 |
| 2026-10-28 | 用户同意 Q7 的建议：新增 D21（已定）和 F3-T07，执行看板屏的甘特、逾期排行表、逾期率卡在查询时按数据库当天算延期天数和是否到期，模型不改。新增 L34、TC34。初估改为 35–50.5 人日。 |
| 2026-10-31 | 用户要求把三级大屏／数据门户分析落入新Feature。新增F4、十个任务、共享设计、TC35–TC58与F4基线／预算；补L35–L42、R10–R15、D22–D26和依赖／容量。复用已存在门户，不新增并行实现；仅文档，未编码、构建、部署或业务验收。 |

2026-11-01：按用户要求整合为一个“大屏重构”Feature（EPIC），原F0–F4依次成为S0–S4 Story，Task及TC编号、状态和历史证据保留；新引用采用F1/Sx/Txx。详见[编号映射](features/F1-大屏重构/README.md#4-历史编号与稳定追溯)。

2026-11-01：按用户要求将原 Sprint107 ODS 候选方案迁入 Sprint108，新增 F2“ODS 兼容迁移与重建”Feature（EPIC），参考 F1 拆为 3 Story/9 Task，保留 ODS-R01–R10、ODS-TC01–TC22 与旧 Task 别名映射；原 F1 目录、30 Task、估算和测试结果不变。Sprint 合计 2 Feature/8 Story/39 Task；F2 全部 DRAFT，未编码、正式构建、部署或验收。

2026-11-01追加：按用户要求，在84.99现有06patch迁入库实例用外部Chrome156审计数据建模19路由、88项控件，确认4项部署失败并补齐F2流程、前置修复和验收变体。S0/T01、T02改IN_PROGRESS，其余7Task DRAFT；F1不变。见[审计报告](it/20261101-F2-建模页面审计/README.md)。创建两个隔离QA空表，旧业务ODS只读；未修改程序、镜像、部署文件，未执行新功能22TC或Chrome95/离线验收。

2026-11-01 dm原型补齐：按用户要求参照worklog/prototype/dm，把对象目录/标签、同页模型/字段、指标三栏与规划标准/关系图/概览协同、正式模型元数据导入导出与辅助检查纳入F2。新增S3–S5/15Task，F2显示名扩展、原目录/ID/S0–S2保留，累计6Story/24Task；F1不变。[设计04](assets/04-dm原型差距与建模工作区补齐设计.md)与DM-TC01–TC24全部NOT_RUN；只写文档并审阅原型，未编码/改库/构建/部署。

2026-11-02：按用户要求，当前数据工作聚焦数仓规划六项整改；治理标准、运营、血缘和生命周期扩展移入 F3，候选未排期、0Story/0Task。规划主 HTML 收窄，原设计材料保留到 F3；既有 F1/F2 编号、状态与实际结果不变。仅范围与文档调整。

2026-11-02：新增 [F2 代码审查](features/F2-ODS兼容迁移与重建/review/20261102-F2代码与worklog审查.md)和 [dm原型一致性审查](features/F2-ODS兼容迁移与重建/review/20261102-dm原型一致性审查.md)，两份均为未执行。按原型审查修订 F2/S3/T01–T06 与 F2/S5/T03 任务单；新增决策 F2-UD1–UD5 并登记到 §6，均为"建议（待用户确认）"。原审查稿中的 D1–D5 与 F1 的 D1–D26 重号，已统一改为 F2-UD1–UD5。仅文档调整，代码和任务状态未改。

2026-11-02 后续实施修订：范围以全部 F2 集中编码为准；同步审查修复、持久化证据、失败跟进和运维约束。当前没有正式制品、部署或真实页面验收结果。

2026-11-02按用户要求：门户与管理一体化纳入F3，原治理F3改F4；原F1/S4迁为F3/S4，保留任务/验收编号与结果，新增S0两Task。详见[F3设计07](assets/07-F3大屏门户与管理一体化设计.md)与[F3验收](it/F3-大屏门户与管理验收.md)。
