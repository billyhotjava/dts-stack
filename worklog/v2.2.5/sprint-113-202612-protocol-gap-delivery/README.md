# Sprint 113 协议补齐与核心能力收口

版本为 `v2.2.5`，开发分支基线为 `fbd17d995`，一轮评审代码为 `a3f9ebb94`，**最新二轮复核代码基线为 `4f6238c41`**（对应 [protocol-gap-review-20261202.xlsx](../req/protocol-gap-review-20261202.xlsx) 全部 125 条原文与 45 条「真实GAP清单」）。Sprint 自 2026-12-02 建立，状态为 **IN_PROGRESS**。结束日期、剩余容量和验收排期沿用项目安排，现有资料未记录具体承诺。

## 本期目标

补齐[技术协议原件](../../../docs/req/dts.pdf)和[真实 GAP 清单](../req/protocol-gap-review-20261202.xlsx)（原 1–29 号保留，二轮新增 30–45 号，共 45 条：41 条待研发/实施/确认口径，4 条转待正式验收）登记的功能、执行与交付缺口，同时收口模型工作台、大屏权限、数据集成、部门编码和独立主数据能力。

全局硬约束继续适用：**大模块不耦合纯状态拉取通信（State-Pull）、功能先简单满足协议要求、做完一个 Feature/波次才集中测试**。既有极简决策（D-01～D-06）见 [F1](features/F1-协议差距快速补齐与交付/README.md)。

## 合并范围与最新复核状态（`v2.2.5 @ 4f6238c41`）

| Feature | 迁移来源 | 范围与规模 | 2026-12-02 二轮复核状态（`4f6238c41`） |
|---|---|---|---|
| [F1 协议差距快速补齐与交付](features/F1-协议差距快速补齐与交付/README.md) | 原 Sprint 113 / F1 ← v2.2.4 Sprint 109 / F1 | S0–S12，共 **13 个 Story、52 份 Task**（原 43 份 + 二轮新增 9 份专项 Task） | **IN_PROGRESS**：一轮 18 项缺陷及 4 组缺口已收口；二轮针对 `4f6238c41` 实证核出 **2 项 P0**（GAP-14/23）与 **21 项 P1**（原 11 项深化 + 新增 10 项），4 项（GAP-09/18/19/20）转待正式验收 |
| [F2 模型工作台界面优化与重构](features/F2-模型工作台界面优化与重构/README.md) | 原 Sprint 114 / F2 ← v2.2.4 Sprint 109 / F4，关联 F3 | S1–S4，9 个续作 Task | **IN_PROGRESS**：一轮 `PARTIAL`/重试/删除预检已修复；二轮核出 `T031` 跨页批量发布因翻页清空 `summaryByModel` 仍排除他页已选模型，待补按需拉取与真实页面验收 |
| [F3 大屏数据权限 PJM 对照与存量转换](features/F3-大屏数据权限PJM对照与存量转换/README.md) | 原 Sprint 114 / F3 ← v2.2.4 Sprint 109 / F5/S4/T03 | 承接原 F5/S4/T03 及 TC11、TC12、TC17、TC22 | **STAGE1_DONE（待权威目录核对与实机验收）**：r8 ZIP 与清单已按源码重打包刷新，待权威部门目录核对与真实目标屏验收 |
| [F4 数据集成可靠性与用友 ERP 引擎收口](features/F4-数据集成可靠性与用友ERP引擎收口/README.md) | 原 Sprint 114 / F4 ← v2.2.4 Sprint 109 / F2、Sprint 110 / F9 | 原 F2/S1、S10、S14，F9/H06、H07 与凭据工具 | **IN_PROGRESS**：留存、OPM 与常规水位已编码；二轮核出 `GAP-10` 实时微批同水位低主键漏采/无主键 >10,000 行卡批，联动 `GAP-31` 多源策略口径与真实 ERP 账套联调 |
| [F5 全平台统一部门编码](features/F5-全平台统一部门编码/README.md) | 原 Sprint 115 / F5 ← v2.2.4 Sprint 110 / F10 | S1–S4 | **STAGE1_DONE（待阶段 2–4 升级演练与验收）**：预演零写入事务代理、严格校验模式与跨服务只读 `audit-summary`/`audit-all` 均已完成并通过 PG 17.6 实库测试 |
| [F6 独立主数据模块](features/F6-独立主数据模块/README.md) | 原 Sprint 115 / F6 ← v2.2.4 Sprint 112 / F1 | S1–S5 | **IN_PROGRESS**：启动阻断、对象 `payload`、`xid8` 并发游标保护与默认关闭的权威写路由已落地；待用户确认 `imgversion.conf`/Compose 正式发布配置与真实一体化联调（GAP-07） |

