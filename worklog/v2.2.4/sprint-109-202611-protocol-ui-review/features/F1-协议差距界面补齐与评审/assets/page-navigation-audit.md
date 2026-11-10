# 37个业务视图的入口与流程复核

下表是此前37个业务页面的入口映射记录，仅证明已选入口的来源。原型只呈现了入口子集，当前不满足“保留现有完整界面、补齐缺失内容、呈现整体UI”的交付约束；完整覆盖状态为GAP。生产菜单、角色和产品源码均未修改。

| 业务视图 | 真实菜单/入口 | 原型放置方式 | 现有路由 | 源码依据 |
|---|---|---|---|---|
| [待办事项](../demo/workbench.html) | 工作台 → 待办事项 | 现有菜单 | /workbench/todo | source/dts-platform-webapp/src/pages/workbench/WorkflowCenterPage.tsx |
| [数仓规划](../demo/planning.html) | 数仓规划 → 业务分类与数据域（另含业务过程、数仓分层、数据集市、主题域） | 现有五个菜单 | /data-architecture?view=business-domains | source/dts-platform-webapp/src/pages/data-architecture/DataArchitecturePage.tsx |
| [数据标准](../demo/standards.html) | 数据建模 → 数据标准 → 字段标准 | 现有菜单 | /data-modeling/standards/fields | source/dts-platform-webapp/src/pages/data-modeling/prototype/StandardsPage.tsx |
| [接入概览](../demo/sources.html) | 数据集成 → 接入概览 | 现有菜单 | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx |
| [连接管理](../demo/connections.html) | 数据集成 → 连接器与运行时 → 连接管理 | 现有菜单 | /foundation/connections | source/dts-platform-webapp/src/pages/foundation/access/ConnectionProfilesPage.tsx |
| [文件格式与字段映射补充](../demo/file-import.html) | 数据集成 → 离线文件接入 → 新建接入 → 资源定义 | 页内格式补充评审 | /foundation/data-sources/access/new?kind=file | source/dts-platform-webapp/src/pages/foundation/access/AccessPlanWizardPage.tsx |
| [消息队列接入](../demo/queue-source.html) | 数据集成 → 接入概览 → 新建接入 → 消息队列来源（提案） | 页内新增提案；布局待评审 | /foundation/data-sources/access/new | source/dts-platform-webapp/src/pages/foundation/access/AccessPlanWizardPage.tsx |
| [采集与同步策略](../demo/sync-plan.html) | 数据集成 → 接入概览 → 新建接入 → 落地策略 | 现有页面内视图 | /foundation/data-sources/access/new | source/dts-platform-webapp/src/pages/foundation/access/AccessPlanWizardPage.tsx |
| [填报表单](../demo/fill-forms.html) | 数据集成 → 接入概览 → 填报入口（提案） → 表单设计 | 页内新增提案；布局待评审 | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx |
| [填报任务](../demo/fill-tasks.html) | 数据集成 → 接入概览 → 填报入口（提案） → 任务下发 | 页内新增提案；布局待评审 | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx |
| [数据填报](../demo/fill-entry.html) | 数据集成 → 接入概览 → 填报入口（提案） → 填写数据 | 页内新增提案；布局待评审 | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx |
| [填报汇总](../demo/fill-summary.html) | 数据集成 → 接入概览 → 填报入口（提案） → 汇总与导入导出 | 页内新增提案；布局待评审 | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx |
| [模型工作台](../demo/modeling.html) | 数据建模 → 维度建模 → 模型工作台 | 现有菜单 | /data-modeling/dimensions/workbench | source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelingWorkbenchPage.tsx |
| [图形化数据加工](../demo/model-editor.html) | 数据建模 → 维度建模 → 模型工作台 → 加工配置（图形化算子） | 现有页面内视图；布局待评审 | /data-modeling/dimensions/workbench | source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelingWorkbenchPage.tsx |
| [脚本开发](../demo/scripts.html) | 数据开发与运维 → Data Studio → 脚本开发（Python/Spark） | 现有菜单 | /explore/etl/scripts | source/dts-platform-webapp/src/pages/explore/etl/ScriptStudioPage.tsx |
| [数据资产目录](../demo/assets.html) | 数据治理 → 数据地图与资产 → 数据资产目录 | 现有菜单 | /catalog/search | source/dts-platform-webapp/src/pages/catalog/AssetOverviewPage.tsx |
| [元数据管理](../demo/metadata.html) | 数据治理 → 数据地图与资产 → 元数据管理 | 现有菜单 | /catalog/metadata-management | source/dts-platform-webapp/src/pages/catalog/MetadataManagementPage.tsx |
| [资产生命周期](../demo/lifecycle.html) | 数据治理 → 数据地图与资产 → 资产概览 → 资产详情 → 生命周期（抽屉放大评审） | 现有页面内视图 | /catalog/assets | source/dts-platform-webapp/src/pages/catalog/assets/AssetLifecycleWorkbenchDrawer.tsx |
| [数据权限](../demo/permissions.html) | 数据治理 → 分级分类 → 数据权限 | 现有页面内视图 | /security/data-security | source/dts-platform-webapp/src/pages/security/AssetActionMatrixPanel.tsx |
| [敏感识别](../demo/sensitive.html) | 数据治理 → 分级分类 → 敏感识别 | 现有页面内视图 | /security/data-security | source/dts-platform-webapp/src/pages/security/SensitiveFieldDetectionPanel.tsx |
| [脱敏任务](../demo/masking.html) | 数据治理 → 分级分类 → 脱敏任务（提案） | 页内新增提案；布局待评审 | /security/data-security | source/dts-platform-webapp/src/pages/security/data-security.tsx |
| [备份与恢复](../demo/backup.html) | 数据治理 → 分级分类 → 备份与恢复（提案） | 页内新增提案；布局待评审 | /security/data-security | source/dts-platform-webapp/src/pages/security/data-security.tsx |
| [质量规则](../demo/quality-rules.html) | 数据治理 → 质量管控 → 质量规则 | 现有页面内视图 | /governance/rules/catalog | source/dts-platform-webapp/src/features/data-quality/RulesPages.tsx |
| [质量监控](../demo/quality-tasks.html) | 数据治理 → 质量管控 → 质量监控 | 现有页面内视图 | /governance/rules/monitors | source/dts-platform-webapp/src/features/data-quality/MonitorPages.tsx |
| [质量报告](../demo/quality-report.html) | 数据治理 → 质量报告 | 现有菜单 | /governance/quality | source/dts-platform-webapp/src/features/data-quality/ReportPages.tsx |
| [数据 API 管理](../demo/apis.html) | 数据分析与服务 → 数据服务中心 → 数据 API 管理 | 现有菜单 | /services/apis | source/dts-platform-webapp/src/pages/services/ApiServicesPage.tsx |
| [即席查询](../demo/query.html) | 数据开发与运维 → Data Studio → 即席查询 | 现有菜单 | /explore/workbench | source/dts-platform-webapp/src/pages/explore/QueryWorkbenchPage.tsx |
| [指标管理](../demo/metrics.html) | 数据建模 → 数据指标 → 原子指标 | 现有菜单 | /data-modeling/metrics/atomic | source/dts-platform-webapp/src/pages/data-modeling/prototype/MetricsPage.tsx |
| [数据大屏](../demo/screens.html) | 数据大屏 | 现有菜单 | /bi/screens | source/dts-platform-webapp/src/analytics/pages/screens/ScreensPage.tsx |
| [大屏设计](../demo/screen-editor.html) | 数据大屏 → 大屏设计 | 现有页面内视图 | /bi/screens | source/dts-platform-webapp/src/analytics/pages/screens/ScreenDesignerPage.tsx |
| [报表工厂](../demo/reports.html) | 数据分析与服务 → 商业智能应用 → BI 分析 → 数据门户 → 报表工厂（已有路由，无菜单项） | 已有路由，无菜单；布局待评审 | /bi/report-factory | source/dts-platform-webapp/src/analytics/pages/ReportFactoryPage.tsx |
| [数据门户](../demo/portal.html) | 数据分析与服务 → 商业智能应用 → BI 分析 → 数据门户 | 现有菜单 | /bi/portal | source/dts-platform-webapp/src/analytics/pages/screens/DataPortalPage.tsx |
| [告警记录与规则](../demo/alerts.html) | 数据开发与运维 → 运维中心 → 告警记录 | 现有菜单 | /ops/alerts | source/dts-platform-webapp/src/pages/ops/OpsAlertLogPage.tsx |
| [审计日志](../demo/audit.html) | 管理端 → 基础管理 → 日志审计 | 管理端现有菜单 | /admin/audit | source/dts-admin-webapp/src/admin/views/audit-center.tsx |
| [身份与安全配置](../demo/identity.html) | 管理端 → 三元管理 → 用户管理 → 安全配置（提案） | 管理端页内提案；布局待评审 | /admin/users | source/dts-admin-webapp/src/admin/views/user-management.tsx |
| [USBKey 认证](../demo/login.html) | 登录页 → USBKey认证 | 菜单外入口 | /login | source/dts-platform-webapp/src/pages/sys/login/login-form.tsx |
| [帮助与使用指南](../demo/help.html) | 顶栏 → 帮助与使用指南 | 菜单外入口 | /settings/help | source/dts-platform-webapp/src/features/help-center/HelpCenterPage.tsx |

