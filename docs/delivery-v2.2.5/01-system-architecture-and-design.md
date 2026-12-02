# DTS 数据管理平台 v2.2.5 系统总体架构、详细设计与数据库设计

- **对应协议事项**：`PG-089`（项目交付清单架构）、`PG-090`（实施方案技术路线）、`PG-091`（数据管理制度与流程体系衔接）、`PG-093`（需求规格追溯）、`PG-094`（平台设计方案：概要设计/详细设计/数据库设计）、`PG-133`（B/S 架构、Java 开发说明）
- **交付状态**：**代码/文档工程稿已交付**（待随最终 ARM64 交付包补充正式镜像 ID、源码 SHA 及甲方评审签字）

---

## 1. 总体技术架构与模块划分（概要设计）

DTS 数据管理平台采用 **B/S 浏览器/服务器架构**，后端全部核心服务基于 **Java 21 + Spring Boot 3 + Liquibase** 开发（满足 `PG-133`），前端基于 **React 18 + TypeScript + Vite（含 Chrome 95 legacy 构建兼容）** 开发，运行容器以 `linux/arm64`（鲲鹏）为目标架构，镜像版本严格受根目录 `imgversion.conf` 单一权威清单约束。

### 1.1 微服务与组件拓扑（核验自 `docker-compose-app.yml` 与 `imgversion.conf`）

```mermaid
flowchart TB
    Browser["终端浏览器（360极速78+ / 奇安信 / Chrome 95+）"]
    Proxy["dts-proxy (Traefik v3.5.2)"]
    SSO["dts-keycloak (Keycloak 26.3.4 / OIDC / PKI)"]

    AdminUI["dts-admin-webapp (三员管理端)"]
    PlatUI["dts-platform-webapp (门户/治理/BI一体化前端)"]

    Admin["dts-admin (三员/MDM/PKI/六要素审计)"]
    Platform["dts-platform (标准/建模/目录/安全/质量/填报/运维/门户)"]
    Ingestion["dts-ingestion (Addax/文件/JSON/日志/Kafka/实时微批)"]
    Analytics["dts-analytics (BI大屏/自助分析/Word-Excel-PDF报告)"]
    DataSvc["dts-dataservice (OpenAPI网关/JSON-XML-CSV/限流)"]

    PG["dts-pg (PostgreSQL 17.6 运行库与数仓ODS/DWD/DWS/ADS)"]
    Kafka["dts-kafka (Apache Kafka 4.1.2)"]
    Airflow["dts-airflow (2.9.3-om) + dts-dbt (1.10.0)"]
    OM["dts-openmetadata (1.11.5) + dts-elasticsearch (8.11.4)"]
    Trino["dts-trino (451 联邦查询)"]

    Browser --> Proxy
    Proxy --> AdminUI
    Proxy --> PlatUI
    Proxy --> SSO
    Proxy --> Admin
    Proxy --> Platform
    Proxy --> Ingestion
    Proxy --> Analytics
    Proxy --> DataSvc

    Admin --> PG
    Platform --> PG
    Ingestion --> PG
    Ingestion --> Kafka
    Analytics --> PG
    Analytics --> Trino
    DataSvc --> PG
    Platform --> Airflow
    Platform --> OM
    DataSvc -.只读状态/转发.-> Platform
    Platform -.审计/MDM.-> Admin
```

### 1.2 核心代码模块职责清册（核验自 `source/`）