合并共 6 个 Feature。F1 的 13 个 Story 保留全部历史 43 份 Task 编号不改，并针对二轮新暴露的功能/执行缺口增补 9 份独立 Task（合计 **52 份 Task**）。

## 剩余工作与复核文档

- **二轮源码与协议复核（基线 `4f6238c41`）**：[review/20261202-v2-gap-review-4f6238c41.md](review/20261202-v2-gap-review-4f6238c41.md)（25 组代码/脚本发现 100% 实证定位）
- **一轮历史复核快照（基线 `a3f9ebb94`）**：[review/20261202-feature-and-protocol-review.md](review/20261202-feature-and-protocol-review.md)
- **后续执行总入口与波次排期**：[remaining-work.md](remaining-work.md)（Wave R2-0 P0 止血 → Wave R2-1 P1 低成本执行修补 → Wave R2-2 P1 功能闭环 → Wave R2-3 口径确认/现场联调与正式出包）

## 四阶段验证与交付状态

| 阶段 | 当前状态 | 准确事实说明 |
|---|---|---|
| **阶段 1：源码和本机测试** | **`4f6238c41` 已通过；二轮 23 项新发现待整改** | 一轮 18 项缺陷与 4 组功能补齐已全部通过编译、modernizer、单测/PG 17.6 IT 与 Chrome 95 构建；二轮复核发现的 2 项 P0 + 21 项 P1 + F2 `T031` 尚未编码。 |
| **阶段 2：鲲鹏 ARM64 正式构建和交付包（`116.204.25.38`）** | **`f5e0ddae3` 已构建；`4f6238c41` 及后续提交未重建** | `v2.2.5` 正式构建与部署服务器固定为旧鲲鹏 `116.204.25.38`（构建目录 `/opt/s10-stack/v2.2.5`）。此前已基于 `f5e0ddae3` 产出 7 个 ARM64 镜像与 `dts-patch-20261202-v225-r2`。 |
| **阶段 3：容器部署（`116.204.25.38:/data/dts-stack`）** | **`f5e0ddae3` 运行中；`4f6238c41` 及后续提交未部署** | `dts-patch-20261202-v225-r2` 已通过 `upgrade.sh check` 健康运行；后续新提交须走正式构建并经用户确认后再升级部署。 |
| **阶段 4：真实页面和业务验收** | **未执行** | 含 Chrome 95 / 360 / 奇安信实机走查、4 项转待验 GAP（09/18/19/20）、真实外部系统、采购业务对账、500 QPS 压测、信创适配及安全测评。 |

## F1 编码前初始源码基线（历史追溯）

以下为首轮实施前的原始基线记录，详见 [前后端源码核验与复用基线](features/F1-协议差距快速补齐与交付/assets/architecture-and-reuse-baseline.md)：

