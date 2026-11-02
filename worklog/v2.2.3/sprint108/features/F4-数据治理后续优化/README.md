# F4：数据治理后续优化（Feature / EPIC）

编号说明：2026-11-02按用户要求由原F3顺延为F4；DTS-GOVERNANCE-FOLLOWUP稳定标识、六项范围、DRAFT/待排期、0 Story/0 Task与所有未执行结果保持不变。旧F3-R/TC编号分别映射为F4-R/TC；不是新增治理工作。

产品 Feature：DTS-GOVERNANCE-FOLLOWUP；状态：**DRAFT，待排期**。开发边界已明确为下面六项，尚未冻结接口或分解 Story/Task；负责人、估算和时间盒待确认，不占当前数仓规划整改资源。

目标：在现有标准、质量、接入、血缘与资产页面，把“业务定义与责任 → 可追溯检查结果 → 问题处理 → 影响和生命周期”串起来。不是重做一套数据治理平台。

## 明确开发的六项内容

| 需求 | 功能 | 要开发的增量 | 验收结果 |
|---|---|---|---|
| F4-R01 | 业务数据项治理 | 复用已有定义、负责人和标准保存，只补关键数据项、权威来源、确认依据及使用位置的治理关联；模型字段引用标准的编辑仍归 F2。 | 能定位到标准、字段和版本；缺责任或来源时列出具体缺项，重复保存不创建第二份标准或资产。 |
| F4-R02 | 代码表与共享维度治理 | 在当前标准代码和共享维度定义页面补值域语义、未知值处理及引用核验；沿用既有定义身份、修订与固定引用，不自动合并或替换历史引用。 | 同名定义不自动合并；已有模型固定的定义版本保留；未知枚举可追溯到来源样例。 |
| F4-R03 | 质量问题处理与复核 | 复用现有问题单和处置流程，补运行批次/模型版本关联、复查证据和有期限的例外；未检查、不适用、失败与通过分开。 | 从失败记录可追到模型版本与批次，复核后才关闭；例外保留原因和期限，失败历史不被覆盖。 |
| F4-R04 | 来源时效与数据就绪展示 | 串联接入、加工及业务可用三个状态，复用现有运行历史与SLA字段；基于数据库时间判断延迟，区分合法零行、未接入、未采集与失败。 | 接入成功但下游失败时不显示全部就绪；合法零行与未接入分别显示；PC改时钟不改变业务时效结论。 |
| F4-R05 | 血缘使用位置与变更影响 | 在现有影响分析中补消费关联与版本证据，核验已有覆盖；只展示有证据的影响，不另建关系图工作区或解析引擎。 | 能从现有链路定位到具体版本；未采集、无权限和确认零引用区别显示，不能把未知当零影响。 |
| F4-R06 | 资产停用与保留策略管理 | 复用现有生命周期和回收站，补保留策略元数据及退役前影响核验；不重复开发审批与销毁流程，不自动触发物理清理。 | 能查看策略版本和退役前引用；现有ID、审计与历史可追溯，动作失败不显示成功。 |

## 对应哪个页面、哪个功能点

已按远程 v2.2.3 提交 `e59cc4364` 核验菜单种子、路由、页面控件与前端调用。下表的“已有”仅指源码有实现和调用，不代表已在部署环境验收；F4 仍为 DRAFT，0 Story / 0 Task。本次不增加菜单。