| 模块目录 | 正式镜像配置键（`imgversion.conf`） | 核心职责 |
|---|---|---|
| `source/dts-common` | 库模块 | 通用安全密级枚举 `SecurityLevelCatalog`、IP 解析 `IpAddressUtils`、共享工具类 |
| `source/dts-session-core` | 库模块 | 统一会话与令牌解析核心 |
| `source/dts-admin` | `IMAGE_DTS_ADMIN=dts-admin:1.0.0` | 三员分立权限、Keycloak 集成与密码/暴力破解策略同步、PKI/USBKey 验签、MDM 组织/人员主数据管理与导出、六要素集中审计中心 |
| `source/dts-platform` | `IMAGE_DTS_PLATFORM=dts-platform:1.0.0` | 数据架构与数据标准（含附件审批）、数据填报（S3）、图形化加工与脚本真实执行（S4）、元数据暂存审批与生命周期严格控制（S0/S5）、敏感值扫描/批量脱敏/定时备份计划（S6）、质量规则标准联动与预警（S7）、运维告警规则与资源监控（S10）、门户待办/通知/需求反馈（S11） |
| `source/dts-ingestion` | `IMAGE_DTS_INGESTION=dts-ingestion:1.0.0` | JDBC/HTTP 多源接入、Addax 6.3.0 任务编排、Excel/CSV/JSON/日志离线入湖、Kafka 消费断点恢复、实时微批同步、统一受管 ODS 落库（`DtsOdsTechnicalColumns`） |
| `source/dts-analytics` | `IMAGE_DTS_ANALYTICS=dts-analytics:1.0.0` | 可视化大屏（6 类交互规则与服务端部门行级权限 `ScreenPublishedQueryService`）、自助分析、报表工厂（支持 HTML/Markdown/Excel/PDF/Word `.docx`） |
| `source/dts-dataservice` | `IMAGE_DTS_DATASERVICE=dts-dataservice:1.0.0` | 独立对外开放网关 `/openapi/**`：Token + IP 白名单 + 授权 + 限流 + 密级上限校验；支持 MDM、数据 API（查询/批量/受控写入）、元数据查询、数据字典查询及 JSON/XML/CSV 三格式输出 |
| `source/dts-platform-webapp` | `IMAGE_DTS_PLATFORM_WEBAPP=dts-platform-webapp:1.0.0` | 业务门户、数据治理、BI 驾驶舱与填报统一前端（保留全部 62 个正式菜单，兼容 Chrome 95） |
| `source/dts-admin-webapp` | `IMAGE_DTS_ADMIN_WEBAPP=dts-admin-webapp:1.0.0` | 三员管理端前端（用户/角色/Keycloak 安全策略/审计中心/运维配置） |

---

## 2. State-Pull 状态拉取解耦架构（v2.2.5 核心设计约束）

为避免跨模块写库耦合、分布式事务失控与事件总线运维复杂度，`v2.2.5` 严格贯彻 **大模块解耦、状态拉取通信（State-Pull Decoupling）**：
- **写入隔离**：每个领域模块只维护自身领域表中的状态字段，禁止跨模块直接注入写 Service 或跨表修改其他模块数据。
- **只读联动**：门户工作台待办、站内通知铃铛、质量规则同步、运维告警规则评估，均通过轻量只读状态查询实时聚合源模块最新状态。

| 状态提供方模块 | 核心领域表与状态字段 | 只读消费方与联动场景 |
|---|---|---|
| 数据标准（`S1`） | `data_standard.version`、`data_standard_attachment.approval_status` | `QualityRuleStandardSyncService`（检测标准版本漂移并同步规则）；`WorkbenchService` / `PlatformNotificationQueryService`（待审附件提醒） |
| 数据填报（`S3`） | `fill_task` / `fill_submission.status` | `WorkbenchService`（按本人/本部门拉取待填报/待审核任务）；受管 ODS 汇总入湖 |
| 元数据与生命周期（`S0/S5`） | `catalog_metadata_staging.status`、`catalog_lifecycle_request.status`、`catalog_destruction_proof.result_status` | `CatalogGovernanceWorkbenchService`（准确统计在用/共享/归档/成功销毁数据量）；工作台待办拉取 `PENDING` 审批 |
| 安全、脱敏与备份（`S6`） | `security_sensitive_finding`、`security_masking_run.status`、`security_backup_run.status` | 安全监控大盘；`OpsAlertRuleService`（拉取失败备份任务生成运维告警） |
| 数据质量（`S7`） | `gov_quality_run.status` / `alert_status` | `WorkbenchService`、站内通知铃铛 `NotificationBell`、`OpsAlertRuleService` |
| 报表与大屏（`S9/S11`） | `bi_report_link.published_at` / `status` | `PlatformNotificationQueryService`（向授权受众拉取近 30 天新发布报表通知） |
| 运维监控告警（`S10`） | `ops_alert_event.status`（`OPEN/ACKED/RESOLVED`） | 运维告警中心、工作台待办、站内通知铃铛 |
| 门户需求与外部待办（`S11`） | `workbench_requirement_feedback.status`、`workbench_external_todo.status`、`platform_notification_read` | 工作台首页需求反馈面板、待办中心、站内已读态去重 |

---

## 3. 核心子系统详细设计摘要（核验自 v2.2.5 真实源码）