| # | 初始核验事实 / 缺陷 / 可复用底座 | 初始源码位置 | 对应 Story/Task |
|---|---|---|---|
| 1 | 销毁证明写入 `"SUCCEEDED"`，但统计 SQL 筛选 `'SUCCESS'` 导致销毁数恒为 0 | `CatalogLifecycleControlService.java:721` vs `CatalogGovernanceWorkbenchService.java:136` | `S0/T01` |
| 2 | 共享数据量分支硬编码 `owner_dept=null, data_volume=null`，按部门筛选归零且按授权条目计数 | `CatalogGovernanceWorkbenchService.java:116-118` | `S0/T02` |
| 3 | 治理审批默认放宽 `relaxed=true`、模型发布质量门禁默认放行 `quality-bypass=true` | `GovernanceProperties.java:12`、`application.yml:521`、`ModelPublicationQualityReconciler.java:29` | `S0/T03` |
| 4 | Keycloak 缺失 `passwordPolicy` 且 `bruteForceProtected=false`、`failureFactor=30`；Provision 脚本仅在 404 时导入 | `services/dts-keycloak/realm-dts.json:40-49`、`bin/lib/dts-keycloak-realm.sh:139-221` | `S0/T04` |
| 5 | `DataStandardAttachment` 无审批状态列，上传/删除经 `ModelingResource.java:394-471` 直接生效 | `DataStandardAttachment.java`、`DataStandardAttachmentService.java:47-119`、`StandardDocumentFiles.tsx` | `S1/T01` |
| 6 | 文件上传仅放行 `.xlsx/.xls/.csv`；`SourceConnector` SPI 仅有 `ApiHttpSourceConnector`；`docker-compose-app.yml` 已内置 `dts-kafka` 4.1.2；CDC 默认关闭 | `FileUploadService.java:408,1119`、`ConnectorCapabilityService.java:60-151`、`FileAccessStep.tsx:78-97,628` | `S2/T01–T04` |
| 7 | 填报功能全仓空白；`dts-platform/pom.xml` 已内置 `easyexcel:3.3.2` + `poi-ooxml:5.3.0`，具备受管 ODS 落库底座 | `dts-platform/pom.xml:259,439`、`OdsNativeStructureCreator.java`、`WorkbenchService.java:67-116` | `S3/T01–T05` |
| 8 | 图形管道已有 10 节点但缺 `SORT`/`SPLIT`；`ScriptStudioService` 为 `Thread.sleep` 模拟执行；已有 `PgStatementExecutor` 与 `AirflowClient` | `ModelTransformPipeline.java:22,123-126`、`ScriptStudioService.java:213-271`、`ModelTransformPipelineEditor.tsx` | `S4/T01–T03` |
| 9 | 元数据采集与发布直接写 `SYNCED`/`enabled=true`，无暂存审批态 | `JdbcCatalogSyncService.java:315-345`、`OpenMetadataAssetSyncService.java:213`、`CatalogDatasetResource.java:686-724` | `S5/T01–T02` |
| 10 | 无内置敏感值扫描与批量脱敏任务（仅有 `MaskingFunctions` 动态脱敏）；备份计划无定时执行，脚本仅全量 `pg_dump` | `CatalogClassificationService.java:193`、`MaskingFunctions.java`、`SecurityBackupService.java`、`bin/dts-backup:145` | `S6/T01–T04` |
| 11 | `DataStandardService` 与 `QualityRuleService` 无关联；质量失败仅写运行记录/问题单，无预警状态与展示 | `DataStandardService.java:236`、`QualityRuleService.java`、`QualityRunAuditCoordinator.java:70` | `S7/T01–T02` |
| 12 | `dts-dataservice` 缺 CSV 渲染、元数据查询、数据字典查询与受控数据更新接口 | `OpenDataResource.java:46-67`、`OpenApiAccessFilter.java`、`DataApiInternalResource.java` | `S8/T01–T04` |
| 13 | `dts-analytics/pom.xml` 已含 `poi-ooxml:5.3.0`，但 `ReportFactoryService:144` 仅允许 `html/markdown`；大屏设计器缺 6 类交互 | `ReportFactoryService.java:144`、`screens/types.ts:56-80`、`ScreenRuntimeContext.tsx`、`InteractionLayer.tsx` | `S9/T01–T03` |
| 14 | `OpsService.listAlerts:369` 仅查失败质量运行，无规则表与资源/性能监控；`AuditEntry` 缺 `target_ip`/`affected_feature`/`error_message` 等结构化列 | `OpsService.java:86,369`、`OpsAlertLogPage.tsx:63`、`OpsOverviewPage.tsx`、`AuditEntry.java` | `S10/T01–T03` |
| 15 | 平台无站内通知铃铛、无用户需求反馈、`WorkbenchService.todoItems` 仅聚合 3 类内部待办 | `WorkbenchService.java:67-116`、`header.tsx:36-40`、`WorkflowCenterPage.tsx` | `S11/T01–T03` |
