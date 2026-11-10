# 数仓规划页面完善记录

日期：2026-11-11。范围：Sprint 109 隔离 demo；开发目录为远程 `/opt/prod/s10/v2.2.4`。本轮按现有源码恢复数仓规划模块，其他模块尚未完成全部页面基线；Feature、S0/T01、S0/T02 继续 IN_PROGRESS，完整 UI 覆盖仍为 GAP。

| 现有入口 | 静态评审入口 | 保留的结构与操作 |
|---|---|---|
| 业务分类与数据域 | [打开](../demo/planning.html?view=business-domains) | 左侧分类表（分类名称、编码、数据域数量、操作），右侧数据域表；分类范围、搜索、排序、分页；分类和数据域的新建、编辑、删除及引用反馈 |
| 业务过程 | [打开](../demo/planning.html?view=processes) | 数据域范围；编码、名称、数据域、状态、业务定义；编辑锁定编码和原数据域，停用保留记录 |
| 数仓分层 | [打开](../demo/planning.html?view=layers) | 贴源层、公共层、应用层分组；系统类型、模型类型、加工责任、命名前缀、来源；内置分层只读，自定义分层新建和删除；系统类型联动归属和模型类型 |
| 数据集市 | [打开](../demo/planning.html?view=marts) | 业务分类归属、负责人、状态；用途说明必填；草稿确认发布、已确认集市退役、退役只读；集市内查看、新建、修改分析主题 |
| 主题域 | [打开](../demo/planning.html?view=subjects) | 数据集市范围；编码、名称、集市、用途说明、状态；新建、编辑、确认发布、退役及只读反馈 |

5 个入口来自正式 `portal-menu-seed.json`，同步到全部 37 个业务 HTML 的侧栏。首页提供 5 个独立评审链接。`planning.html` 默认进入业务分类与数据域；`?pg=PG-001` 进入主题域，`?pg=PG-121` 进入数仓分层，原 Task 链接继续有效。物理文件仍为 37 个业务 HTML 加 2 个评审 HTML；按 URL 区分共 41 个业务视图。

删除了原稿中代替现有页面的“分析主题—业务对象—归属数据域—层级—关联模型数”表格和通用主题表单。主题域按现有关系归属数据集市；业务过程归属数据域。原协议要求仍保留在 PG-001、PG-121，静态示例不证明真实项目的多层级规划、关联模型或实际分层已验收，也没有为未确认的层级规则新增菜单。

事实来源：`DataArchitecturePage.tsx`、`data-architecture/navigation.ts`、`PlanningPage.tsx`、`PlanningScopeNavigation.tsx`、`planningScope.css`、`PlanningCatalogEditors.tsx`、`PlanningEditors.tsx`、`MartSubjectList.tsx`、`planningProjectionService.ts`；系统分层名称参照 `Sprint64GovernanceContract.java`。具体路径及 SHA-256 见 [入口复核 JSON](page-navigation-audit.json)。这次是按源码进行静态复现，真实运行页面的像素对照和客户共同评审仍待完成。

所有记录标为示例。操作只改变当前页面的本地示例，刷新恢复；无后台、无真实权限校验或业务写入。表单保留必填、稳定编码、编码格式、小写转大写、命名前缀、已删除分层编码不复用、已知下级引用阻断、未保存关闭确认及只读反馈。

验证：远程静态检查通过；本地一致副本的 Chrome 156 专项 13 组、原回归 20 组通过；5 个视图在 1366、768、390 宽度走查，10 张截图归档，无控制台异常和后台请求。证据及受测文件哈希见 [本轮验证记录](../../../it/planning-verification.json)，截图见 [业务分类与数据域](../../../it/planning-browser/planning-business-domains-1366.png) 和 [窄屏分层](../../../it/planning-browser/planning-layers-390.png)。Chrome 95 实测 NOT_RUN；正式产品测试、构建、部署及客户业务验收未执行。
