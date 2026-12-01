# Sprint 113：协议差距快速补齐与交付

版本：`v2.2.5`；建立日期：2026-12-02；代码基线：`v2.2.5` @ `9d0af8644`（父提交 `origin/v2.2.4` @ `fbd17d995`）。
状态：**IN_PROGRESS（三大原则与 D-01～D-06 已确认，按 Wave 0→3 推进编码，Feature 完成后统一测试）**。
类型：Feature Delivery + Security & Governance Hardening。

## 1. 目标与三大核心原则

在 `v2.2.5` 快速开发分支上，围绕 [docs/req/dts.pdf](../../../docs/req/dts.pdf) 与 [protocol-gap-review-20261110.xlsx](../req/protocol-gap-review-20261110.xlsx)（29 条真实 GAP），消化迁移原 `v2.2.4/sprint-109/F1`，严格遵循以下三条原则：

1. **大模块解耦、状态拉取通信**：各模块只更新自身状态表，绝不跨模块推送写库或耦合事件总线；工作台待办、站内通知、质量规则同步、运维告警全部通过**读取源模块状态**实现联动。
2. **极简优先、满足协议即可**：不造复杂框架、不引入新重型中间件（不引 Debezium/Flink/Airbyte/Spark），用最少的新表、最直接的实现满足协议条款。
3. **做完一个 Feature 才统一测试**：单个 Task 编码期间不逐个反复跑重型测试套件；待整个 Feature 编码收口后，集中统一跑全量编译、单测、PG 集成测试与前端 Chrome 95 构建回归。

| Feature（EPIC） | 稳定标识 | 完整目标 | Story / Task | 状态 |
|---|---|---|---|---|
| [F1 协议差距快速补齐与交付](features/F1-协议差距快速补齐与交付/README.md) | `DTS-V225-PROTOCOL-GAP-DELIVERY`（溯源 `DTS-PROTOCOL-UI-REVIEW`） | 以解耦、极简方式补齐 17 条产品代码/配置真实 GAP（39 编码 Task），承接 12 条实施/联调/非功能 GAP（4 治理 Task），保持 144 项 PG/Jira 全量可追溯 | 13 Story / 43 Task | IN_PROGRESS |

## 2. 源码核验 Context Ledger（2026-12-02 实查基线）

详见 [前后端源码核验与复用基线](features/F1-协议差距快速补齐与交付/assets/architecture-and-reuse-baseline.md)：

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

## 3. 实施波次与 Feature 级统一测试节奏

按 **连续编码 → Feature 收口统一测试** 执行：
- **Wave 0（P0 止血）**：`S0/T01–T05`
- **Wave 1（快赢与审批/通知读态）**：`S8/T01`、`S9/T01`、`S11/T01–T02`、`S1/T01`、`S5/T01–T02`、`S4/T01`
- **Wave 2（核心功能补齐）**：`S2/T01–T03`、`S4/T02–T03`、`S6/T01–T04`、`S7/T01–T02`、`S8/T02–T04`、`S10/T01–T03`
- **Wave 3（高交互/独立模块）**：`S9/T02–T03`、`S3/T01–T05`、`S2/T04`、`S11/T03`
- **Feature 统一测试收口（原则三）**：待整个 Feature 编码全部完成（或按用户指定的 Feature 切片全部编码完成）后，一次性集中执行后端全量相关单测/PG 集成测试、前端 `tsc --noEmit` / `biome check` / `vitest` / Chrome 95 `pnpm build` 及 GitNexus `detect-changes`。

## 4. Gate Registry 与四阶段验收边界

| Gate | 范围 | 项目 | 当前状态 | 证据 / 缺口 |
|---|---|---|---|---|
| G0 | F1 | 协议原文、真实 GAP 与源码基线核验 | **PASS** | `docs/req/dts.pdf` + `protocol-gap-review-20261110.xlsx` + 2026-12-02 源码核验 |
| G1 | F1 | Feature / Story / Task 设计（三大原则重构版）与决策确认 | **PASS** | 用户已确认三大原则与 D-01～D-06，进入编码阶段 |
| G2 | F1 | 全部 39 项编码完成后的 Feature 级统一测试与 Chrome 95 构建 | **NOT_RUN** | 遵循原则三：做完整个 Feature 再集中测试 |
| G3 | F1 | `84.99` ARM64 正式构建与交付包核验（严守 `imgversion.conf`） | **NOT_RUN** | 需先更新 `v2.2.5` 的 `imgversion.conf` 标签 |
| G4 | F1 | 容器部署（经用户确认）与真实页面/甲方业务验收 | **NOT_RUN** | 含 `84.99` 整栈测试与 `25.38` 模拟现场回归 |