1. **治理与审批严格门禁（`S0/S1/S5`）**：
   - `GovernanceProperties.java` 默认严格模式（不再放宽审批），`ModelPublicationQualityReconciler.java` 默认启用质量门禁。
   - `CatalogGovernanceWorkbenchService.java` 修复销毁证明状态匹配（`SUCCEEDED`）及共享数据量真实关联统计。
   - `DataStandardAttachmentService.java` 与 `MetadataStagingApprovalService.java` 实现制度标准附件及元数据采集变更的暂存、送审、批准发布与驳回留痕。
2. **多源与实时微批采集引擎（`S2`）**：
   - `FileUploadService.java` + `JsonParseService.java` + `LogParseService.java` 扩展支持 `.json` / `.jsonl` / `.log` / `.txt` 结构识别、错误行定位与受管 ODS 落库（`ManagedOdsTableWriter.java`）。
   - `KafkaSourceConnector.java` + `KafkaIngestionService.java` + `RealtimeIngestionRunner.java` 复用内置 `dts-kafka`（4.1.2）实现消息队列采集与断点可恢复的实时微批同步，状态落盘于 `ingestion_mq_checkpoint` 与 `ingestion_realtime_state`。
3. **自定义数据填报（`S3`）**：
   - `DataFillingService.java` + `DataFillingResource.java` + `DataFillingPage.tsx` 实现自定义表单、按组织/人员下发任务、在线校验提交、汇总对账、EasyExcel 模板导入导出及受管 ODS 落库。
4. **图形化加工与脚本真实执行（`S4`）**：
   - `ModelTransformPipeline.java` + `ModelTransformPipelineSqlRenderer.java` 补齐 12 类图形组件（含 `SORT` 排序与 `SPLIT` 拆分节点）。
   - `ScriptStudioService.java` 移除模拟执行，通过真实 PostgreSQL 执行器与外部脚本进程管理实现超时、取消、退出码及完整日志留痕。
5. **敏感值扫描、批量脱敏与定时增量备份（`S6`）**：
   - `SensitiveScanService.java` 实现规则驱动的数据值抽样扫描与命中确认（样例脱敏落库）；`BatchMaskingJobService.java` 复用 `MaskingFunctions` 执行批量脱敏任务并输出可追溯结果；`SecurityBackupScheduler.java` 联动 `bin/dts-backup` 驱动全量/增量定时备份。
6. **数据标准联动质量与预警（`S7`）**：
   - `QualityRuleStandardSyncService.java` 在数据标准版本变更时自动识别受影响规则并生成同步变更；质量失败自动写入告警状态，经 State-Pull 推送至责任人工作台与通知铃铛。
7. **开放数据服务与 BI 增强（`S8/S9`）**：
   - `dts-dataservice` 新增 `OpenMetadataResource`、`OpenDictResource`、`OpenDataResource.write` 及 `SimpleCsv` / `SimpleXml` 多格式序列化。
   - `dts-analytics` 新增 `ReportWordRenderer.java`（基于 POI-OOXML 生成 `.docx` 报表），大屏设计器与运行态（`ScreenRuntimeContext.tsx`、`InteractionLayer.tsx`、`dataTransformPipeline.ts`）补齐触发器、转换器、定时器、高亮/选中、显隐切换、带参跳页 6 类交互。
8. **运维监控与六要素审计（`S10`）**：
   - `OpsAlertRuleService.java` + `OpsSystemMonitorService.java` 实现性能/资源/任务自定义规则与闭环处置；`AuditEntry.java` + `AuditV2Service.java` + `AuditIngestResource.java` 补齐时间、源 IP、目标 IP、操作、受影响功能与异常原因六要素。

---

## 4. 数据库设计与 Liquibase 迁移清单

平台全部结构变更受 Liquibase 版本化管理，启动时自动校验校验和并幂等执行：

