# Sprint 113 协议补齐与核心能力收口

版本为 `v2.2.5`，源基线为 `fbd17d995`，一轮评审代码为 `a3f9ebb94`，二轮起始审计基线为 `4f6238c41`，全量功能/离线包/16 份交付文档基线为 `b226dfb35` + `5653d35e3`，**协议复核台账基线为 `origin/v2.2.5 @ 066c2e8b9`**（对应 [protocol-gap-review-2026120.xlsx](../req/protocol-gap-review-2026120.xlsx) 全部 125 条原文、45 条「真实GAP清单」与 144 项 `PG-001`～`PG-144` 矩阵）。Sprint 自 2026-12-02 建立，协议基线的阶段 1 主体已完成。25.38 曾按 `066c2e8b9` 部署全部 7 个应用镜像，安装介质、页面全量验收与外部联调待完成，见 [三轮架构与 GAP 复核](review/20261204-v3-architecture-gap-review-9bb2c8bf4.md)。产品新增范围的实施状态见下表。结束日期、剩余容量和验收排期沿用项目安排，现有资料未记录具体承诺。

## 本期目标

补齐[技术协议原件](../../../docs/req/dts.pdf)和[真实 GAP 清单](../req/protocol-gap-review-2026120.xlsx)（原 1–29 号保留，二轮新增 30–45 号，共 45 条）登记的功能、执行与交付缺口，同时收口模型工作台、大屏权限、数据集成、部门编码、通用主数据管理子系统以及全套 16 份正式交付文档底稿（[docs/delivery-v2.2.5/README.md](../../../docs/delivery-v2.2.5/README.md)）。

全局硬约束继续适用：**大模块不耦合纯状态拉取通信（State-Pull）、功能先简单满足协议要求、做完一个 Feature/波次才集中测试**。既有极简决策（D-01～D-06）见 [F1](features/F1-协议差距快速补齐与交付/README.md)。

## Feature 范围与状态