| 需求 | 当前菜单 / 点击位置 | 当前已有 | F4 待补 |
|---|---|---|---|
| F4-R01 业务数据项治理 | 数据建模 → 数据标准 → 字段标准<br>数据治理 → 数据地图与资产 → 数据资产目录 → 数据集详情<br>**点击：**字段标准列表 → 新建字段标准 / 编辑；数据集详情 → 概览中的基本治理信息、字段契约、治理信息。 | 字段标准已有编码、名称、数据类型、业务定义、范围、版本和状态维护；数据集详情的概览已有负责人、说明保存，治理信息已有归属维护。 | 复用已有定义、负责人和标准保存，只补关键数据项、权威来源、确认依据及使用位置的治理关联；模型字段引用标准的编辑仍归 F2。 |
| F4-R02 代码表与共享维度治理 | 数据建模 → 数据标准 → 标准代码<br>数据建模 → 维度建模 → 模型工作台<br>**点击：**标准代码 → 新建标准代码 / 编辑；模型工作台 → 维度定义（共享）记录 → 编辑 / 查看，或关系图。 | 标准代码已有代码集编码、名称、值数量、域、适用范围、版本和状态展示；模型工作台已有共享维度定义列表、定义编辑、关系图、克隆与删除/退役入口。 | 在当前标准代码和共享维度定义页面补值域语义、未知值处理及引用核验；沿用既有定义身份、修订与固定引用，不自动合并或替换历史引用。 |
| F4-R03 质量问题处理与复核 | 数据治理 → 质量管控 → 运行记录 → 运行详情<br>数据治理 → 质量报告（结果汇总）<br>**点击：**质量管控 → 运行记录 → 选择异常运行 → 问题处置进度。 | 运行详情已有创建问题单、认领、追加处理意见、标记已解决、关闭问题以及处理记录；不是只有质量结果列表。 | 复用现有问题单和处置流程，补运行批次/模型版本关联、复查证据和有期限的例外；未检查、不适用、失败与通过分开。 |
| F4-R04 来源时效与数据就绪展示 | 数据集成 → 接入概览 / 数据库接入 / API 接入 / 离线文件接入 → 任务详情<br>数据治理 → 数据地图与资产 → 数据资产目录 → 数据集详情 → 质量与SLA<br>**点击：**接入列表 → 详情 → 概览 / 运行历史；资产目录 → 数据集详情 → 质量与SLA。 | 接入任务已有生命周期、健康状态、详情、运行历史、写入/拒绝行数和日志；资产质量与SLA已有刷新SLA与质量状态展示。 | 串联接入、加工及业务可用三个状态，复用现有运行历史与SLA字段；基于数据库时间判断延迟，区分合法零行、未接入、未采集与失败。 |
| F4-R05 血缘使用位置与变更影响 | 数据治理 → 数据地图与资产 → 血缘与影响分析 → 影响分析 / 血缘图谱<br>数据资产目录 → 数据集详情 → 血缘与影响<br>**点击：**影响分析 → 选择资产、方向、深度等条件 → 节点与关系 → 点击节点；资产详情也可进入血缘与影响。 | 影响分析已有上下游方向、深度、分层、快照筛选、影响概览、分层影响、节点关系、节点抽屉和导出；已有血缘证据不完整提示。 | 在现有影响分析中补消费关联与版本证据，核验已有覆盖；只展示有证据的影响，不另建关系图工作区或解析引擎。 |
| F4-R06 资产停用与保留策略管理 | 数据治理 → 数据地图与资产 → 数据资产目录 → 数据集详情 → 治理信息 → 打开密级与生命周期 → 审批与回收站<br>**点击：**数据集详情 → 治理信息 → 打开密级与生命周期 → 审批与回收站；这是详情内抽屉，不是独立菜单或 /catalog/assets 的编辑表单。 | 生命周期工作台已有归档、临时销毁、恢复、永久销毁申请和审批/驳回、回收站、保留至、审计与执行证据。 | 复用现有生命周期和回收站，补保留策略元数据及退役前影响核验；不重复开发审批与销毁流程，不自动触发物理清理。 |

### 路由和现有调用

**F4-R01 业务数据项治理**

- 路由：`/data-modeling/standards/fields`、`/catalog/search`、`/catalog/datasets/:id?tab=overview`、`/catalog/datasets/:id?tab=schema-contract`、`/catalog/datasets/:id?tab=governance`。
- 当前控件：新建字段标准 / 编辑 / 归档；基本治理信息：资产负责人、资产说明、保存 / 取消；字段契约、治理信息。
- 调用链：`StandardsEditor.save → saveStandardsRow → createStandard / updateStandard`；`CatalogDatasetGovernanceSummaryEditor.save → updateDatasetGovernanceSummary（携带资产版本）`。
- 边界与限制：标准CRUD、模型字段绑定和资产基本负责人维护已经有源码实现，不能作为整项新增功能。关键数据项属于业务治理标识，不是安全密级或授权。

**F4-R02 代码表与共享维度治理**