| 服务模块 | 主入口文件 | 当前迁移脚本总数 | v2.2.5 新增核心迁移脚本与表/列 |
|---|---|---|---|
| `dts-platform` | `source/dts-platform/src/main/resources/config/liquibase/master.xml` | 327 | `20261202_01_standard_attachment_approval.xml`（`data_standard_attachment` 审批列）<br>`20261202_02_metadata_staging_approval.xml`（`catalog_metadata_staging`）<br>`20261202_03_workbench_requirement_and_notification.xml`（`workbench_requirement_feedback`、`workbench_external_todo`、`platform_notification_read`）<br>`20261202_04_script_studio_real_exec.xml`（`dev_script_run` 真实执行扩展列）<br>`20261202_05_sensitive_scan_and_masking_job.xml`（`security_sensitive_rule`、`security_sensitive_finding`、`security_masking_job`、`security_masking_run`）<br>`20261202_06_security_backup_schedule.xml`（`security_backup_plan` 调度与增量策略列）<br>`20261202_07_quality_standard_sync_and_alert.xml`（`gov_rule` 标准关联列、`gov_quality_run` 预警状态列）<br>`20261202_08_data_api_write_policy.xml`（`svc_api` 受控写入策略列）<br>`20261202_09_ops_custom_alerts.xml`（`ops_alert_rule`、`ops_alert_event`）<br>`20261202_10_data_filling.xml`（`fill_form`、`fill_task`、`fill_submission`） |
| `dts-ingestion` | `source/dts-ingestion/src/main/resources/config/liquibase/master.xml` | 50 | `20261202_01_mq_and_realtime_state.xml`（`ingestion_mq_checkpoint`、`ingestion_realtime_state`） |
| `dts-analytics` | `source/dts-analytics/src/main/resources/config/liquibase/master.xml` | 57 | 复用既有 `0057_screen_access_extra_dept_codes.xml` 等大屏与权限模型 |
| `dts-dataservice` | `source/dts-dataservice/src/main/resources/config/liquibase/master.xml` | 4 | `20261202_01_app_write_grant.sql`（外部应用受控写入显式授权开关 `allow_write`） |
| `dts-admin` | `source/dts-admin/src/main/resources/config/liquibase/master.xml` | 172 | `20261202_01_audit_entry_protocol_elements.xml`（`audit_entry` 扩展 `target_ip`、`affected_feature`、`error_message` 等协议六要素列） |
| **合计** | 5 个后端核心服务 | **610 份** | 13 份 v2.2.5 增量脚本 |

### 4.1 业务数仓分层规范（ODS → STG → DWD → DWS → ADS）

- **ODS 原始接入层**：全部业务字段按 `text` 无损落库，附加统一技术追踪列（`_dts_task_id`、`_dts_batch_id`、`_dts_ingested_at` / `_dts_import_time`、`_dts_source_system`、`_dts_source_file` 等）。
- **STG 清洗层**：视图物化，按业务主键结合 `_dts_ingested_at DESC, _dts_batch_id DESC` 窗口函数去重保留最新记录（完整保留多部门/多来源跨批次数据），并清除 Excel/不可见占位符与执行安全数值/日期类型转换。
- **DWD 明细事实与维度层**：遵循 `dim-code-design` 规范，枚举维度一律归一化为大写 ASCII `standard_code`，所有事实表强制保留规范部门编码 `resp_dept_code`。
- **DWS 主题汇总层与 ADS 应用层**：按部门与业务周期汇总，**所有比率与均分指标强制保留原始分子与分母列**，确保 BI 驾驶舱在多部门组合授权（`IN ({{deptCodes}})`）下精确重算，杜绝百分比二次平均误差。

---

## 5. 数据治理制度与流程体系衔接（`PG-091`，对应协议 `2.3.1.1-1` 九类制度清单）

本节严格对齐技术协议 `2.3.1.1-1` 规定的九类数据管理制度清单，逐类明确制度边界、责任角色、核心流程与平台落地入口，供甲方评审定稿并汇编为正式受控制度体系文件。

