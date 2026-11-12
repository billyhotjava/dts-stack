# 数据开发与运维静态基线复核

按现有菜单和源码补齐 6 个正式入口，以及从运行概览/事件观测等页面可达的 5 个已有内页。已有内页不变成新侧栏菜单；脚本、查询、告警的原补充稿保留在宿主页面内。

| 入口 | 静态页面 | 源码依据 |
|---|---|---|
| Data Studio / 脚本开发（Python/Spark） | [脚本开发（Python/Spark）](../demo/development-native.html?view=scripts) | `source/dts-platform-webapp/src/pages/explore/etl/ScriptStudioPage.tsx` |
| Data Studio / 即席查询 | [即席查询](../demo/development-native.html?view=query) | `source/dts-platform-webapp/src/pages/explore/SqlIdePage.tsx` |
| 运维中心 / 运行概览 | [运行概览](../demo/development-native.html?view=overview) | `source/dts-platform-webapp/src/pages/ops/OpsOverviewPage.tsx` |
| 运维中心 / 任务实例监控 | [任务实例监控](../demo/development-native.html?view=instances) | `source/dts-platform-webapp/src/pages/ops/OpsInstancesPage.tsx` |
| 运维中心 / 告警记录 | [告警记录](../demo/development-native.html?view=alerts) | `source/dts-platform-webapp/src/pages/ops/OpsAlertLogPage.tsx` |
| 运维中心 / 补数管理 | [补数管理](../demo/development-native.html?view=backfill) | `source/dts-platform-webapp/src/pages/ops/OpsBackfillPage.tsx` |
| 运维中心 / 运行概览 / 日志查看 | [日志查看](../demo/development-native.html?view=logs) | `source/dts-platform-webapp/src/pages/ops/OpsLogCenterPage.tsx` |
| 运维中心 / 运行概览 / 事件观测 | [事件观测](../demo/development-native.html?view=events) | `source/dts-platform-webapp/src/pages/ops/PlatformEventObservabilityPage.tsx` |
| 运维中心 / 运行概览 / 审计证据链 | [审计证据链](../demo/development-native.html?view=evidence) | `source/dts-platform-webapp/src/pages/ops/AuditEvidencePage.tsx` |
| 运维中心 / 运行概览 / 发布治理 | [发布治理](../demo/development-native.html?view=release) | `source/dts-platform-webapp/src/pages/ops/ReleaseGovernancePage.tsx` |
| 运维中心 / 运行概览 / ELT 控制台 | [ELT 控制台](../demo/development-native.html?view=elt) | `source/dts-platform-webapp/src/pages/explore/etl/EltConsolePage.tsx` |

## 页面结构与不变量

| 范围 | 本轮保留的现有结构和流程 | 静态边界 |
|---|---|---|
| 脚本开发 | 已发布/草稿/运行中/失败摘要；清单与类型筛选；Python/Spark 新建；内容编辑、版本说明、历史版本、运行历史和日志 | 运行取最新已保存版本，不自动执行未保存内容；保存与运行仅在本地示例中变更 |
| SQL IDE V2 | 简洁/高级模式；Schema/History/Saved 及高级 Search/Copilot；结构、表/列搜索、保存查询/分组、历史状态/SQL 搜索、多标签；暗色编辑区、调整高度；结果、图表、透视表、查询计划和日志 | Search/Copilot 保留未开放说明；执行只等待/取消/失败，固定结果须显式载入；不解析或执行用户 SQL |
| 查询结果 | 源码默认每页10条，10/20/50/100/200切换；查询标签隔离；表头排序和复制展示；固定结果筛选/列设置独立标为评审工具；CSV/JSON/XLSX固定样例 | 内置12条固定记录，透视仅计算这些记录；无真实复制审计或真实导出接口 |
| 旧查询工作台 | 即席查询/查询数据集页签；数据集正文、版本、SQL、发布、归档、看板依赖；未启用时单独呈现 | 源码分支评审选择不改变产品运行配置；发布、归档为本地状态示例 |
| 运行概览 | 开发中心趋势、失败作业、告警、运行中和失败DAG；入湖资源配额与执行观测；各自筛选 | 固定统计说明清楚，未提供的恢复时间等指标不补造数值 |
| 实例监控 | 类型/状态/编号筛选、详情、步骤、日志；源任务/数据源/资产跳转；调度计划页签 | 现有未开放的重试/终止保留禁用原因；已发布模型在调度计划运行 |
| 调度计划 | 部署已发布版本的范围确认；按允许动作展示启用、立即运行核验、修复部署；环境/调度/状态/最近运行 | 不执行部署或调度操作；失败示例不改变原发布版本及构建修订 |
| 补数与日志 | 普通DAG日期范围/备注、记录/详情/日志入口；模型DAG转调度计划；日志按步骤与次数查看 | 不能用普通补数入口重复运行托管模型；固定日志下载不代表取回真实日志 |
| 告警记录 | 类型/规则/状态/严重性/描述、详情、规则/数据源/资产跳转 | 创建待办接口尚未接入；新增告警规则和处置是补充提案，不混为现有已实现能力 |
| 事件、证据、发布治理、ELT | 事件生命周期与域/分发/状态；审计动作覆盖；发布检查与阈值；接入/加工/质量/血缘链路 | 证据下载、发布复核、撤回按源码保持禁用，不生成假证据或真实发布结论 |

## 查询分支依据

`dynamic-resolver.tsx` 在 `GLOBAL_CONFIG.enableSqlIdeV2` 为真时选择 `SqlIdePage`；`global-config.ts` 的源码默认值为 true。旧页仍受 `enableSqlWorkbench` 控制。运行配置可以覆盖默认值，本轮没有读取现场配置，不以源码默认值断言现场当前启用状态。

静态页提供明确标记的分支评审控件，以便核对默认V2、旧版开启和旧版未启用三个实际源码分支；没有修改源代码、环境变量或运行配置。

## 补充内容的宿主位置

原 `scripts.html` 为脚本语言/参数补充，挂靠脚本预览；原 `query.html` 为协议查询要求补充，挂靠即席查询；原 `alerts.html` 为规则与处置补充提案，挂靠告警日志。旧链接继续服务原Task追踪，不占据平行侧栏菜单。

## 验证与待评审

专项脚本见 [development-smoke.mjs](../../../it/development-smoke.mjs)，Chrome 156 与 Chromium 95.0.4638.0 各21组通过，详情和截图见[归档证据](../../../it/development-verification.json)。源码结构复核和静态浏览器检查不等于运行中产品逐像素对照；用户共同评审及真实页面验收仍待执行。原Jira完整验收条件保持不变。

工具箱的平台审计入口已接到本模块的审计证据链，不进入管理端审计。后续治理完善还需补齐数据元目录外层的标准包批量维护、统一预检/应用/整包回滚向导；当前菜单入口数量不能代替这些功能区的完成声明。
