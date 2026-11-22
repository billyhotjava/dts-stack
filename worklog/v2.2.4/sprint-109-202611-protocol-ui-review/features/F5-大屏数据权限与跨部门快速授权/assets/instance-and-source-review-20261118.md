# F5 发布实例与源码基线核查 · 2026-11-18

归属：[Sprint 109 / F5](../README.md)（由原 Sprint 110 / F8 首轮评审合并归档）。
本机 v2.2.4 源码基线 `88cf747ddca1dbe53ba32912544c45f3fb60accd`（最新同步 `479c0225af010baa324fb2f456ff9a89afb25475`）。

## 1. 84.99 发布实例与角色取数核查

2026-11-18 在鲲鹏开发测试环境 `116.204.84.99` 的 `dts_analytics` 以只读事务核对：
- 43 个未归档大屏的编辑配置均声明了部门或责任单位变量；
- 关联 `analytics_screen_version.current_published` 后有 4 个当前发布版本（均为 v1），部门变量默认值均为空：

| 屏 ID · 名称 | 变量 | 引用部门变量 / SQL 绑定 |
|---|---|---|
| 40 · 导入大屏 | `respUnit` | 10 / 15 |
| 48 · 雷达2 | `filterDept` | 10 / 13 |
| 53 · 导入大屏 | `department` | 12 / 15 |
| 71 · 风险二级大屏 | `deptId` | 7 / 7 |

- 合计 50 个 SQL 绑定，39 个引用部门变量，且这 39 个均在 `[[ ... ]]` 可选 SQL 片段中使用它。前端把组件参数与页面运行值合并；缺少变量值时，`NativeQueryTemplateService` 会直接移除可选片段（例如 71 号屏 7 个查询清空参数后全部变为无部门过滤）。其余 11 个未引用部门变量的绑定也需逐项核对是公共字典还是漏绑部门条件。
  源码依据：[useCardDataSource.ts](../../../../../../source/dts-platform-webapp/src/analytics/pages/screens/hooks/useCardDataSource.ts#L557) · [NativeQueryTemplateService.java](../../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/NativeQueryTemplateService.java#L90)
- 原生查询入口经 `DatasetResource` → `AnalysisQueryGateway` 执行时，身份、部门、角色只进入缓存区分，并未给 SQL 强制附加登录人的有效部门集合；治理数据集路径在 `AnalysisPolicyPlanner` 中仅按单部门等值过滤，未按所级领导角色切换全所，也未支持跨部门多 `deptCode` 合并。
  源码依据：[DatasetResource.java](../../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/DatasetResource.java#L126) · [AnalysisQueryGateway.java](../../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/analysis/AnalysisQueryGateway.java#L126) · [AnalysisPolicyPlanner.java](../../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/analysis/AnalysisPolicyPlanner.java#L35) · [AssetPermissionService.java](../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/permission/AssetPermissionService.java#L119)
- 84.99 上历史 7 号“项目执行”已归档且无当前发布版；未归档的 57 号“项目执行1”和 66 号“项目进度”均含仓库模板甘特组件但尚未发布；25.38 连接超时待核实。

## 2. 影响安全隔离与跨部门授权的关键发现

| 优先级 | 发现与影响 | F5 对应任务 |
|---|---|---|
| P0 | **权限管理弹窗锁死 `isOwner`**：`ScreenResource` 的 `GET/PUT /{id}/grants` 要求 `perms.isOwner()`，而真实场景中所级领导、所级数据管理员、部门领导在大屏上基本是 `VIEWER`，打不开权限弹窗；且 `asset_grant` 无 `extraDeptCodes`，不支持给用户/角色附加额外可看部门。[ScreenResource.java](../../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/ScreenResource.java#L1476-L1506) · [AssetGrant.java](../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/domain/permission/AssetGrant.java#L19-L58) | S2/T01、S3/T01～T03 |
| P0 | **analytics 身份头优先级不一致**：`PlatformContext` 读取部门和密级时优先选旧头 `X-DTS-Dept` / `X-DTS-Classification`，而 Traefik `platform-forward-auth` 回填规范头 `X-DTS-Dept-Code` / `X-DTS-Personnel-Level`。[PlatformContext.java](../../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/support/PlatformContext.java#L10-L37) · [traefik-dynamic.yml](../../../../../../services/dts-proxy/dynamic/traefik-dynamic.yml) | S2/T02 |
| P0 | **公开驾驶舱缺少观看者屏读权检查**：普通公开屏详情检查观看者 `canRead`，而公开驾驶舱 5 个取数接口未做同一检查，撤权后可能出现页面拒开但接口仍可取数。[PublicResource.java](../../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/PublicResource.java#L843) | S4/T02 |
| P0 | **全量大屏前端仍传 SQL 且可选条件可被清空**：项目执行屏及 84.99 已发布的 4 块大屏均存在浏览器提交 SQL 或可选部门参数为空即剥离过滤的问题；驾驶舱也尚未按登录人有效部门集合过滤。[ProjectCockpitService.java](../../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ProjectCockpitService.java#L1490) · [useCardDataSource.ts](../../../../../../source/dts-platform-webapp/src/analytics/pages/screens/hooks/useCardDataSource.ts#L560) | S4/T01～T03（按用户决定统一将全部大屏切换至服务端部门范围） |
| P1 | **平台 `/policy` 缺少结构化多部门范围且对未定级数据集硬拦截**：`AssetPermissionInternalResource.policy` 尚未输出 `scope/deptCodes/policyVersion`，且内部调用 `checkAction` 对未标密级的数据集返回 `MISSING_ASSET_CLASSIFICATION` 拒绝，违背“数据密级可选、不筛数”的规则。[AssetPermissionInternalResource.java](../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/internal/AssetPermissionInternalResource.java#L137-L164) | S2/T02 |

## 3. 已有基础与本机基线测试

- 项目驾驶舱已改为 Spring 请求作用域（旧单例串数风险已消除），`mvn -o -f source/pom.xml -pl dts-analytics -am -Dtest=ProjectCockpitRequestIsolationTest,ProjectCockpitSourceAccessTest -Dsurefire.failIfNoSpecifiedTests=false test` 共 25 项既有测试通过。
- `NativeQueryTemplateService` 已支持将 `List<?>` 参数展开为多占位符 `?, ?, ?` 绑定（需把 `= {{deptVar}}` 规范为 `IN ({{deptVar}})` 或由服务端数据集统一包覆 `IN (:deptCodes)`）。
- 仓库项目执行监控模板（[gpmc-execution-board-v4.json](../../../../s10/datagovernance/05-applications/pjm/current/gpmc-execution-board-v4.json)）共 38 个组件，其中 13 个 SQL 组件均读取 `biz_dwd_project_node_v2`：
  - 筛选项：`项目执行监控-dept`、`项目执行监控-project`
  - 趋势与阶段：`gpmc-execution-completion-trend`、`gpmc-execution-stage`
  - 排名与甘特：`gpmc-execution-top-overdue`、`gpmc-execution-gantt-chart`
  - 计数 KPI：`gpmc-execution-kpi-incomplete`、`gpmc-execution-kpi-overdue-cnt`、`gpmc-execution-kpi-high-risk-open`
  - 比率 KPI（须按有效范围重算分子分母）：`gpmc-execution-kpi-completion`、`gpmc-execution-kpi-milestone`、`gpmc-execution-kpi-overdue-rate`、`gpmc-execution-kpi-overdue-done-rate`
