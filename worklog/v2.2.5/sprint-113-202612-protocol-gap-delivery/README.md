# Sprint 113 协议补齐与核心能力收口

版本为 `v2.2.5`，开发分支基线为 `fbd17d995`，本次评审代码为 `a3f9ebb94`。Sprint 自 2026-12-02 建立，状态为 **IN_PROGRESS**。结束日期、剩余容量和验收排期沿用项目安排，现有资料未记录具体承诺。

## 本期目标

补齐[技术协议原件](../../../docs/req/dts.pdf)和[真实 GAP 清单](../req/protocol-gap-review-20261110.xlsx)登记的功能及交付缺口，同时收口模型工作台、大屏权限、数据集成、部门编码和独立主数据能力。既定原则继续适用。跨模块通过状态读取协作，优先复用既有能力，Feature 收口后集中验证。实时采集、审批和入口等既有决策见 [F1](features/F1-协议差距快速补齐与交付/README.md)。

## 合并范围与来源

| Feature | 迁移来源 | 范围与原编号 | 2026-12-02 复核状态 |
|---|---|---|---|
| [F1 协议差距快速补齐与交付](features/F1-协议差距快速补齐与交付/README.md) | 原 Sprint 113 / F1 ← v2.2.4 Sprint 109 / F1 | S0–S12，共 13 个 Story、43 份 Task | 部分实现，存在协议功能缺口，S12 资产已提交 |
| [F2 模型工作台界面优化与重构](features/F2-模型工作台界面优化与重构/README.md) | 原 Sprint 114 / F2 ← v2.2.4 Sprint 109 / F4，关联 F3 | S1–S4，9 个续作 Task | 列表、详情与批量操作已编码，待缺陷收口与真实页面验收 |
| [F3 大屏数据权限 PJM 对照与存量转换](features/F3-大屏数据权限PJM对照与存量转换/README.md) | 原 Sprint 114 / F3 ← v2.2.4 Sprint 109 / F5/S4/T03 | 承接原 F5/S4/T03 及 TC11、TC12、TC17、TC22 | PJM 映射与转换引擎已编码，待存量屏联调和验收 |
| [F4 数据集成可靠性与用友 ERP 引擎收口](features/F4-数据集成可靠性与用友ERP引擎收口/README.md) | 原 Sprint 114 / F4 ← v2.2.4 Sprint 109 / F2、Sprint 110 / F9 | 原 F2/S1、S10、S14，F9/H06、H07 与凭据工具 | 留存、OPM 和水位改动已编码，待边界缺陷收口与真实账套联调 |
| [F5 全平台统一部门编码](features/F5-全平台统一部门编码/README.md) | 原 Sprint 115 / F5 ← v2.2.4 Sprint 110 / F10 | S1–S4 | 策略、迁移工具与回归记录已提交，待鉴权与迁移复核 |
| [F6 独立主数据模块](features/F6-独立主数据模块/README.md) | 原 Sprint 115 / F6 ← v2.2.4 Sprint 112 / F1 | S1–S5 | 独立模块与搬迁工具已提交，消费联动和正式发布待完成 |

合并共 6 个 Feature。F1 的 13 个 Story 和 43 份 Task 文档全部保留。F2–F6 继续按各自 Feature 文档引用原 Story、Task、用例和测试记录。原 Sprint 114、115 的内容归入此处，历史执行波次和旧编号用于追溯。

## 剩余工作

[剩余工作与验收条件](remaining-work.md)是 F1–F6 后续执行入口，记录两类 P0、逐项整改、计划依赖和 29 条之外的验收证据。先恢复平台和管理端启动，再走真实的采集、审批、授权、发布与状态同步路径。

## 验证与交付

| 阶段 | 本轮结果 |
|---|---|
| 源码和本机测试 | 已提交实现与原本机验证记录。独立复跑范围、未覆盖路径与缺陷见 [代码与协议复核](review/20261202-feature-and-protocol-review.md) |
| 鲲鹏 ARM64 正式构建和交付包 | 未执行 |
| 容器部署 | 未执行 |
| 真实页面和业务验收 | 未执行。包括真实外部系统、采购业务、信创及第三方材料的取证 |

## F1 编码前源码基线

以下为实施前记录。详见 [前后端源码核验与复用基线](features/F1-协议差距快速补齐与交付/assets/architecture-and-reuse-baseline.md)：

| # | 核验事实 / 缺陷 / 可复用底座 | 精确源码位置 | 对应 Story/Task |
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