| 序号 | 协议规定制度类别（`2.3.1.1-1`） | 核心责任角色 | 关键流程与门禁控制 | 平台落地页面 / 后端服务 |
|---|---|---|---|---|
| 1 | 数据标准管理制度 | 数据标准管理员 / 审批人 | 标准编制→模板导入/填写→版本变更→附件审批生效→归档停用 | `StandardsPage`、`DataStandardAttachmentService` |
| 2 | 数据模型管理制度 | 数据架构师 / 建模发布员 | 主题域规划→ODS/STG/DWD/DWS/ADS 分层设计→构建检查→质量门禁→发布/回退 | `DataArchitecturePage`、`ModelingWorkbenchPage`、`ModelReleaseCandidateResource` |
| 3 | 元数据管理制度 | 元数据管理员 / 审批人 | 自动/手工采集→暂存差异比对→审批发布/驳回→血缘追踪→标签目录治理 | `MetadataManagementPage`、`MetadataStagingApprovalService` |
| 4 | 主数据管理制度 | 主数据管理员 / 组织人事/采购归口部门 | 权威编码定义→唯一源同步/审批写入→全平台部门与人员映射对账→停用/回退治理 | `dts-mdm`、`MdmGatewayResource`、`MdmChangePullSyncService`、`DeptCodeUnificationService` |
| 5 | 指标数据管理制度 | 指标口径负责人 / 业务分析主管 | 指标分类与业务/技术口径定义→模型绑定→分子分母重算核验→版本审批→驾驶舱发布 | `MetricsPage`、`IndicatorAnalysisPanel`、各域 `metric-registry.json` |
| 6 | 数据质量管理制度 | 质量管理员 / 业务数据责任人 | 标准联动规则生成→周期/事件稽核→责任人精准预警→问题闭环整改与复检恢复 | `RulesPages`、`MonitorPages`、`QualityRuleStandardSyncService` |
| 7 | 数据安全管理制度 | 三员（系统/安全/审计） | 分级分类定密→敏感值抽样扫描→授权范围批量脱敏→口令与防爆破→六要素集中审计 | `data-security.tsx`、`SensitiveScanService`、`BatchMaskingJobService`、`AuditV2Service` |
| 8 | 数据集成与共享管理制度 | 采集运维员 / 数据服务审批人 | 多源离线/实时微批接入→自定义填报与部门隔离→OpenAPI 审批授权/限流/密级/受控写入 | `AccessPlanWizardPage`、`DataFillingPage`、`ApiServicesPage`、`dts-dataservice` |
| 9 | 数据生命周期管理制度 | 数据资产管理员 / 审批人 | 在用→共享→归档→临时销毁（可还原）→永久销毁审批与销毁证明→定时增量备份恢复 | `AssetLifecycleWorkbenchDrawer`、`CatalogGovernanceWorkbenchService`、`SecurityBackupScheduler` |

### 5.1 数据标准管理制度
- **管理范围**：覆盖基础数据标准、参考代码字典及配套制度规范文档（支持 `.doc/.docx/.pdf/.xlsx` 文件头魔数校验与分组检索）。
- **控制流程**：所有制度标准附件的上传、替换、删除必须先进入待审态（`PENDING`），普通用户仅可见当前已生效版本；经授权审批人批准后发布生效，驳回或撤回均完整留痕且不影响生效文件。

### 5.2 数据模型管理制度
- **管理范围**：覆盖数仓五层（ODS→STG→DWD→DWS→ADS）逻辑与物理模型设计、维度标准码规范（`dim-code-design`）及 dbt 工程制品管理。
- **控制流程**：模型变更须通过结构检查、依赖拓扑校验与发布质量门禁（默认开启质量门禁）；批量发布严格区分 `PUBLISHED` 与 `PARTIAL` 部分成功状态并保留待重试项，永久删除必须先完成关联任务与运行记录影响预检。

### 5.3 元数据管理制度
- **管理范围**：覆盖技术元数据、业务元数据、操作元数据、血缘关系及资产标签目录管理。
- **控制流程**：手工或调度触发的元数据采集变更须先写入暂存区（`catalog_metadata_staging`），经比对确认与审批通过后方发布至正式目录，避免未审核差异直接覆盖线上资产目录。

### 5.4 主数据管理制度
- **管理目标与权威源原则**：围绕组织机构（`MDM_ORGANIZATION`）、人员（`MDM_PERSONNEL`）、供应商（`MDM_SUPPLIER`）等核心主数据，确立“单一权威源、统一 ASCII 稳定编码、全平台按需拉取对账”的管理机制，消除跨系统编码漂移与部门口径不一致问题。
- **编码与映射规范**：全平台业务表与权限表统一使用规范组织部门编码 `resp_dept_code` / `dept_code`，严禁以易变中文名称作为主关联键；历史旧 ID 到规范编码的迁移须先执行零写入预演（`dryRun`）、冲突清零与台账留痕，完成后在登录、目录、采集、大屏与共享边界统一执行严格编码校验。
- **全生命周期审批与同步流程**：
  1. **注册与变更**：权威主数据通过一体化平台接口或受控主数据服务（`dts-mdm` / `MdmGatewayResource`）维护，调部门、新增、停用等变更须经归口部门审批后生效。
  2. **分发与消费对账**：管理端与平台通过状态拉取/游标同步机制（`MdmChangePullSyncService`）消费主数据变更，仅在同步成功并完成 Keycloak 用户属性/部门组及本地只读快照更新后推进游标。
  3. **停用与回退保护**：已停用部门或离职人员自动同步禁用且不可在回退操作中误恢复授权；主数据实例文档（≥3 个正式主数据实例，见 [04-user-and-training-manual.md](04-user-and-training-manual.md) §5）随交付版本同步归档并接受甲方评审。