| Feature | 来源 | 范围与规模 | 状态 |
|---|---|---|---|
| [F1 协议差距快速补齐与交付](features/F1-协议差距快速补齐与交付/README.md) | 原 Sprint 113 / F1 ← v2.2.4 Sprint 109 / F1 | S0–S12，共 **13 个 Story、52 份 Task**（原 43 份 + 二轮新增 9 份专项 Task） | **STAGE1_DONE（待阶段 2–4 构建部署与现场验收）**：`01d6180f1`→`b226dfb35`（9 轮功能/治理包）、`5653d35e3`（16 份正式交付文档）与 `ab2ab9163`（Batch R6-1 对抗审计 P0/P1 加固：RLS/脱敏/受控写入/Keycloak 安全策略/采集连接器/质量告警清洗/图形编排）及 Batch R6-2 文档校准全部完成，45 条 GAP 本地可交付代码/UI/脚本/7 套离线 dbt 包（`checked=383 missing=0 mismatches=0`）与文档底稿均 100% 就绪 |
| [F2 模型工作台界面优化与重构](features/F2-模型工作台界面优化与重构/README.md) | 原 Sprint 114 / F2 ← v2.2.4 Sprint 109 / F4，关联 F3 | S1–S4，9 个续作 Task | **STAGE1_DONE（待阶段 2–4 正式包与页面验收）**：`T031` 跨页批量发布按需补拉摘要（`5f8ee964d`）、跨库围栏指引（`d413da9a8`/`b226dfb35`）及图形化加工多源策略与编排加固（`ab2ab9163`）全部完成并通过单元/前端测试 |
| [F3 大屏数据权限 PJM 对照与存量转换](features/F3-大屏数据权限PJM对照与存量转换/README.md) | 原 Sprint 114 / F3 ← v2.2.4 Sprint 109 / F5/S4/T03 | 承接原 F5/S4/T03 及 TC11、TC12、TC17、TC22 | **STAGE1_DONE（待权威目录核对与实机验收）**：r8 ZIP 与清单已按源码重打包刷新并通过 `PjmR8DeliveryPackageContractTest`（`4cfd63680`）；`ab2ab9163` 进一步加固大屏合规、预热缓存与字段值权限过滤；待权威部门目录核对与真实目标屏验收 |
| [F4 数据集成可靠性与用友 ERP 引擎收口](features/F4-数据集成可靠性与用友ERP引擎收口/README.md) | 原 Sprint 114 / F4 ← v2.2.4 Sprint 109 / F2、Sprint 110 / F9 | 原 F2/S1、S10、S14，F9/H06、H07 与凭据工具 | **STAGE1_DONE（待真实源与用友 ERP 账套联调）**：`GAP-10/31` 实时微批有界回看 Upsert、无主键 PG `ctid` 排空与非 PG 显式报错（`96d1e7b9a`）、API/Kafka Upsert+SSL（`d413da9a8`）、连接器注册表（`b226dfb35`）及直采文件/API 快照/前端表单对抗加固（`ab2ab9163`）全部通过单测；待真实 ERP/外部库联调 |
| [F5 全平台统一部门编码](features/F5-全平台统一部门编码/README.md) | 原 Sprint 115 / F5 ← v2.2.4 Sprint 110 / F10 | S1–S4 | **STAGE1_DONE（待阶段 2–4 升级演练与验收）**：预演零写入事务代理、严格校验模式与跨服务只读 `audit-summary`/`audit-all` 均已完成并通过 PG 17.6 实库测试 |
| [F6 通用主数据管理子系统](features/F6-独立主数据模块/README.md) | 原 Sprint 115 / F6 ← v2.2.4 Sprint 112 / F1，2026-12-07 调整为通用子系统 | S1–S7 保留服务、目录及来源基础。S8–S13 支持配置对象、维护和审批记录、处理来源和质量、归并、分发及跨域验收，S8–S13 共 24 个 Task；S14 子菜单、对象独立页面与审批接口 4 个 Task；S15–S21 业界对标补齐 28 个 Task（跨期候选，未计入本期容量） | **IN_PROGRESS**。端到端样例已贯通，仍有按对象编码的硬编码（设计差距 `G-01`–`G-11`）。2026-12-07 确认对象编码全局唯一、审核人发布默认不限制、供应商与合同模板移出代码；本期按 S8/T02、T05 → S9/T02 → 页面与测试推进，关键路径约 22 人日（估算假设）。组织、部门、人员及其维护审批归 `dts-admin`。S4/S5 与一体化联调（`GAP-07`）独立跟踪。 |
| [F7 PostgreSQL 计算结果同步到达梦](features/F7-PostgreSQL结果同步达梦/README.md) | 产品新增需求（`V225-F7`） | S1–S3，10 个 Task | **DRAFT**。现有 Addax 作业配置检查通过。达梦实际写入、事务发布和正式交付待执行。 |
| [F8 模型变更联动与独立试算](features/F8-模型变更联动与独立试算/README.md) | 迁自 `v2.2.4` Sprint 109 `F3/S18`（`V225-F8`） | S1–S3，9 个 Task | **DRAFT**（第五版，已吸收 2026-12-05 源码评审：补齐公共维表/S17 写方解耦、临时 Schema 隔离编译、执行构建失败阻断调度、正式离线包与轻量 `.sql` 双通道导入、Airflow 动态拉包与互斥排队及与 F7 的 State-Pull 状态契约）；待 6 项决策确认、现网盘点与实施。 |
| [F9 OpenMetadata 与 DTS 分工落地](features/F9-OpenMetadata与DTS分工落地/README.md) | 产品新增需求（`V225-F9`，2026-12-05 架构讨论） | S1–S5，19 个 Task | **IN_PROGRESS**。D1–D8 和 25.38 只读基线已记录。元数据定时同步、采集状态和字段探查展示已接入，待现场令牌与真实数据联调。字段血缘是否接入取决于对比评估。 |