- 路由：`/data-modeling/standards/codes`、`/data-modeling/dimensions/workbench`。
- 当前控件：标准代码：新建标准代码 / 编辑；共享维度定义：编辑 / 查看、关系图、克隆、删除 / 退役。
- 调用链：`StandardsEditor.save → saveStandardsRow → createReferenceCode / updateReferenceCode`；`ModelWorkbenchCatalogList.onChooseDimension → 工作台维度编辑器 → saveDimensionDefinitionDraft`；`dimensionDefinitionApi：list/get/getRevision/create/update/confirm/retire/delete（版本并发控制）`。
- 边界与限制：ConformedDimensionCatalogCard 由历史 SubjectAreasPage 使用；/governance/subjects 已重定向，不作为当前入口。共享维度定义按数据域复用，不等同于部门模型或新的共享审批平台。

**F4-R03 质量问题处理与复核**

- 路由：`/governance/rules`、`/governance/rules/runs`、`/governance/rules/runs/:runId`、`/governance/quality`。
- 当前控件：创建问题单；立即认领并处置；追加处理意见；标记已解决 / 关闭问题；刷新处置、处理记录。
- 调用链：`RunIssueDisposition.createForRun → createIssue`；`claim / appendNote / resolveIssue / closeResolvedIssue → updateIssue / appendIssueAction / closeIssue`；`运行详情与报告沿用现有质量运行查询；复查/例外关联合同待详细设计`。
- 边界与限制：源码已有处置和关闭；F4不重建问题平台。现有去噪管理的持久化能力在 qualityRoutes 中明确尚不支持，不能把临时例外当作已具备。

**F4-R04 来源时效与数据就绪展示**

- 路由：`/foundation/data-sources`、`/foundation/data-sources/database`、`/foundation/data-sources/api`、`/foundation/data-sources/files`、`/foundation/data-sources/access/:taskId`、`/catalog/datasets/:id?tab=quality-sla`。
- 当前控件：任务详情：概览、运行历史、异常数据 / 文件预检、变更记录；运行历史及执行日志、真实写入统计；数据集详情：质量与SLA、刷新SLA。
- 调用链：`AccessWorkspace.openDetail → /foundation/data-sources/access/:taskId`；`AccessPlanDetailPage.loadDetail → ingestionTaskAPI.getTask / getTaskRevisions`；`ExecutionHistoryTable → ingestionTaskAPI.getExecutions / getExecutionLog`；`DatasetQualitySlaTab → 读取资产合同 expectedRefreshIntervalMinutes / maxStalenessMinutes`。
- 边界与限制：ModelDataOperationsPanel 是模型产出登记面板，不是来源时效主入口。现有任务成功或资产登记成功不足以证明下游业务数据已就绪；本轮源码审查未验证后端时效计算或SLA持久化完整性。

**F4-R05 血缘使用位置与变更影响**

- 路由：`/catalog/lineage/impact`、`/catalog/lineage/graph`、`/catalog/datasets/:id?tab=lineage-impact`。
- 当前控件：方向 / 深度 / 分层 / 快照筛选；影响概览、分层影响、节点与关系、节点详情；导出结果、血缘图谱。
- 调用链：`LineageImpactPage.loadImpact → getCatalogLineageImpact`；`节点行选择 → LineageNodeDrawer；导出结果 → 现有CSV导出`；`DatasetDetailPage → DatasetLineageImpactTab`。
- 边界与限制：图谱、筛选、导出与已有证据不足提示直接复用。F2负责模型关系图精确导航；F4负责治理关联和证据补齐，不能宣称自动识别全部SQL字段血缘。

**F4-R06 资产停用与保留策略管理**

- 路由：`/catalog/search`、`/catalog/datasets/:id?tab=governance`。
- 当前控件：打开密级与生命周期；审批与回收站：申请归档 / 申请临时销毁 / 申请恢复 / 申请永久销毁；已有审批 / 驳回、回收站状态、保留至、历史证据。
- 调用链：`OpenMetadataGovernanceTab.onOpenLifecycle → DatasetDetailPage.setLifecycleWorkbenchOpen`；`AssetLifecycleWorkbenchDrawer.submitAction → submitCatalogLifecycleAction`；`既有审批/执行：approveCatalogLifecycleAction / rejectCatalogLifecycleAction / retryCatalogLifecycleDestruction`。
- 边界与限制：既有程序确有永久销毁动作；本次不执行、不扩展、不自动调用这些动作。保留策略补齐不等于新建一套审批或销毁平台。