### 5.5 指标数据管理制度
- **管理目标与口径统一原则**：建立覆盖项目管理、采购、财务、质量、设备、专利等业务域的统一指标字典与元模型体系，确保同一指标在数仓汇总层、开放 API 与领导驾驶舱中的定义、统计口径和展示结果严格一致。
- **指标定义与计算规范**：
  1. **标准化要素**：每项指标须明确指标编码、业务名称、归口主题域、业务口径、技术口径（来源模型/字段/筛选条件）、统计周期、计量单位与口径责任人。
  2. **分子分母原始留存**：凡涉及比率、完成率、准时率、合格率、均分等复合派生指标，DWS/ADS 层必须保留原始分子与分母列，禁止对已算百分比做二次平均；多部门组合授权查询（`IN ({{deptCodes}})`）时必须基于原始分子分母实时重算。
- **指标全生命周期治理流程**：
  1. **申请与定义**：由业务部门提出指标需求，在平台指标中心（`MetricsPage`）登记业务口径并绑定规范模型字段与数据标准。
  2. **评审与发布**：经数据治理与归口业务负责人双重确认后发布生效，生成受控版本并同步登记至各域 `metric-registry.json` 与 BI 语义绑定。
  3. **变更与下线**：指标口径调整须执行上下游模型、质量规则及驾驶舱影响评估，保留历史口径版本记录；废止指标进入停用态并通知关联报表责任人。

### 5.6 数据质量管理制度
- **管理范围**：覆盖完整性、唯一性、规范性、一致性、及时性与跨层对账规则。
- **控制流程**：支持由数据标准自动派生与同步质量规则（标准变更时检测版本漂移）；稽核失败写入结构化告警状态，通过 State-Pull 机制精准通知指定责任人并在整改复检通过后自动消警闭环。

### 5.7 数据安全管理制度
- **管理范围**：覆盖分级分类定密、敏感数据识别与脱敏、三员分立权限控制、口令复杂度/防暴力破解策略及六要素集中审计。
- **控制流程**：敏感扫描结果样例脱敏留存；批量脱敏作业严格绑定已授权数据集与目标写入边界；运行与接口审计日志完整记录时间、源 IP、目标 IP、操作、受影响功能与异常原因六要素。

### 5.8 数据集成与共享管理制度
- **管理范围**：覆盖离线文件/数据库接入、消息队列与实时微批采集、自定义数据填报，以及基于 `dts-dataservice` 的开放数据服务共享交换。
- **控制流程**：采集与填报严格遵循部门隔离与任务派发校验（已派发填报任务固化表单规则快照）；外部应用访问 OpenAPI 须通过 Token、IP 白名单、显式授权、QPS 限流与密级上限多重校验，受控写入须开启独立写授权开关。

### 5.9 数据生命周期管理制度
- **管理范围**：覆盖数据资产“在用—共享—归档—临时销毁—永久销毁”全周期状态治理以及数据库全量/增量定时备份恢复。
- **控制流程**：资产归档与销毁须履行正式审批流并留存销毁证明（`catalog_destruction_proof`），临时销毁支持受控还原，永久销毁不可逆并纳入统计台账；定时备份真实调用 `bin/dts-backup` 校验制品与恢复演练结果，失败自动触发运维告警。

---

## 6. 需求追溯与实施方案基线（`PG-090 / PG-093`）

技术协议原文对照 **125 条**、真实基线 GAP **29 条**及逐项跟踪 PG/Jira **144 项**（`PG-001`～`PG-144`）到前端路由、后端源码及验收标准的完整双向追溯矩阵见：
- `worklog/v2.2.5/sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/assets/protocol-gap-task-matrix.csv`
- `worklog/v2.2.5/sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/assets/architecture-and-reuse-baseline.md`
