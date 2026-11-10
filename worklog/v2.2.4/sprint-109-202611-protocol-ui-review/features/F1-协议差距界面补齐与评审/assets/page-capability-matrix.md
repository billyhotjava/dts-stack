# 现有页面到原型的能力矩阵

事实源：dts-admin菜单种子、角色默认、平台静态路由及动态解析。源码基线`4aa01440be38fc3a2e883a597297e05a2be4a1c7`。新页签或新增能力均为原型提案，不声称生产路由已存在。完整字段位置与既有测试入口见[ui-baseline.json](ui-baseline.json)。

| 原型页面 | 原有入口/拟挂靠入口 | 现有组件 | 补充方式 | 主要控件 | 关联事项 |
|---|---|---|---|---|---|
| [待办事项](../demo/workbench.html) | /workbench/todo | source/dts-platform-webapp/src/pages/workbench/WorkflowCenterPage.tsx | 既有待办页新增需求与通知页签提案 | 业务概览、待办来源筛选、处理待办、提交需求、消息通知 | PG-137、PG-138、PG-139 |
| [数仓规划](../demo/planning.html) | /data-architecture?view=business-domains | source/dts-platform-webapp/src/pages/data-architecture/DataArchitecturePage.tsx | 扩展现有页面 | 业务分类与数据域、业务过程、数仓分层、数据集市、主题域；各自完整列表、维护表单及状态；详见数仓规划复核记录 | PG-001、PG-121 |
| [数据标准](../demo/standards.html) | /data-modeling/standards/fields | source/dts-platform-webapp/src/pages/data-modeling/prototype/StandardsPage.tsx | 扩展现有页面 | 字段标准、标准代码、制度文件页签、分组筛选、DOC/DOCX/PDF文件选择、维护送审、版本对比、文件样例下载 | PG-002、PG-003、PG-004、PG-098、PG-123 |
| [接入概览](../demo/sources.html) | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx | 恢复现有完整数据集成入口及页面，在宿主页面内放置补充内容 | 接入概览、数据库、API及文件任务列表、生命周期和健康状态筛选、搜索、排序和分页、三类新建接入与三步向导、任务详情及运行历史、默认策略、连接器目录及驱动管理、概览内的同步、队列和填报补充入口 | PG-029、PG-031 |
| [连接管理](../demo/connections.html) | /foundation/connections | source/dts-platform-webapp/src/pages/foundation/access/ConnectionProfilesPage.tsx | 恢复现有连接管理、动态维护表单及详情；不执行实际测试 | 数据库、API、文件连接、名称、类型、连接器、地址、部门、状态、最近验证、连接类型筛选、新建编辑与详情、系统默认数据湖保护、连接器与驱动联动、API认证与JSON配置、测试反馈与本地删除确认 | PG-074、PG-107、PG-108、PG-109、PG-111 |
| [文件格式与字段映射补充](../demo/file-import.html) | /foundation/data-sources/access/new?kind=file | source/dts-platform-webapp/src/pages/foundation/access/AccessPlanWizardPage.tsx | 离线文件接入向导资源定义步骤的格式与字段映射补充评审视图 | 文件类型、JSON结构、日志解析、字段映射、错误行、下一步落地 | PG-006、PG-007、PG-110 |
| [消息队列接入](../demo/queue-source.html) | /foundation/data-sources/access/new | source/dts-platform-webapp/src/pages/foundation/access/AccessPlanWizardPage.tsx | 既有接入向导的新增来源提案 | 消息队列来源选项、主题、消费组、起始位置、消息预览、目标配置 | PG-005 |
| [采集与同步策略](../demo/sync-plan.html) | /foundation/data-sources/access/new | source/dts-platform-webapp/src/pages/foundation/access/AccessPlanWizardPage.tsx | 扩展现有页面 | 全量与增量、更新主键、水位字段、同水位处理、调度周期、执行记录 | PG-008、PG-009、PG-010 |
| [填报表单](../demo/fill-forms.html) | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx | 新增能力提案：在接入概览增设填报入口 | 填报页签、字段组件、字段属性、表单预览、保存表单 | PG-011 |
| [填报任务](../demo/fill-tasks.html) | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx | 填报入口内的新增视图提案 | 任务下发、组织人员选择、截止时间、完成进度、查看填报 | PG-012 |
| [数据填报](../demo/fill-entry.html) | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx | 填报入口内的新增视图提案 | 字段填写、必填校验、暂存、提交、导入示例 | PG-013 |
| [填报汇总](../demo/fill-summary.html) | /foundation/data-sources | source/dts-platform-webapp/src/pages/foundation/access/AccessWorkspacePage.tsx | 填报入口内的新增视图提案 | 任务筛选、部门完成率、统计查询、明细查看、模板下载、导入文件选择、校验预览与错误行、有效行草稿、导出CSV示例 | PG-014、PG-015 |
| [模型工作台](../demo/modeling.html) | /data-modeling/dimensions/workbench | source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelingWorkbenchPage.tsx | 扩展现有页面 | 模型筛选、选择模型、新建模型、逆向导入、构建发布单、查看关联 | PG-122 |
| [图形化数据加工](../demo/model-editor.html) | /data-modeling/dimensions/workbench | source/dts-platform-webapp/src/pages/data-modeling/prototype/ModelingWorkbenchPage.tsx | 既有模型工作台加工配置步骤内的图形算子提案 | 12类加工算子、各算子专用字段、节点配置保存与切换、配置预览、结果状态示例 | PG-016、PG-017、PG-018、PG-019、PG-020、PG-021、PG-022、PG-023、PG-024、PG-025、PG-026、PG-027、PG-030、PG-078、PG-104、PG-120 |
| [脚本开发](../demo/scripts.html) | /explore/etl/scripts | source/dts-platform-webapp/src/pages/explore/etl/ScriptStudioPage.tsx | 扩展现有页面 | 脚本类型、版本选择、编辑内容、运行示例、执行日志、失败定位 | PG-028 |
| [数据资产目录](../demo/assets.html) | /catalog/search | source/dts-platform-webapp/src/pages/catalog/AssetOverviewPage.tsx | 扩展现有页面 | 目录树、标签检索、资产详情、字段信息、生命周期入口、权限入口 | PG-124、PG-125 |
| [元数据管理](../demo/metadata.html) | /catalog/metadata-management | source/dts-platform-webapp/src/pages/catalog/MetadataManagementPage.tsx | 扩展现有页面 | 采集结果、待审批版本、字段差异、送审、审批发布 | PG-032 |
| [资产生命周期](../demo/lifecycle.html) | /catalog/assets | source/dts-platform-webapp/src/pages/catalog/assets/AssetLifecycleWorkbenchDrawer.tsx | 资产概览→资产详情→生命周期抽屉的放大评审视图 | 六阶段、审批记录、在用共享归档销毁数据量、回收站、还原、永久销毁确认 | PG-033、PG-034、PG-035、PG-036、PG-037 |
| [数据权限](../demo/permissions.html) | /security/data-security | source/dts-platform-webapp/src/pages/security/AssetActionMatrixPanel.tsx | 扩展现有页面 | 角色选择、目录表行列范围、八类动作、授权预览、拒绝反馈 | PG-038 |
| [敏感识别](../demo/sensitive.html) | /security/data-security | source/dts-platform-webapp/src/pages/security/SensitiveFieldDetectionPanel.tsx | 扩展现有页面 | 识别规则、扫描任务、命中字段、候选确认、扫描结果 | PG-039 |
| [脱敏任务](../demo/masking.html) | /security/data-security | source/dts-platform-webapp/src/pages/security/data-security.tsx | 既有分级分类中增设任务页签 | 脱敏规则、批量任务、字段配置、效果预览、执行记录 | PG-040 |
| [备份与恢复](../demo/backup.html) | /security/data-security | source/dts-platform-webapp/src/pages/security/data-security.tsx | 既有安全页面内的候选页签 | 对象范围、全量增量、定时计划、执行记录、恢复预览 | PG-041、PG-042、PG-043 |
| [质量规则](../demo/quality-rules.html) | /governance/rules/catalog | source/dts-platform-webapp/src/features/data-quality/RulesPages.tsx | 扩展现有页面 | 规则筛选、新增规则、标准变更提醒、变更差异、同步预览 | PG-044 |
| [质量监控](../demo/quality-tasks.html) | /governance/rules/monitors | source/dts-platform-webapp/src/features/data-quality/MonitorPages.tsx | 扩展现有页面 | 任务编排、责任人、预警规则、运行示例、问题派发 | PG-045、PG-127 |
| [质量报告](../demo/quality-report.html) | /governance/quality | source/dts-platform-webapp/src/features/data-quality/ReportPages.tsx | 扩展现有页面 | 质量评分、异常明细、责任任务、复检、报告预览 | PG-126 |
| [数据 API 管理](../demo/apis.html) | /services/apis | source/dts-platform-webapp/src/pages/services/ApiServicesPage.tsx | 扩展现有页面 | 接口类型、元数据查询、数据查询、受控更新、字典查询、JSON/XML/CSV预览、授权范围 | PG-046、PG-047、PG-048、PG-049、PG-112 |
| [即席查询](../demo/query.html) | /explore/workbench | source/dts-platform-webapp/src/pages/explore/QueryWorkbenchPage.tsx | 扩展现有页面 | 数据源选择、字段检索、SQL输入、查询示例、结果导出 | PG-128 |
| [指标管理](../demo/metrics.html) | /data-modeling/metrics/atomic | source/dts-platform-webapp/src/pages/data-modeling/prototype/MetricsPage.tsx | 扩展现有页面 | 业务分类、指标定义、统计粒度、口径说明、关联模型、指标预览 | PG-100、PG-101、PG-102、PG-103、PG-129 |
| [数据大屏](../demo/screens.html) | /bi/screens | source/dts-platform-webapp/src/analytics/pages/screens/ScreensPage.tsx | 扩展现有页面 | 大屏列表、模板选择、复制、编辑、终端预览 | PG-056、PG-130、PG-131 |
| [大屏设计](../demo/screen-editor.html) | /bi/screens | source/dts-platform-webapp/src/analytics/pages/screens/ScreenDesignerPage.tsx | 扩展现有页面 | 组件画布、高亮选中、触发器、转换器、定时器、显隐动作、页面切换、交互预览 | PG-050、PG-051、PG-052、PG-053、PG-054、PG-055 |
| [报表工厂](../demo/reports.html) | /bi/report-factory | source/dts-platform-webapp/src/analytics/pages/ReportFactoryPage.tsx | 扩展现有页面 | 选择报表、Excel/PDF/Word、筛选条件、报表预览、下载示例 | PG-057、PG-058 |
| [数据门户](../demo/portal.html) | /bi/portal | source/dts-platform-webapp/src/analytics/pages/screens/DataPortalPage.tsx | 扩展现有页面 | 业务目录、看板预览、项目筛选、明细钻取、新增报表通知 | PG-105 |
| [告警记录与规则](../demo/alerts.html) | /ops/alerts | source/dts-platform-webapp/src/pages/ops/OpsAlertLogPage.tsx | 扩展现有页面 | 告警记录、自定义规则页签、监控对象、阈值、接收人、确认处置 | PG-059 |
| [审计日志](../demo/audit.html) | /admin/audit | source/dts-admin-webapp/src/admin/views/audit-center.tsx | 扩展现有页面 | 操作主体、时间范围、源IP/目标IP、失败原因、受影响功能、日志详情 | PG-060 |
| [身份与安全配置](../demo/identity.html) | /admin/users | source/dts-admin-webapp/src/admin/views/user-management.tsx | 管理端用户页/集成设置的候选区块，具体归属待评审 | 口令策略提案、失败保护提案、身份源、证书信息、授权回调 | PG-061、PG-062、PG-136 |
| [USBKey 认证](../demo/login.html) | /login | source/dts-platform-webapp/src/pages/sys/login/login-form.tsx | 扩展现有页面 | 认证方式、证书选择、Key状态、PIN输入、认证反馈 | PG-066、PG-136 |
| [帮助与使用指南](../demo/help.html) | /settings/help | source/dts-platform-webapp/src/features/help-center/HelpCenterPage.tsx | 扩展现有页面 | 业务指南、操作步骤、文档版本、问题检索、查看说明 | PG-077 |

完整菜单层级、宿主页面、页内提案及路由证据见[37页入口复核](page-navigation-audit.md)。图形算子位于模型工作台的加工配置步骤；生命周期从资产概览的资产详情进入。

[数仓规划完整五视图复核及检查边界](planning-baseline.md)。PG-001、PG-121的原验收要求未变；客户模型和业务样本取证待安排。

[数据集成八个现有菜单与完整页面复核](integration-baseline.md)。`sources.html`按查询参数复现遗漏的数据库/API/文件列表、默认策略、连接器目录和驱动管理；列表与连接管理保留宿主内的补充入口，原Jira验收要求未变。