详细组件、源码行号和证据校验值见 [page-capability-matrix.json](page-capability-matrix.json)。开发范围仍以 [development-scope.json](development-scope.json) 为准；页面矩阵只补充当前实现证据，不扩大六项范围。

特别纠正：`/catalog/assets` 是资产概览，不是资产编辑页；具体治理从资产目录的数据集详情进入。旧共享维度卡片不再作为当前菜单依据；`ModelDataOperationsPanel` 是模型产出登记，也不作为来源时效主入口。

## 与 F2 的唯一归属

| 能力 | 所属 |
|---|---|
| 分类/域、业务过程、分层、集市/分析主题及建模归属 | F2/S4/T01 当前规划切片 |
| 字段标准引用、标准维护返回与固定版本 | F2/S4/T01 既有标准引用范围 |
| 指标三栏、现有指标计算 | F2/S4/T02 |
| 关系图精确导航与工作区概览 | F2/S4/T03、T04 |
| ODS兼容迁移、显式重建、回补 | F2/S0–S2 |

F4 只做上述六项治理补齐。F2 已有的标准字段引用、指标三栏、模型关系图导航、数仓规划与 ODS 迁移继续留在原任务中；实施前确认唯一归属，避免同一交互两边开发。

## 明确不开发

- 独立主数据中心、全平台自动统一编码或自动修复历史维度。
- 新指标计算引擎、数仓规划工作区、ODS 迁移重建或接入调度引擎。
- 新的通用审批平台、新血缘解析引擎、强制全部 SQL 自动字段血缘。
- 自动清空表、删除文件、销毁数据或自动停用来源任务。
- 把现有 308 项 dbt WARN 统一改成阻断，或预设所有业务相同的 SLA / 质量阈值。

保留目的和时限的元数据维护属于 F4-R06；真正的归档/销毁执行不在本开发范围内。RACI、10组关键数据项等研究材料用于业务确认，不自动变成一套新增菜单或流程。

## 建议顺序、验收和启动条件

建议顺序：数据项与共享定义（R01/R02）→质量处理（R03）→来源时效（R04）→影响与生命周期（R05/R06）。它是依赖建议，不是工期或资源承诺。

六个功能用例 F4-TC01–F4-TC06 **全部 NOT_RUN**。后续需覆盖正常、空、无权、失败与重试、并发更新和历史版本；适用场景再补 Chrome95、HTTP、离线正式交付与业务验收。

1. 前端入口和控件源码已核验；继续核验接口权限、持久化、真实数据和部署环境行为，已有功能不重复开发。
2. 明确治理元数据扩展位置、稳定对象/版本引用及并发更新规则。
3. 确认质量处理/例外的状态、维护权限和复查结果来源。
4. 确认来源时效的任务/批次语义、时区及零行判定。
5. 确认血缘覆盖边界和影响查询的权限/错误反馈。
6. 确认资产生命周期与保留策略的兼容及审计规则。
7. 确认人员、估算和排期，并拆入设计、开发、集成、QA与业务验收。

下一步是现有能力差异核验与详细设计，尚未达到直接编码条件。本次仅明确范围，仍 **0 Story、0 Task**；排期后再分解设计、开发、集成与 QA，不能据此占用当前整改资源。

## 阅读材料与当前结果

- [开发范围 HTML](design.html)：先看六项开发增量、F2边界、验收和未决项。
- [development-scope.json](development-scope.json)：范围、入口、依赖、约束及验收用例。
- [page-capability-matrix.json](page-capability-matrix.json)：六项对应的菜单、路由、现有控件、调用链与待补差异。
- [治理研究清单](governance-operating-plan.json)：较宽的历史研究材料，仅在上述六项范围内取用；超出部分不自动进入 F4 开发。
- [当前数仓规划整改](../../../s10/datagovernance/01-planning/index.html)：当前优先工作保持不变。

本次补齐 F4 页面、控件与源码调用对照，未改产品程序、模型、数据库、镜像或部署，未执行产品验收。
