# 数据建模完整静态界面复核

范围：按现有菜单、路由及组件补齐 19 个正式入口，保留字段标准、模型加工、指标等补充评审稿。所有动作只作用于本页内存，不执行后台导入、构建、发布或计算。

正式菜单取自 `portal-menu-seed.json`；字段标准路由实际转到 `/governance/standards/elements`，正文以 `ElementsPage.tsx` 为准。其余标准目录使用 `StandardsPage.tsx`。

| 现有入口 | 静态入口 | 对照组件 |
|---|---|---|
| 数据标准 / 字段标准 | [字段标准](../demo/modeling-native.html?view=standards-fields) | `source/dts-platform-webapp/src/pages/governance/ElementsPage.tsx` |
| 数据标准 / 标准代码 | [标准代码](../demo/modeling-native.html?view=standards-codes) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/StandardsPage.tsx` |
| 数据标准 / 词根 | [词根](../demo/modeling-native.html?view=standards-roots) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/StandardsPage.tsx` |
| 数据标准 / 命名词典 | [命名词典](../demo/modeling-native.html?view=standards-dictionary) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/StandardsPage.tsx` |
| 数据标准 / 标准映射 | [标准映射](../demo/modeling-native.html?view=standards-mappings) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/StandardsPage.tsx` |
| 维度建模 / 模型工作台 | [模型工作台](../demo/modeling-native.html?view=dimensions-workbench) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelingWorkbenchPage.tsx` |
| 维度建模 / 逆向建模 | [逆向建模](../demo/modeling-native.html?view=dimensions-reverse) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/ReverseModelingPage.tsx` |
| 数据指标 / 原子指标 | [原子指标](../demo/modeling-native.html?view=metrics-atomic) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/MetricsPage.tsx` |
| 数据指标 / 派生指标 | [派生指标](../demo/modeling-native.html?view=metrics-derived) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/MetricsPage.tsx` |
| 数据指标 / 复合指标 | [复合指标](../demo/modeling-native.html?view=metrics-composite) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/MetricsPage.tsx` |
| 数据指标 / 修饰词 | [修饰词](../demo/modeling-native.html?view=metrics-modifiers) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/MetricsPage.tsx` |
| 数据指标 / 时间周期 | [时间周期](../demo/modeling-native.html?view=metrics-periods) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/MetricsPage.tsx` |
| 关系图 / 模型关系 | [模型关系](../demo/modeling-native.html?view=graphs-models) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/RelationshipGraphPage.tsx` |
| 关系图 / 标准关系 | [标准关系](../demo/modeling-native.html?view=graphs-standards) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/RelationshipGraphPage.tsx` |
| 关系图 / 指标血缘 | [指标血缘](../demo/modeling-native.html?view=graphs-metrics) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/RelationshipGraphPage.tsx` |
| 建模概览 | [建模概览](../demo/modeling-native.html?view=home-workspace) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/OverviewPage.tsx` |
| 通用工具 / 工具箱 | [工具箱](../demo/modeling-native.html?view=tools-toolbox) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/ToolsPage.tsx` |
| 通用工具 / 导入记录 | [导入记录](../demo/modeling-native.html?view=tools-imports) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/ToolsPage.tsx` |
| 通用工具 / 导出记录 | [导出记录](../demo/modeling-native.html?view=tools-exports) | `source/dts-platform-webapp/src/pages/data-modeling/prototype/ToolsPage.tsx` |

## 页面结构与主要约束

| 范围 | 保留的结构和业务动作 | 静态边界 |
|---|---|---|
| 字段标准 | 数据元专用列表；名称、标准字段名、类型、长度、定义、来源、密级等表单；详情与引用；引用阻止删除 | 不解析标准或生成真实引用；制度文件作为本页新增区块 |
| 代码集、词根、命名词典 | 各自列和维护字段；编码不可在编辑时更改；代码集草稿/已发布/已废弃；命名词典不提供归档 | 不将词根套用数据元字段，不开放源码没有的归档入口 |
| 标准映射 | 模型→字段→数据元标准；固定候选；草稿可修改，已发布只读 | 候选为固定示例，不宣称智能匹配已实现 |
| 模型工作台 | 对象目录、多标签、搜索/类型/数据域/分层/状态筛选、六类新建；字段表；未保存提示；模型设计→加工配置→构建 | 算子补充嵌入加工配置，切换步骤保留已应用配置；未构建实际表 |
| 模型交付与历史 | 构建和发布分开确认；等待和失败反馈；历史设计只读；归档只读；部门切换清理上下文；应用表共享设置 | 不把等待示例当成真实任务，不自动发布；共享不授予真实权限 |
| 逆向建模 | 逆向策略→确认模型信息→生成模型→完成；外部来源、业务归属、冲突、重命名、变更与撤销记录 | ZIP 仅记录文件名，显式载入固定检查示例；撤销以新修订保留历史 |
| 指标目录与编辑 | 目录+列表/专用编辑；原子指标来源模型/字段/聚合，派生与复合指标固定上游版本/公式或预计算；修饰词与时间周期限定规则 | 发布仅切换本地示例；已发布定义只读；草稿不能计算；计算无真实结果 |
| 关系图 | 模型、标准、指标三种节点和连线；规划、搜索、类型、焦点、方向；节点详情与宿主跳转、关系下载 | 固定关系示例，无后台关系加载；不伪造 2000 节点压力结果 |
| 建模概览 | 摘要、最近模型、交付状态、待处理、快速入口 | 数量均为固定样例，不代表租户真实资产 |
| 通用工具 | Excel 模型导入、固定修订选择与清单下载；工具箱 6 项、导入入口 3 项；记录回归各业务模块 | 不伪造 Excel 解析或正式 ZIP 导出；下载说明与 JSON 评审清单明确命名 |

## 新增内容的宿主位置

制度文件仍在字段标准页内展开；图形算子位于模型工作台的加工配置步骤。原 `standards.html`、`modeling.html`、`model-editor.html`、`metrics.html` 链接保留用于逐项追踪和历史检查，但不再成为平行侧栏菜单。

## 验证和待确认

自动化检查见 [modeling-smoke.mjs](../../../it/modeling-smoke.mjs)，Chrome 156 与 Chromium 95.0.4638.0 各 20 组通过，报告和截图见 [归档证据](../../../it/modeling-verification.json)。按源码复核不等于与运行中产品逐像素一致；真实页面逐页共同评审仍待执行。Chrome 95 的实测状态单独记录。

原 144 项 Jira 及其业务验收要求不变；本轮静态稿不作为真实数据、性能、认证、后台或客户签署证据。

## 2026-11-14 独立生命周期补充

原19个建模菜单、模型目录、字段、加工配置、关系和工具继续保留。版本、无计算定义发布、结构部署、加工任务及数据运行的补充提案见[模型专项复核](modeling-lifecycle-review-20261114.md)；正式产品Task集中在F3。原构建确认与版本旧断言属于此前基线，新流程以F3静态专项为准，不将旧32套结果直接套用本轮。