## 模型工作台的走查顺序

模型列表 → 选择模型 → 模型设计 → 加工配置 → 构建。当前源码使用上述三个步骤；图形算子是加工配置内的补充设计提案，不新增“图形化数据加工”生产菜单。
原型可从模型列表行内进入，三个步骤切换保留本页已应用的算子配置。构建步骤明确显示未执行；发布、运行、登记资产不作为构建成功的替代证明。

## 角色、兼容路径和回退

不修改生产菜单、角色默认值、现有路由或重定向。新填报、队列、备份及脱敏入口均标为提案；正式实施前逐项确认角色可见范围和修改权限。静态评审HTML文件名保持不变，已有评审链接继续有效。
回退仅需恢复本次静态原型及文档提交；没有生产路由迁移或运行环境变更。

机器可读记录及源码校验和见[入口复核清单](page-navigation-audit.json)。

数仓规划已按现有源码恢复完整五个入口及各自表单和操作，见[模块复核记录](planning-baseline.md)。其余模块仍按完整界面约束继续补齐；本表的37个页面来源不代表全量UI完成。

数据集成八个现有菜单及三步接入、连接维护和详情见[模块复核记录](integration-baseline.md)。填报、消息队列和同步补充视图不再占用侧栏菜单；原37页映射和现有完整菜单分开核对，其他模块仍有覆盖GAP。

数据建模19个现有菜单及目录、编辑、关系和交付流程见[模块复核记录](modeling-baseline.md)。原4个补充页回到宿主页面内，后续其他模块仍按完整界面约束推进。

开发与运维6个菜单和5个现有关联内页见[模块复核记录](development-baseline.md)。即席查询按源码默认SQL IDE V2复核，旧查询页保留为实际配置分支；运行配置和真实页面对照仍待核对。
