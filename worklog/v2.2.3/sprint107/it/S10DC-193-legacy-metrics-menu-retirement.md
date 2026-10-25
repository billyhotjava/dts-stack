# S10DC-193：旧库升级后的指标与语义菜单归并

日期：2026-10-24。目标分支：v2.2.3。

## 原因与修复

Jira 附件选中旧菜单“指标工作台”（/bi-apps/metrics/center），页面却显示新版“原子指标”。
升级前现场 portal_menu 仍有 id 1052–1056 的“指标与语义”及四个叶子菜单，均 deleted=false。
现有前端已明确将旧地址转到新版数据建模；当前 portal-menu-seed.json 已移除这些旧菜单，
但老库缺少对应的前向清理迁移，导致菜单标题与当前功能边界不一致。

新增 20261024_01_retire_legacy_bi_metrics_menu.xml，并在 master.xml 注册一次。
仅软删除 metricsWorkbench、metricsDictionary、metricsSemantic、metricsPublish 四个已无活动子菜单的内置项；
metricsCenter 目录仅在没有活动子菜单时软删除。自定义子菜单及其祖先保留。
不改指标、模型、业务数据表或角色/菜单可见性绑定，不改已有迁移及其校验和。
旧深链接继续由现有前端兼容跳转：

| 旧地址 | 当前功能 |
|---|---|
| /bi-apps/metrics/center | 数据建模 / 数据指标 / 原子指标 |
| /bi-apps/metrics/assets | 数据建模 / 数据指标 / 原子指标 |
| /bi-apps/metrics/semantic | 数据建模 / 维度建模 / 模型工作台 |
| /bi-apps/metrics/publish | 数据建模 / 建模概览 |

GitNexus 已重建索引并执行 master.xml 上游影响分析。文件节点没有解析出的调用关系，风险 UNKNOWN；
不能据此认定无影响。人工核对范围为 dts-admin 启动时的菜单迁移和五个旧内置菜单。
没有修改现有函数、类、方法或前端路由。

## 已执行验证

远程 /opt/prod/s10/v2.2.3，使用已安装 ARM64 Maven/JDK21 容器执行仓库 Maven test 生命周期，
-pl dts-admin -am，指定新增及相邻菜单回归测试。Testcontainers PostgreSQL 17.4 为独立临时测试数据库，
未对现场库手动执行修复 SQL。当前 Docker 环境 Ryuk 启动失败，测试运行设置 TESTCONTAINERS_RYUK_DISABLED=true，
JUnit 仍负责临时容器生命周期。

先运行新增测试确认缺少迁移时失败（6 项中 1 个断言失败、5 个缺失迁移错误），
补齐迁移后 44 项全部通过，失败/错误/跳过均为 0：

- LegacyBiMetricsMenuRetirementLiquibaseTest：6 项，覆盖旧库五项精确退役、幂等、
  自定义子菜单、内置叶子下自定义菜单保护、仅回退本次改动、授权绑定保留、新库无操作及种子/注册契约。
- LegacyModelingStrategyMenuRetirementLiquibaseTest：1 项。
- OrchestrationMenuRetirementLiquibaseTest：1 项。
- PortalMenuImplementationOrderSeedContractTest：4 项。
- PortalMenuSeedDefaultsContractTest：25 项。
- PortalPrimaryMenuOrderLiquibaseTest：3 项。
- ScreenDataPortalMenuSeparationLiquibaseTest：3 项。
- WarehousePlanningMenuConvergenceLiquibaseTest：1 项。

原始日志：/tmp/s10dc193-red-r2.log、/tmp/s10dc193-green.log。
Git diff --check 通过。正式构建前须提交并确认工作区干净。

## 发布与验收要求

只需重建 dts-admin；不需要重建前端。名称/tag 以本分支 imgversion.conf 为准。
通过 builds/dts-build.sh 正式构建，在 /data/dts-stack 由原 Compose 配置部署。
启动后 Liquibase 自动执行新迁移；禁止手改现场数据库替代发布。

需核验菜单树不再暴露五个过时内置入口；新版原子指标、模型工作台、建模概览和 BI 菜单仍正常，
四个旧深链接仍可兼容打开。用 xiezm 在真实页面及 Chrome 95 回归。
退回程序镜像不会自动回滚菜单数据；需要回退时执行该 changeset 的正式 Liquibase rollback，
仅恢复由本次 actor 标记且此后未被他人修改的行，保留所有授权绑定。

截至本记录：源码与 44 项测试已完成；正式镜像构建、部署和页面验收待执行。
测试期间 84.99 的 DTS 容器被另一个操作移除，已请求确认环境重建归属，未擅自重建全环境。

## 2026-10-25 正式构建与 84.99 部署

源码 `8f5438245`。部署前，在同一 SHA 上复测上列 8 个测试类，44 项通过（Testcontainers PG 17.4）。

构建与部署：

- 正式入口与 analytics 同包构建；admin 镜像为 `sha256:54fce802875d…`；
- 在 `/data/dts-stack` 原 Compose 中只重建 admin 与 analytics。

核对结果：

- changeset `20261024-01-retire-legacy-bi-metrics-menu` 于 16:51:06 EXECUTED；
- `portal_menu` 1052–1056 由 `deleted=f` 变为 `t`，`last_modified_by` 为本次 actor；
- 无残留 Liquibase 锁；
- admin 健康检查返回 UP，日志无 ERROR。

菜单树、新入口与旧深链接的页面回归（xiezm、Chrome 95）尚未执行。见 [发布记录](20261025-f2-t13-deployment.md)。
