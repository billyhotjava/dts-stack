# 前后端源码核验、状态通信协议与极简复用基线（v2.2.5）

核验时间：2026-12-02；源码基线：`v2.2.5` @ `9d0af8644`（父提交 `origin/v2.2.4` @ `fbd17d995`）。
本文档为 `v2.2.5/sprint-113/F1` 全部 39 个编码 Task 的统一工程技术手册，严格贯彻三大原则：**大模块不耦合纯状态通信、极简实现满足协议、做完整个 Feature 再集中测试**。

---

## 1. 模块解耦与状态拉取通信契约（原则一）

- **硬约束**：任意业务模块 A 严禁直接注入模块 B 的 Service 进行写操作，严禁跨模块直接写对方数据库表，严禁引入跨模块强耦合事件总线或 Outbox 推送队列。
- **唯一通信模式**：模块 A 只更新自身领域表中的状态字段，并提供轻量只读状态查询方法/内部接口；模块 B 在需要展示或评估时，主动查询模块 A 的当前状态。

| 状态提供方模块 | 自身状态表与核心状态字段 | 消费者（只读查询方） |
|---|---|---|
| 数据标准（`S1`） | `data_standard.version`、`data_standard_attachment.approval_status` | 质量规则同步（读标准版本）、工作台待办/通知（读 `PENDING_*` 附件） |
| 数据填报（`S3`） | `fill_task_assignment.status`（`PENDING/DRAFT/SUBMITTED/APPROVED/REJECTED`） | 工作台待办/通知（读本人/本部门 `PENDING` 任务） |
| 元数据/生命周期（`S0/S5`） | `catalog_metadata_staging.status`、`catalog_lifecycle_request.status`、`catalog_destruction_proof.result_status` | 工作台待办（读 `PENDING`）、生命周期监控面板（实时聚合统计） |
| 安全/脱敏/备份（`S6`） | `security_sensitive_finding.confirm_status`、`security_masking_run.status`、`security_backup_run.status` | 敏感监控查询、运维告警规则评估（读失败备份状态） |
| 数据质量（`S7`） | `gov_quality_run.status` / `alert_status`（`OPEN/RESOLVED`） | 工作台待办、站内通知铃铛、运维告警规则评估 |
| 报表/大屏（`S9/S11`） | `bi_report_link.published_at` / `status=PUBLISHED` | 站内通知铃铛（读取近 30 天已发布且未读条目） |
| 运维告警（`S10`） | `ops_alert_event.status`（`OPEN/ACKED/RESOLVED`） | 工作台待办、站内通知铃铛 |
| 门户需求/外部待办（`S11`） | `workbench_requirement_feedback.status`、`workbench_external_todo.status`、`platform_notification_read` | 工作台首页、待办中心、站内通知铃铛 |

---

## 2. 各服务 Liquibase Changelog 路径与命名规范

| 服务 | `master.xml` | Changelog 目录 | 命名规范 | 当前最新文件 |
|---|---|---|---|---|
| `dts-platform` | `source/dts-platform/src/main/resources/config/liquibase/master.xml` | `source/dts-platform/src/main/resources/config/liquibase/changelog/` | `YYYYMMDD_NN_<snake_case>.xml`，`relativeToChangelogFile="false"` | `20261201_02_pending_binding_view_scope.xml` |
| `dts-dataservice` | `source/dts-dataservice/src/main/resources/config/liquibase/master.xml` | `source/dts-dataservice/src/main/resources/config/liquibase/changelog/` | `YYYYMMDD_NN_<snake_case>.xml`/`.sql`，`relativeToChangelogFile="false"` | `20261119_01_app_product_grant.sql` |
| `dts-analytics` | `source/dts-analytics/src/main/resources/config/liquibase/master.xml` | `source/dts-analytics/src/main/resources/config/liquibase/changelog/` | 4 位递增序号 `NNNN_<snake_case>.xml`，`relativeToChangelogFile="false"`（下一个 `0058_`） | `0057_screen_access_extra_dept_codes.xml` |
| `dts-ingestion` | `source/dts-ingestion/src/main/resources/config/liquibase/master.xml` | `source/dts-ingestion/src/main/resources/config/liquibase/changelog/` | `YYYYMMDD_NN_<snake_case>.xml`，`relativeToChangelogFile="false"` | `20261117_01_deleted_model_task_cleanup.xml` |
| `dts-admin` | `source/dts-admin/src/main/resources/config/liquibase/master.xml` | `source/dts-admin/src/main/resources/config/liquibase/changelog/` | 按 `dts-admin` 现有序号追加 | 编码前核查最新文件 |

---

## 3. 极简复用底座清单（原则二：不引重型新中间件）