Sprint 共登记 9 个 Feature。F1 的 13 个 Story 共 52 个 Task；F7 新增 3 个 Story 和 10 个 Task，按独立产品需求跟踪；F8 迁自 `v2.2.4 F3/S18` 并拆分 3 个 Story、9 个 Task，待 6 项决策确认与 25.38 只读盘点后按 `S1 → S2 → S3` 推进，通过只读状态契约与 F7 解耦协同；F9 新增 5 个 Story 和 19 个 Task，按独立产品需求跟踪，先做 S1 的分工确认和现场核对，再推进 S2–S4，最后由 S5 统一交付验收。 [F7 执行顺序与联合验收](features/F7-PostgreSQL结果同步达梦/README.md) · [F8 架构设计与联合验收](features/F8-模型变更联动与独立试算/README.md) · [F9 分工界面与联合验收](features/F9-OpenMetadata与DTS分工落地/README.md)

## 剩余工作、交付文档与历史复核归档

- **三轮架构与 GAP 复核（`9bb2c8bf4`，当前未闭合项权威入口）**：[review/20261204-v3-architecture-gap-review-9bb2c8bf4.md](review/20261204-v3-architecture-gap-review-9bb2c8bf4.md)
- **当前剩余工作与四阶段退出条件**：[remaining-work.md](remaining-work.md)（登记 `01d6180f1`→`ab2ab9163` + Batch R6-2 全量台账与 G3/G4 未执行清单）
- **全套 16 份正式交付文档总索引**：[docs/delivery-v2.2.5/README.md](../../../docs/delivery-v2.2.5/README.md)（含 [14-internal-test-plan-and-report.md](../../../docs/delivery-v2.2.5/14-internal-test-plan-and-report.md) 与 [08-acceptance-test-and-external-signoff-ledger.md](../../../docs/delivery-v2.2.5/08-acceptance-test-and-external-signoff-ledger.md)）
- **144 项 PG/Jira 跟踪矩阵（CSV）**：[protocol-gap-task-matrix.csv](features/F1-协议差距快速补齐与交付/assets/protocol-gap-task-matrix.csv)
- **二轮历史审计基线（`4f6238c41`）**：[review/20261202-v2-gap-review-4f6238c41.md](review/20261202-v2-gap-review-4f6238c41.md)（25 组代码/脚本发现 100% 实证定位，对应整改已在 `5f8ee964d`～`ab2ab9163` 闭环）
- **一轮历史复核快照（`a3f9ebb94`）**：[review/20261202-feature-and-protocol-review.md](review/20261202-feature-and-protocol-review.md)

## 四阶段验证与交付状态（截至 `9bb2c8bf4`）

| 阶段 | 当前状态 | 事实说明 |
|---|---|---|
| **阶段 1：源码、本机测试、离线包与文档底稿（G2）** | **主体完成，存在未闭合项** | `01d6180f1`～`190af3ddd` 已完成 45 条 GAP 的主体源码、7 套离线 dbt 包与 16 份交付文档底稿。三轮复核登记 R3-01～R3-07：GAP-09 日志计划生效 422、GAP-21 导出弹窗误提示与报表工厂 403、GAP-12 Python/Shell 缺沙箱运行条件、GAP-10 回看窗口口径、GAP-02 外部待办外推、F6 未进 `imgversion.conf`。 |
| **阶段 2：鲲鹏 ARM64 正式构建和交付包（`116.204.25.38` — G3）** | **同一 SHA 全量镜像已构建；安装介质未制作** | `066c2e8b9` 构建全部 7 个应用镜像并产出全量镜像补丁包，见 [同一提交全量部署记录](review/20261204-2538-full-deploy-066c2e8b9.md)。整套安装介质与双套光盘未制作。 |
| **阶段 3：容器部署（`116.204.25.38:/data/dts-stack`）** | **已部署，版本一致** | 7 个应用容器均运行 `066c2e8b9`，`upgrade.sh check` 通过。脚本回滚备份含新镜像，正式回滚来源为 legacy-dist 历史归档。存量 Keycloak `S10` realm 加固待确认。 |
| **阶段 4：真实页面和业务验收（G4）** | **部分页面已验收，其余未执行** | GAP-09/21/22 已做现场与 Chrome 95 复测（见 [现场复测](review/20261204-2538-site-retest-190af3ddd.md)、[Chrome 95 验收](review/20261204-2538-chrome95-ui-retest.md)）。360 / 奇安信实机、外部系统与四库联调、采购/PJM 真实源对账、500 QPS 实机压测、甲方书面口径（`PG-142`）、文档签收与安全测评未执行。 |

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