| 底座能力 | 现有代码 / 依赖 | 极简复用方式 |
|---|---|---|
| Excel / Word 文档 | `dts-platform/pom.xml` 已含 `easyexcel:3.3.2` + `poi-ooxml:5.3.0`；`dts-analytics/pom.xml` 已含 `poi-ooxml:5.3.0` | `S3/T05` 填报模板导出/导入、`S9/T01` Word `.docx` 报告导出 |
| 受管 ODS 落库 | `OdsNativeStructureCreator`、`ManagedFileLandingGuard`、`StagingTableService` | `S2` JSON/日志/Kafka/实时微批、`S3` 填报汇总直接落受管 ODS |
| 内置 Kafka | `docker-compose-app.yml:1163-1214` 已含 `dts-kafka` 4.1.2 | `S2/T03` Kafka 采集、`S2/T04` 实时微批消费（不引 Debezium/Flink/Airbyte） |
| 脚本与备份执行 | `PgStatementExecutor`、`AirflowClient`、`bin/dts-backup`、PG 17.6 | `S4/T03` SQL/Python/Shell 实跑、`S6/T03–T04` 定时与增量备份 |
| 对外开放网关 | `dts-dataservice`（`OpenApiAccessFilter`、`ExternalAppService`、`OpenDataResource`） | `S8/T01–T04` CSV、元数据、字典、受控写入统一落位 `/openapi/**` |
| 动态脱敏函数 | `MaskingFunctions`（`NULL/REDACT/MASK/HASH/TOKENIZE/CUSTOM`） | `S6/T01` 掩码存扫描样例、`S6/T02` 批量脱敏与效果预览 |

---

## 4. 前端现有完整菜单保护与无破坏嵌入地图

保留全部 62 个正式菜单和既有页面，仅做增量页内嵌入（唯一提案新菜单为 `S3` 数据填报，待 **D-01** 确认）：

| Story | 现有宿主页面 / 组件 | 增量嵌入点 |
|---|---|---|
| `S0` | `AssetOverviewPage.tsx`、`dts-admin-webapp/.../ops-config.tsx` (`SECURITY` Tab) | 展示修复后统计与严格审批；管理端 `SECURITY` Tab 增加极简策略卡片与解锁 |
| `S1` | `StandardsPage.tsx`、`StandardDocumentFiles.tsx` | 行操作复用附件抽屉；附件列表增加审批状态列与通过/驳回按钮 |
| `S2` | `FileAccessStep.tsx`、`ConnectionProfileFormModal.tsx`、`AccessWorkspace.tsx`、`AccessPlanWizardPage.tsx`、`LandingScheduleStep.tsx` | 扩展 `.json/.jsonl/.log/.txt`、`mq` 连接与向导、实时微批模式 |
| `S3` | 提案 `/foundation/data-sources/filling` + `AccessWorkspace.tsx` 快捷入口 | 4 个简洁页签（表单设计 / 填报任务 / 我的填报 / 汇总与导入导出） |
| `S4` | `ModelTransformPipelineEditor.tsx`、`ModelTransformPipelineNodeFields.tsx`、`modelTransformPipeline.ts`、`ScriptStudioPage.tsx` | 扩展 `SORT`、`SPLIT` 表单；脚本页扩展类型、参数与真实日志/退出码 |
| `S5` | `MetadataManagementPage.tsx`、`MetadataPage.tsx`、`AssetOverviewPage.tsx` | 增加「待审批变更」抽屉；资产概览顶部增加全局生命周期统计卡 |
| `S6` | `data-security.tsx`、`SensitiveFieldDetectionPanel.tsx` | 升级规则库/扫描监控/批量脱敏与预览；新增第 5 个 Tab「备份与恢复」 |
| `S7` | `features/data-quality/RulesPages.tsx`、`MonitorPages.tsx`、`RunPages.tsx` | 顶栏增「按标准生成」「同步标准」；监控页补预警开关/责任人与预警展示 |
| `S8` | `ApiServicesPage.tsx`、`ExternalAppDetailDrawer.tsx` | 试查升级支持表格/JSON/XML/CSV；补内置接口与受控更新白名单配置 |
| `S9` | `ReportFactoryPage.tsx`、`AnalysisEditorPage.tsx`、`screens/types.ts`、`ScreenRuntimeContext.tsx`、`InteractionLayer.tsx`、`BehaviorConfigSection.tsx` | 报告/分析增加 `Word (.docx)` 按钮；大屏右侧扩展 6 类交互配置与运行态执行 |
| `S10` | `OpsAlertLogPage.tsx`、`OpsOverviewPage.tsx`、`dts-admin-webapp/.../audit-center.tsx` | 告警页补筛选/规则/处置/待办；运行概览增第 3 Tab「资源与性能监控」；审计展示六要素 |
| `S11` | `layouts/dashboard/header.tsx`、`workbenchComponentRegistry.tsx`、`WorkflowCenterPage.tsx` | 顶栏增 `<NotificationBell />`；工作台增需求反馈卡片；待办页扩展全量内部与外部待办 |

---

## 5. Chrome 95 约束与 Feature 级集中测试命令（原则三）

1. **Chrome 95 编码红线**：禁用无 polyfill API（`Object.groupBy`、`AbortSignal.timeout`、`toSorted`、`findLast`）、禁用 CSS `:has()` / `@container` / 原生 CSS nesting、禁止任何外部 CDN/在线资源。
2. **Feature 收口统一测试命令（全部编码完成后集中执行）**：
   - GitNexus 影响检查：`node .gitnexus/run.cjs detect-changes --scope all --repo .`
   - 后端编译与集中测试：`mvn -f source/<module>/pom.xml test -Dtest=<FeatureTestSuite>`
   - 前端类型检查与静态检查：`cd source/dts-platform-webapp && pnpm exec tsc --noEmit && pnpm exec biome check <changed_files>`
   - 前端单测与 Chrome 95 legacy 构建：`cd source/dts-platform-webapp && pnpm exec vitest run <test_files> && pnpm build`
   - 管理端构建（涉及菜单或管理端改动时）：`cd source/dts-admin-webapp && pnpm run sync:portal-menus && pnpm build`
