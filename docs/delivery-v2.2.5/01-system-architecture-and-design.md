# DTS 数据管理平台 v2.2.5 系统总体架构、详细设计与数据库设计

- **对应协议事项**：`2.4.1-6`（`T086` / `PG-094`，平台设计方案：概要设计/详细设计/数据库设计）；同时衔接 `PG-089`（项目交付清单架构）、`PG-090`（实施方案技术路线）、`PG-091`（数据管理制度与流程体系衔接）、`PG-093`（需求规格追溯）、`PG-133`（B/S 架构、Java 开发说明）
- **源码与基线版本**：`v2.2.5 @ b226dfb35`（仓库分支 `v2.2.5`，覆盖 Wave R2-0～R2-2、Round 3 与 Batch R4-1 / R5-1 全部代码与模型收口）
- **编制与刷新日期**：2026-12-03

> **四阶段诚实交付边界声明**
> - **阶段 1（源码、静态检查、本机单元/集成/契约测试）**：截至 `v2.2.5 @ b226dfb35`，本文所述全部微服务、架构边界、数据库 Liquibase 变更脚本（623 份）、F6 `dts-mdm` 服务与 `docker-compose.ha.yml` 无状态高可用配置均已在仓库落地并完成阶段 1 验证（含 `./bin/dts-ha-check.sh --config-only` 全项通过）。
> - **阶段 2（远程鲲鹏 `116.204.25.38` ARM64 正式构建与出包）**：**未执行 / PENDING**（待构建机恢复连通后按 `imgversion.conf` 正式构建并刷新最终镜像 ID、源码 SHA 与包校验和）。
> - **阶段 3（纯部署目录 `116.204.25.38:/data/dts-stack` 容器部署）**：**未执行 / PENDING**（须待阶段 2 正式出包并经用户确认后执行升级部署）。
> - **阶段 4（真实页面验收、多节点实机演练、外部系统联调、文档评审与甲方签字）**：**未执行 / PENDING**。

---

## 1. 总体技术架构与模块划分（概要设计）

DTS 数据管理平台采用 **B/S 浏览器/服务器架构**，后端全部核心与可选服务基于 **Java 21 + Spring Boot 3 + Liquibase** 开发（满足 `2.3.3.2-4` / `PG-133`），前端基于 **React 18 + TypeScript + Vite（含 Chrome 95/ES2019 legacy 构建兼容，无外网 CDN 依赖）** 开发，目标运行架构为 `linux/arm64`（鲲鹏），容器镜像名称与标签严格受仓库根目录 `imgversion.conf` 单一权威清单约束。

### 1.1 微服务与组件拓扑（核验自 `docker-compose-app.yml`、`docker-compose.ha.yml` 与 `imgversion.conf`）

```mermaid
flowchart TB
    Browser["终端浏览器（360极速78+ / 奇安信 / Chrome 95+）"]
    Proxy["dts-proxy (Traefik v3.5.2 负载均衡 + 主动健康检查)"]
    SSO["dts-keycloak (Keycloak 26.3.4 / OIDC / SAML2 / PKI)"]

    AdminUI["dts-admin-webapp (三员管理端，HA replicas>=2)"]
    PlatUI["dts-platform-webapp (门户/治理/BI一体化前端，HA replicas>=2)"]

    Admin["dts-admin (三员/MDM网关/PKI/六要素审计)"]
    Platform["dts-platform (规划/标准/建模/目录/安全/质量/填报/运维/门户，HA replicas>=2)"]
    Ingestion["dts-ingestion (Addax/文件/JSONB/日志/Kafka+SSL/实时微批)"]
    Analytics["dts-analytics (BI大屏/自助分析/Word-Excel-PDF报告，HA replicas>=2)"]
    DataSvc["dts-dataservice (独立OpenAPI网关/JSON-XML-CSV/限流，HA replicas>=2)"]
    Mdm["dts-mdm [可选F6独立模块] (权威组织/人员主数据，端口8089)"]

    PG["dts-pg (PostgreSQL 17.6 运行库/数仓ODS-DWD-DWS-ADS + 独立dts_mdm库)"]
    Kafka["dts-kafka (Apache Kafka 4.1.2)"]
    Airflow["dts-airflow (2.9.3-om) + dts-dbt (1.10.0) + dts-addax (6.3.0)"]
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
    Mdm --> PG
    Platform --> Airflow
    Platform --> OM
    Analytics -.State-Pull /v1/asset-permission/policy.-> Platform
    DataSvc -.State-Pull /internal/data-api+metadata+dict.-> Platform
    DataSvc -.State-Pull /internal/open-mdm/v1.-> Admin
    DataSvc -.可选F6切换 State-Pull.-> Mdm
    Admin -.可选F6变更拉取/权威写.-> Mdm
    Platform -.审计/MDM.-> Admin
```

### 1.2 核心与可选代码模块职责清册（核验自 `source/`、`builds/` 与 `imgversion.conf`）

| 模块目录 | 正式镜像配置键（`imgversion.conf`） | HA 叠加扩展（`docker-compose.ha.yml`） | 核心职责 |
|---|---|---|---|
| `source/dts-common` | 库模块 | — | 通用安全密级枚举 `SecurityLevelCatalog`、客户端真实 IP 解析 `IpAddressUtils`、共享审计/安全工具类 |
| `source/dts-session-core` | 库模块 | — | 统一会话与令牌解析核心 |
| `source/dts-admin` | `IMAGE_DTS_ADMIN=dts-admin:1.0.0` | 单实例（固定回调/管理边界） | 三员分立权限、Keycloak 数值正则与防爆破全项校验（fail-closed）、PKI/USBKey 验签、MDM 接收网关与导出、全平台部门编码统一（F5）、协议六要素集中审计中心、`portal_menu` 幂等升级 |
| `source/dts-platform` | `IMAGE_DTS_PLATFORM=dts-platform:1.0.0` | **无状态 `replicas >= 2`**（`/management/health`） | 多层级主题域（`20261202_18`）、数据标准 Excel 导入与附件并发审批、自定义数据填报（`20261202_10/11`）、图形化 13 组件加工与沙箱脚本/轻编排、跨库接入引导围栏、自定义元模型（`20261202_14`）与非结构化资产库（`20261202_19`）、严格生命周期/销毁、统一行列脱敏策略评估器、敏感值扫描/批量脱敏/JDBC+PG17 定时增量备份恢复、质量标准联动/规则清洗/恢复消警/非维护者责任人闭环、自定义指标扩展属性（`20261202_17`）、图片素材库（`20261202_15`）、运维自定义告警、门户待办/需求反馈/通知 |
| `source/dts-ingestion` | `IMAGE_DTS_INGESTION=dts-ingestion:1.0.0` | 单实例（后台微批/调度引擎） | 21 类连接器与多源同步策略矩阵、Addax 6.3.0 多驱动自动挂载、Excel/CSV/JSON/Log 直落受管 ODS 与原生 `JSONB` 推断、API/Kafka 业务主键 Upsert 与 SSL/TLS、断点可恢复实时微批（PK 有界回看 + 无主键 PG 分页排空）、Kingbase/openGauss/DM8/Oracle/MySQL/SQL Server 水位方言 |
| `source/dts-analytics` | `IMAGE_DTS_ANALYTICS=dts-analytics:1.0.0` | **无状态 `replicas >= 2`**（`/api/health`） | 可视化大屏（6 类交互、服务端 `deptCodes` 过滤、多页模板 `0059` 完整持久化）、自助分析与报表工厂（HTML/Markdown/Excel/Word `.docx`/PDF `ReportPdfRenderer`）、无缓存 State-Pull `/api/internal/v1/asset-permission/policy` 全链路行列脱敏、`SqlDialectHelper` 多库分页方言 |
| `source/dts-dataservice` | `IMAGE_DTS_DATASERVICE=dts-dataservice:1.0.0` | **无状态 `replicas >= 2`**（`/management/health`） | 独立对外开放网关 `/openapi/**`：Token + IP 白名单 + Grant + 限流 + `maxLevel` 校验；支持 MDM 本地快照、数据查询/批量/双开关行级受控写入、元数据（UUID/上限 200）、数据字典（`includeDisabled`）及 JSON/XML/CSV 三格式输出 |
| `source/dts-platform-webapp` | `IMAGE_DTS_PLATFORM_WEBAPP=dts-platform-webapp:1.0.0` | **无状态 `replicas >= 2`**（`/index.html`） | 门户、治理、建模、填报、BI 驾驶舱统一前端（内置 36 套离线 GeoJSON 地图 3.4 MB、`ScaleAdapter` 多端缩放、24 项在线帮助主题、兼容 Chrome 95） |
| `source/dts-admin-webapp` | `IMAGE_DTS_ADMIN_WEBAPP=dts-admin-webapp:1.0.0` | **无状态 `replicas >= 2`**（`/index.html`） | 三员分立管理端前端（用户/角色/Keycloak 安全基线核验/六要素审计中心/运维配置） |
| `source/dts-mdm`（F6 独立模块） | `IMAGE_DTS_MDM=dts-mdm:1.0.0`（与其他应用镜像同样声明在 `imgversion.conf`，由 `builds/dts-build.sh` 构建，服务段在 `docker-compose-app.yml`） | 独立单实例（端口 `8089`，独占 `dts_mdm` 库） | 独立权威组织/人员主数据服务（`builds/dts-mdm/Dockerfile` 与 `Dockerfile.offline`），提供 `mdm_change_log` + `xid8` 并发安全增量变更流与 `bin/dts-mdm-migrate.sh` 影子迁移对账切换 |

---

## 2. State-Pull 状态拉取解耦架构（v2.2.5 核心架构边界）

为彻底消除跨微服务写库耦合、分布式事务失控与事件总线运维复杂度，`v2.2.5` 全栈严格贯彻 **大模块解耦、状态拉取通信（State-Pull Decoupling）**：
- **写入隔离**：每个领域模块仅负责自身领域表与专用数据库的状态变更，严禁跨服务直接操作他方数据库表或强耦合注入写 Service。
- **只读拉取与 Fail-Closed**：权限与脱敏策略、跨库建模引导、质量规则清洗、门户待办与通知、开放网关与主数据同步，均通过受 `X-DTS-Service` / `X-DTS-Service-Token` 鉴权的无状态只读接口按需拉取源模块权威状态，异常时优先安全拒绝（fail-closed）而非绕过。

| 状态提供方模块 | 权威领域表 / 契约接口 | 只读消费方与 State-Pull 解耦机制 |
|---|---|---|
| 统一数据安全策略（`GAP-38`） | `catalog_row_filter_rule`、`catalog_masking_rule`、`DatasetRowColumnPolicyEvaluator`；接口 `POST /api/internal/v1/asset-permission/policy` | `dts-analytics`（`PlatformPermissionClient.sourceReadPolicy` 每次读查询无缓存拉取 `predicates`/`maskedColumns`/`maskingStrategies`/`bypassed`，403/422 严格拦截）；`dts-platform` 预览/SQL 工作台/导出/DataAPI 同源调用单一评估器 |
| 数据标准与元模型（`S1/S5`） | `data_standard.version`、`data_standard_attachment.approval_status`、`catalog_metamodel_*`、`catalog_unstructured_asset`、`modeling_subject_domain` | `QualityRuleStandardSyncService`（检测标准版本漂移并同步质量规则）；`WorkbenchService` / `PlatformNotificationQueryService`（待审附件提醒）；资产目录按需装配自定义属性/关系 |
| 模型目标库围栏（`GAP-32`） | `DbtConfigService` 目标库配置 + `ModelExecutionTargetSourceFence` | 建模工作台检测跨源表引用时不耦合 `dts-ingestion` 写接口，直接返回 `MODEL_SOURCE_OUTSIDE_EXECUTION_TARGET` 与结构化 `SuggestedIngestionAction`（`recommendedRoute=/foundation/data-sources/access?prefillSourceId=...&prefillTable=...`），由前端 `SuggestedIngestionActionButton` 引导先入湖再融合 |
| 图形加工轻编排（`GAP-12`） | `dev_script` / `dev_script_version`、`ingestion_task` | `ModelTransformPipelineOrchestrationService` 仅按 `scriptId`/`versionNo` 与 `ingestionTaskId` 引用并编排 `QUERY`/`SCRIPT`/`BULK_LOAD` 多阶段执行，不反向侵入开发/采集模块表结构 |
| 数据填报（`S3/GAP-11`） | `fill_form`、`fill_task`（固化 `fields_snapshot_json`/`target_table_snapshot`）、`fill_submission.status` | `WorkbenchService`（按当前用户与 `dept_code` 拉取本人/本部门待填报与待审核任务）；审核通过后写入受管 ODS |
| 元数据与生命周期（`S0/S5`） | `catalog_metadata_staging.status`、`catalog_lifecycle_request.status`、`catalog_destruction_proof.result_status` | `CatalogGovernanceWorkbenchService`（按真实关联对象统计在用/共享/归档/成功销毁数据量）；工作台待办拉取 `PENDING` 审批 |
| 安全、脱敏与备份（`S6`） | `security_sensitive_finding`、`security_masking_run.status`、`security_backup_run.status` | 安全监控大盘；`OpsAlertRuleService`（拉取失败备份任务按规则 ID 生成运维告警） |
| 数据质量与清洗（`S7/GAP-33/40`） | `gov_quality_run.status` / `alert_status` / `alert_recovered_at`、`gov_issue_ticket.assigned_to`、`gov_cleansing_function` | `QualityRuleCleansingService`（State-Pull 规则违规信息匹配清洗模型并受控执行）；`PlatformNotificationQueryService`（按 `alert_recovered_at` 无限窗口收敛消警并同步转派被指派人）；`WorkbenchService` 与 `OpsAlertRuleService` |
| 报表与大屏（`S9/S11/GAP-02`） | `bi_report_link.published_at` / `publish_seq`、`analytics_screen_template`、`infra_screen_image_asset` | `PlatformNotificationQueryService`（依据 `published_at` 与单调 `publish_seq` 精确向授权受众拉取 30 天内新发布/重发报表通知） |
| 开放数据网关（`S8/GAP-19`） | `dts-platform` `/api/internal/data-api/v1/**`、`/api/internal/metadata/v1/**`、`/api/internal/dict/v1/**` | `dts-dataservice`（`PlatformDataApiClient` 纯 HTTP 转发并透传 `X-DTS-App-Code` / `X-DTS-App-Max-Level`；`dts-platform` 不可用时不影响 `dts-dataservice` 本地 MDM 快照服务） |
| 权威主数据模块（`F6/GAP-07`） | `dts-admin` `/api/internal/open-mdm/v1/{depts,users}` 或可选 `dts-mdm` `/api/internal/open-mdm/v1/{depts,users,changes}` | `dts-dataservice` 通过 `DTS_MDM_BASE_URL` 实现影子运行→对账→零停机 State-Pull 切换（刻意不声明 `depends_on: dts-mdm`）；`dts-admin` `MdmChangePullSyncService` 基于 `xid8` 增量游标拉取同步 Keycloak |
| 运维监控与门户（`S10/S11`） | `ops_alert_event.status`、`workbench_requirement_feedback.status`、`workbench_external_todo.status`、`platform_notification_read` | 运维告警中心、工作台待办/需求反馈面板、站内通知铃铛 `NotificationBell` 已读去重 |

---

## 3. 核心子系统详细设计（核验自 `v2.2.5 @ b226dfb35` 真实源码）

### 3.1 统一行列权限与脱敏评估引擎（`GAP-38`）
- **核心类**：`source/dts-platform/.../service/security/DatasetRowColumnPolicyEvaluator.java`、`AssetPermissionV1InternalResource.java`、`AssetPermissionInternalResource.java`；消费侧 `source/dts-analytics/.../service/PlatformPermissionClient.java`、`QueryExecutionFacade.java`、`AnalysisPolicyPlanner.java`。
- **设计要点**：
  1. 将原分散在目录预览、即席 SQL 工作台、BI 查询、报表导出、数据 API 查询与受控写入 6 条通道的权限逻辑统一收口到无状态 `DatasetRowColumnPolicyEvaluator.evaluate(...)`，一次性计算 `PolicySnapshot(rowPredicates, maskedColumns, maskingStrategies, bypassed)`；
  2. 组合 `data_level` 密级谓词（`DataLevelSqlHelper`）、部门范围谓词、`CatalogRowFilterRule` 行过滤规则及 `CatalogMaskingRule` 列脱敏策略，并严格界定院领导/超管特权旁路语义（`isPrivilegedBypass`）；
  3. `dts-analytics` 对全部数据集读查询均无缓存实时调用 `POST /api/internal/v1/asset-permission/policy`（鉴权拒绝返回 HTTP `403`，数据集未解析返回 HTTP `422` fail-closed），并在执行层强制应用返回的 `predicates` 与按列精细化 `maskingStrategies`，同时全量写入 `AssetPermissionAuditService` 策略注入审计。

### 3.2 规划、元模型、非结构化资产与严控治理门禁（`GAP-08/13/14/30/34/35/36/37`）
- **多层级主题域规划（`GAP-30`）**：`SubjectDomainApplicationService` + `SubjectDomainContract` + `20261202_18_subject_domain_hierarchy.xml` 为 `modeling_subject_domain` 扩展 `parent_id` 与 `node_type`（支持业务域/业务对象/分析主题多层级树），实现防环校验与前端 `PlanningPage.tsx`/`PlanningEditors.tsx` 树形维护。
- **自定义元模型体系（`GAP-13`）**：`CatalogMetamodelService` + `CatalogMetamodelResource` + `20261202_14_catalog_metamodel_registry.xml` 落地 5 张元模型核心表（`catalog_metamodel_type`、`catalog_metamodel_attribute`、`catalog_metamodel_relation`、`catalog_asset_custom_attr_value`、`catalog_asset_relation_instance`），支持用户自定义元模型类型、扩展属性、自定义关系及基于自定义关系的影响分析。
- **非结构化资产库（`GAP-34B`）**：`UnstructuredAssetService` + `UnstructuredAssetResource`（`/api/catalog/unstructured-assets`）+ `20261202_19_unstructured_file_asset.xml`（`catalog_unstructured_asset`）+ `UnstructuredAssetPanel.tsx`，提供文档/多媒体等非结构化业务文件的元数据登记、SHA-256 完整性校验、密级/部门权限访问控制及安全上传下载。
- **标准附件并发审批与原生 Excel 标准导入（`GAP-08/35`）**：`DataStandardAttachmentService` 校验 OLE2 `.doc`/OOXML `.docx`/PDF 魔数，通过 `20261202_12_standard_attachment_replace_unique.xml` 部分唯一索引与悲观锁消除同一原件并发替换产生双现行附件隐患；`ModelingResource`（`/api/modeling/standards/import`）与 `MetadataStandardResource`（`/api/modeling/metadata-standards/import`）+ `MetadataStandardImportModal.tsx` 支持原生 `.xlsx`/`.xls`/`.csv` 标准批量导入。
- **大数据量资产目录与严格生命周期/销毁（`GAP-14/36/37`）**：`CatalogUnifiedAssetDirectoryService` 改为 SQL 下推分页突破 5,000 条限制；`GovernanceProperties` 默认严格审批，手工登记消耗创建审批单，数据维护者执行分级校验，归档同步收回权限并写入真实 `data_volume`；`CatalogLifecycleControlService` 防止重复临时销毁覆盖首次可恢复快照，销毁证明严格匹配 `SUCCEEDED` 计入统计。

### 3.3 质量规则联动、规则清洗与非维护者闭环处理（`GAP-17/18/33/39/40`）
- **标准联动与无截断违规计数（`GAP-17/39`）**：`QualityRuleStandardSyncService` 监听数据标准版本漂移并自动同步关联规则，已剥离标准质量 SQL 硬编码 `LIMIT 1000` 上限，确保大批量违规总数与合格率在结果与报告中精确一致。
- **规则匹配清洗引擎（`GAP-33`）**：`QualityRuleCleansingService` + `GovernanceResource`（`/api/governance/quality/cleansing/{functions|preview|execute}`）+ `QualityCleansingModal` 基于 State-Pull 将质量违规规则自动匹配至受管 `ods_*` 表与 `gov_cleansing_function`，强制过滤危险 SQL 关键字并保护系统技术列，先提供最多 50 行只读采样预览，再在受控事务内把 `ods_*` 复制重建为加工层表 `dwd_<名>_cleansed` 并在副本上执行清洗，贴源表保持原样，全部变更写入 `gov_data_edit_log`。
- **无限窗口消警与非维护者责任人闭环（`GAP-18/40`）**：`20261202_16_quality_alert_recovered_at.xml` 在 `gov_quality_run` 增加 `alert_recovered_at` 持久化恢复时间戳，支持无时间窗口截断的精准消警与转派通知收敛；质量失败自动建单绑定 `assignedTo` 为规则责任人，`GovernanceResource` 对 `/api/governance/issues/{id}`、`/{id}/actions`、`/{id}/close` 放宽至 `@PreAuthorize("isAuthenticated()")` 并在服务层校验“治理维护者或当前被指派人”，彻底打通普通业务责任人整改回填闭环。

### 3.4 图形化加工编排、沙箱脚本与跨库融合围栏（`GAP-12/32`）
- **13 类图形加工组件与多目标轻编排（`GAP-12`）**：`ModelTransformPipeline` 与 `ModelTransformPipelineSqlRenderer` 完整支持输入、输出、查询、转换、去重、合并、拆分（`SPLIT` 多分支输出）、过滤、连接、统计、排序（`SORT`）、批量加载与脚本操作；新增 **`ModelTransformPipelineOrchestrationService`**（`/api/modeling/model-specs/{id}/implementation/pipeline/orchestrate/{compile|execute}`）对多目标分支及 `QUERY` / `SCRIPT` / `BULK_LOAD` 阶段执行 DAG 拓扑编排（上游失败自动跳过下游 `SKIPPED`）。
- **编排结果与装载（`GAP-12`）**。SQL 阶段按实际资产权限返回 `PREVIEWED`。批量加载在已准入接入任务的配置版本、唯一目标表和同步策略一致时提交全量或增量执行，返回 `DISPATCHED` 和执行编号。等待上游结果的阶段标为 `BLOCKED`。多目标写入和等待异步结果后自动续跑仍需实现。
- **沙箱脚本（`GAP-12`）**。SQL 脚本经受控查询入口执行。Python 与 Shell 默认由 `AirflowScriptExecutionRunner` 提交到 Airflow 的 `dts_script_sandbox` DAG（任务体在 `services/dts-airflow/extra/dts_runtime/script_sandbox.py`）。平台容器不持有容器运行时。Airflow 调度器用已挂载的 Docker 套接字，以受管 `dts-dbt` 镜像（`DBT_IMAGE`）启动一次性容器：无网络、只读根目录、丢弃全部 capability、`no-new-privileges`、内存/进程/CPU 限制、`65534` 用户。退出码、超时标志与截断后的标准输出/错误经 XCom 回传。执行记录保存运行编号、隔离模式 `AIRFLOW_CONTAINER_SANDBOX`、退出码与日志。Airflow 未启用或 DAG 未加载时返回 `ENGINE_UNAVAILABLE`。`dts.development.script.isolation-mode=CONTAINER` 时改用平台本地容器运行时（`container-runtime` + `sandbox-image`）。
- **跨库建模目标围栏（`GAP-32`）**：`ModelExecutionTargetSourceFence` 在模型编译、预览与物化前校验表来源是否位于当前 dbt 执行目标库；对跨库引用直接抛出 `MODEL_SOURCE_OUTSIDE_EXECUTION_TARGET` 并附带纯 State-Pull 结构化指引 `SuggestedIngestionAction`，前端 `SuggestedIngestionActionButton.tsx` 支持一键跳转 `/foundation/data-sources/access?prefillSourceId=...&prefillTable=...` 预填向导完成多库入湖融合。

### 3.5 指标扩展属性、离线地图、多页模板素材库、多端缩放与 PDF/Word 报表（`GAP-20/21/41/42/43/44`）
- **自定义指标扩展属性（`GAP-41`）**：`20261202_17_indicator_custom_attributes.xml` 为 `gov_indicator_definition` 增加 `custom_attributes` JSONB 列，支持业务按需自定义扩展指标属性并在指标中心（`MetricsPage.tsx`）维护与展示。
- **全格式报表引擎（`GAP-21`）**：`dts-analytics` 在 `ReportWordRenderer`（POI-OOXML `.docx`）与 `QueryExportService`（`.xlsx`/`.csv`/`.json`）基础上新增 **`ReportPdfRenderer`**（Apache PDFBox + CJK TrueType 中文字体自动发现与嵌入，含页眉密级/水印条、多页自适应折行表格与斑马纹），全面打通自建卡片（`POST /api/card/{cardId}/query/pdf`）、报表工厂（`GET /api/report-factory/runs/{id}/export`）与大屏服务端 PDF 导出。
- **多页模板完整复制与图片素材库（`GAP-43`）**：`dts-analytics` `0059_screen_template_multipage_spec.xml` 为 `analytics_screen_template` 补齐 `pages_json`、`carousel_json`、`v2_spec_json` 三列，确保从多页大屏保存模板及一键复制生成新屏完整保留多页切页与轮播配置；`dts-platform` `20261202_15_screen_image_asset.xml` 新增 `infra_screen_image_asset` 表，配 `ScreenImageResource`（`/api/infra/screen-images`）与 `ScreenImageLibraryModal.tsx` 提供设计者素材上传、分类、维护与复用。
- **全离线 36 套 GeoJSON 地图（`GAP-42`）**：在 `source/dts-platform-webapp/public/assets/geojson/` 内置 36 份中国、世界及全国省级行政区划离线 GeoJSON 资产（总计 3.4 MB），彻底消除离线涉密环境地图外网加载失败退化为列表的缺陷。
- **多终端自适应缩放（`GAP-44`）**：`ScaleAdapter.tsx` + `PreviewScaleControl.tsx` 在 `ScreenPreviewPage.tsx` 与 `PublicScreenPage.tsx` 实现完全一致的 `fit`（默认等比缩放）/ `fill`（铺满）/ `stretch`（拉伸）三种模式切换与 URL 参数覆盖（`?scaleMode=`），覆盖 PC、大屏、超宽屏及电视终端展示需求。

### 3.6 自定义填报与双引擎定时全量/增量备份恢复（`GAP-11/15/16`）
- **自定义数据填报（`GAP-11`）**：`DataFillingService` + `20261202_10_data_filling.xml` + `20261202_11_fill_task_snapshot.xml` 实现自定义表单、字段类型校验（含 `DATE`/`BOOLEAN`）、下发任务固化表单版本与目标表快照（防下发后规则漂移）、校验失败禁覆写草稿、Excel/CSV 模板导入错行定位、汇总对账与受管 ODS 入库；`dts-admin` 通过 `20261202_03_portal_menu_data_filling_upgrade.xml` 与 `20261202_04_portal_menu_data_filling_compat.xml` 保障存量数据库升级幂等挂载填报菜单与权限可见性。
- **双引擎备份与隔离恢复（`GAP-16`）**：
  - **应用内轻量引擎（`JdbcBackupSnapshotExecutor`）**：当容器镜像不含 `pg_dump` 时自动产出 GZIP 压缩 JSON 快照（`dts-jdbc-snapshot-v1`，`.json.gz`），支持基于 `last_modified_date`/`updated_at` 的增量抓取（无时间列表自动降级全量并跟踪删行）、SHA-256 校验与**独立隔离 Schema 真实还原演练**（`POST /api/security/backup/runs/{id}/restore`）；
  - **系统级运维引擎（`bin/dts-backup`）**：基于 PostgreSQL 17.6 `pg_basebackup --incremental`、`summarize_wal`、`pg_verifybackup`、`pg_combinebackup` 实现定时全量+物理增量备份，并新增 `app-data.tar.gz` 打包应用运行数据文件及 `--restore` 隔离恢复模式。
- **敏感扫描与批量脱敏（`GAP-15`）**：`SensitiveScanService` 改用数据集绑定真实源库采样并显式上报失败状态；`BatchMaskingJobService` 强制校验脱敏目标表写权限并精确统计本次实写行数。

### 3.7 多源采集直落 ODS、原生 JSONB、Upsert/SSL 与多库方言（`GAP-09/10/24/31/34`）
- **JSON/日志直落与原生 `JSONB`（`GAP-09/34`）**：`FileUploadService` + `JsonParseService` + `LogParseService` 支持 `.json`/`.jsonl`/`.log`/`.txt` 直接解析与受管 ODS 落库；`JsonParseService` 将合法嵌套 JSON 对象/数组列自动推断为 `JSONB` 类型并以原生 `JSONB` 列写入数仓。
- **API/Kafka 业务主键 Upsert 与 SSL/TLS（`GAP-10/31`）**：`ApiRawLandingService`（支持 `_dts_raw_record JSONB` 原生存储、分页全量快照及基于 `_dts_business_key` 的 `ON CONFLICT` Upsert）与 `KafkaIngestionService`（新增业务主键 Upsert、完整 SSL/TLS 双向认证 `ssl.truststore.location`/`ssl.keystore.location`/`ssl.endpoint.identification.algorithm` 配置与分区消费断点 `ingestion_mq_checkpoint`）；`RealtimeIngestionRunner` 实现 PK 模式有界回看 + Upsert 防同水位迟到漏采，以及无主键超 10,000 行 PG 分页排空。
- **多库方言与企业级连接器（`GAP-24/04`）**：`ConnectorRegistryService` 内置 PostgreSQL、MySQL、Oracle、SQL Server、DM8 达梦、人大金仓 Kingbase、openGauss、ClickHouse、GBase、Hive/Inceptor 及 `erp_yonbip_opm`、`plm_http`、`qmis_http` 等 21 类连接器；`IncrementalWatermarkSql`、`AirflowDagService`（自动将驱动 JAR 只读挂载至对应 Addax reader/writer 插件目录）与 `dts-analytics` `SqlDialectHelper` 完成全链路多库方言适配。

### 3.8 F6 独立主数据模块、HA 高可用叠加层、运维告警与安全基线（`GAP-07/22/23/26/27`）
- **F6 `dts-mdm` 模块**：独立微服务 `source/dts-mdm/`，与其他后端服务同样纳入父 pom、`builds/dts-build.sh`（`builds/dts-mdm/Dockerfile` 在线、`Dockerfile.offline` 离线）与 `docker-compose-app.yml` / `docker-compose.legacy.yml`，迁移对账工具 `bin/dts-mdm-migrate.sh`（`import --dry-run` / `import` / `reconcile` / `rollback`）。独占 `dts_mdm` 库、基于 `xid8` 事务提交序保证并发增量拉取不漏数。
- **无状态多实例 HA 与负载均衡叠加层（`GAP-26/27`）**：`docker-compose.ha.yml` 面向 4 个无状态核心服务（`dts-dataservice`、`dts-analytics`、`dts-platform-webapp`、`dts-admin-webapp`）声明 `replicas: ${DTS_HA_REPLICAS:-2}` 与 Traefik 主动健康检查（10s/3s），配 `./bin/dts-ha-check.sh --config-only`（阶段 1 已通过）与 `--live`（待多机硬件验证）（`dts-platform` 按 R3-08 决策 A 保持单实例：约 28 个定时任务类无跨实例锁，多副本会重复执行备份、质检、告警评估与目录同步）。
- **运维告警、六要素审计与 Keycloak 安全基线（`GAP-22/23`）**：`OpsAlertRuleService` 按规则 ID 与窗口精确评估恢复，修正内部健康探测与认证；三处审计过滤器堵住未知路由/405/异常绕过缺口，`audit_entry` 完整保留协议六要素；`KeycloakAdminRestClient` 对口令长度、历史次数、字符集与防爆破锁定阈值执行数值正则全项校验（读回为空一律 fail-closed 判不合规）。

---

## 4. 数据库设计与 Liquibase 迁移清单（核验自 `v2.2.5 @ b226dfb35`）

平台全部数据库结构变更均受 Liquibase 版本化管理，启动时自动执行校验和核对与 PostgreSQL 咨询锁协调（兼容 HA 多实例并发启动）。截至 `v2.2.5 @ b226dfb35`，5 个核心服务共包含 **621 份**、含可选 `dts-mdm` 共计 **623 份** Liquibase 正式迁移脚本（含 **29 份** v2.2.5 增量变更脚本）：

| 服务模块 | 主入口文件 | `master.xml` 正式脚本数 | v2.2.5 新增核心迁移脚本与表/列明细 |
|---|---|---|---|
| `dts-platform` | `source/dts-platform/src/main/resources/config/liquibase/master.xml` | **336** | `20261202_01_standard_attachment_approval.xml`（`data_standard_attachment` 审批列）<br>`20261202_02_metadata_staging_approval.xml`（`catalog_metadata_staging`）<br>`20261202_03_workbench_requirement_and_notification.xml`（`workbench_requirement_feedback`、`workbench_external_todo`、`platform_notification_read`）<br>`20261202_04_script_studio_real_exec.xml`（`dev_script_run` 沙箱与真实执行扩展列）<br>`20261202_05_sensitive_scan_and_masking_job.xml`（`security_sensitive_rule`、`security_sensitive_finding`、`security_masking_job`、`security_masking_run`）<br>`20261202_06_security_backup_schedule.xml`（`security_backup_plan` 调度与增量策略列）<br>`20261202_07_quality_standard_sync_and_alert.xml`（`gov_rule` 标准关联列、`gov_quality_run` 预警列）<br>`20261202_08_data_api_write_policy.xml`（`svc_api` 受控写入开关与可写列白名单）<br>`20261202_09_ops_custom_alerts.xml`（`ops_alert_rule`、`ops_alert_event`）<br>`20261202_10_data_filling.xml`（`fill_form`、`fill_task`、`fill_submission`）<br>`20261202_11_fill_task_snapshot.xml`（`fill_form.version`、`fill_task` 规则与目标表快照列）<br>`20261202_12_standard_attachment_replace_unique.xml`（`data_standard_attachment` 防并发替换部分唯一索引）<br>`20261202_13_bi_report_link_publish_seq.xml`（`bi_report_link.published_at`、`publish_seq`）<br>`20261202_14_catalog_metamodel_registry.xml`（`catalog_metamodel_type`/`attribute`/`relation`、`catalog_asset_custom_attr_value`/`relation_instance`）<br>`20261202_15_screen_image_asset.xml`（`infra_screen_image_asset` 图片素材库）<br>`20261202_16_quality_alert_recovered_at.xml`（`gov_quality_run.alert_recovered_at`）<br>`20261202_17_indicator_custom_attributes.xml`（`gov_indicator_definition.custom_attributes` JSONB）<br>`20261202_18_subject_domain_hierarchy.xml`（`modeling_subject_domain.parent_id`、`node_type`）<br>`20261202_19_unstructured_file_asset.xml`（`catalog_unstructured_asset` 非结构化资产库） |
| `dts-ingestion` | `source/dts-ingestion/src/main/resources/config/liquibase/master.xml` | **50** | `20261202_01_mq_and_realtime_state.xml`（`ingestion_mq_checkpoint`、`ingestion_realtime_state`） |
| `dts-analytics` | `source/dts-analytics/src/main/resources/config/liquibase/master.xml` | **59** | `0058_screen_dept_binding_migration.xml`（`analytics_screen_dept_migration_record` 大屏部门权限迁移回滚台账）<br>`0059_screen_template_multipage_spec.xml`（`analytics_screen_template` 多页模板列 `pages_json`、`carousel_json`、`v2_spec_json`） |
| `dts-dataservice` | `source/dts-dataservice/src/main/resources/config/liquibase/master.xml` | **4** | `20261202_01_app_write_grant.sql`（`ds_app_api_grant.allow_write` 外部应用受控写入显式授权开关） |
| `dts-admin` | `source/dts-admin/src/main/resources/config/liquibase/master.xml` | **172** | `20261202_01_audit_entry_protocol_elements.xml`（`audit_entry` 补齐 `target_ip`、`affected_feature`、`error_message`、`http_status`、`duration_ms` 六要素列）<br>`20261202_02_dept_code_unification_state.xml`（`admin_dept_unification_state`、`admin_dept_migration_row_log`）<br>`20261202_03_portal_menu_data_filling_upgrade.xml`（`portal_menu`/`portal_menu_visibility` 存量幂等升级）<br>`20261202_04_portal_menu_data_filling_compat.xml`（`portal_menu` 序列与兼容修补） |
| `dts-mdm`（F6） | `source/dts-mdm/src/main/resources/config/liquibase/master.xml` | **2** | `0001_mdm_initial_schema.sql`（`mdm_organization`、`mdm_person`、`mdm_change_log`、`mdm_migration_row_log`、`mdm_person_import_detail`）<br>`0002_mdm_change_log_xid.sql`（`mdm_change_log` `xid8` 事务提交序并发防护） |
| **合计** | 6 个后端服务（含 F6 `dts-mdm`） | **621（含 F6 共 623）** | **29 份 v2.2.5 增量脚本**（注：`dts-admin` 目录下另保留 3 份历史未纳入 `master.xml` 的旧规则文件） |

### 4.1 业务数仓分层规范（ODS → STG → DWD → DWS → ADS）

- **ODS 原始接入层**：结构化业务字段按 `text` 无损落库，半结构化嵌套 JSON 保留原生 `JSONB` 类型，统一附加技术追踪列（`_dts_task_id`、`_dts_batch_id`、`_dts_ingested_at` / `_dts_import_time`、`_dts_source_system`、`_dts_source_file`、`_dts_business_key` / `_dts_record_hash` 等）。
- **STG 清洗层**：视图物化，按业务主键结合 `_dts_ingested_at DESC, _dts_batch_id DESC` 窗口函数去重保留最新记录（完整保留多部门/多来源跨批次数据），并清除 Excel/不可见占位符与执行安全数值/日期类型转换。
- **DWD 明细事实与维度层**：严格遵循 `dim-code-design` 规范，枚举维度一律归一化为大写 ASCII `standard_code`，所有事实表强制保留规范部门编码 `resp_dept_code`。
- **DWS 主题汇总层与 ADS 应用层**：按部门与业务周期汇总，**所有比率与均分指标强制保留原始分子与分母列**，确保 BI 驾驶舱在多部门组合授权（`IN ({{deptCodes}})`）下精确重算，杜绝百分比二次平均误差。

---

## 5. 数据治理制度与流程体系衔接（`PG-091`，对应协议 `2.3.1.1-1` 九类制度清单）

本节严格对齐技术协议 `2.3.1.1-1` 规定的九类数据管理制度清单，逐类明确制度边界、责任角色、核心流程与平台落地入口，供甲方评审定稿并汇编为正式受控制度体系文件。

| 序号 | 协议规定制度类别（`2.3.1.1-1`） | 核心责任角色 | 关键流程与门禁控制 | 平台落地页面 / 后端服务 |
|---|---|---|---|---|
| 1 | 数据标准管理制度 | 数据标准管理员 / 审批人 | 标准编制→表单填写/原生 Excel 导入→版本变更→附件魔数校验与并发审批生效→归档停用 | `StandardsPage`、`ElementsPage`、`DataStandardAttachmentService` |
| 2 | 数据模型管理制度 | 数据架构师 / 建模发布员 | 多层级主题域规划→ODS/STG/DWD/DWS/ADS 分层设计→目标库围栏预检→质量门禁→发布/回退 | `DataArchitecturePage`、`ModelingWorkbenchPage`、`ModelExecutionTargetSourceFence` |
| 3 | 元数据管理制度 | 元数据管理员 / 审批人 | 元模型定义→自动/手工采集→暂存差异比对→审批发布/驳回→非结构化登记→血缘追踪与标签治理 | `MetadataManagementPage`、`CatalogMetamodelService`、`MetadataStagingApprovalService`、`UnstructuredAssetService` |
| 4 | 主数据管理制度 | 主数据管理员 / 组织人事/采购归口部门 | 权威编码定义→唯一源同步/审批写入→全平台部门编码统一对账→停用/回退治理 | `dts-mdm`、`MdmGatewayResource`、`MdmChangePullSyncService`、`DeptCodeUnificationService` |
| 5 | 指标数据管理制度 | 指标口径负责人 / 业务分析主管 | 指标分类与自定义扩展属性定义→模型绑定→分子分母重算核验→版本审批→驾驶舱发布 | `MetricsPage`、`GovernanceIndicatorResource`、各域 `metric-registry.json` |
| 6 | 数据质量管理制度 | 质量管理员 / 业务数据责任人 | 标准联动规则生成（无截断计数）→周期稽核→规则匹配清洗预览执行→责任人精准预警与非维护者闭环整改→恢复消警 | `RulesPages`、`MonitorPages`、`QualityRuleStandardSyncService`、`QualityRuleCleansingService` |
| 7 | 数据安全管理制度 | 三员（系统/安全/审计） | 分级分类定密→全通道统一行列脱敏→源库敏感值扫描→授权批量脱敏→Keycloak 强校验与 PKI→六要素集中审计 | `data-security.tsx`、`DatasetRowColumnPolicyEvaluator`、`SensitiveScanService`、`BatchMaskingJobService`、`AuditV2Service` |
| 8 | 数据集成与共享管理制度 | 采集运维员 / 数据服务审批人 | 多源离线/实时微批/Upsert+SSL 接入→自定义填报与快照隔离→OpenAPI 审批授权/限流/密级/行级受控写入 | `AccessPlanWizardPage`、`DataFillingPage`、`ApiServicesPage`、`dts-dataservice` |
| 9 | 数据生命周期管理制度 | 数据资产管理员 / 审批人 | 在用→共享→归档（收回权限）→临时销毁（防覆写可还原）→永久销毁审批与销毁证明→JDBC/PG17 定时增量备份隔离恢复 | `AssetLifecycleWorkbenchDrawer`、`CatalogGovernanceWorkbenchService`、`JdbcBackupSnapshotExecutor`、`bin/dts-backup` |

### 5.1 数据标准管理制度
- **管理范围**：覆盖基础数据标准、参考代码字典及配套制度规范文档（支持 `.doc/.docx/.pdf/.xlsx` 文件头魔数校验、原生 Excel/CSV 批量导入与分组检索）。
- **控制流程**：所有制度标准附件的上传、替换、删除必须先进入待审态（`PENDING`），普通用户仅可见当前已生效版本；经部分唯一索引与悲观锁防止并发替换冲突，审批人批准后生效，驳回或撤回完整留痕。

### 5.2 数据模型管理制度
- **管理范围**：覆盖多层级主题域（`DOMAIN`/`BUSINESS_OBJECT`/`ANALYSIS_THEME`）、数仓五层（ODS→STG→DWD→DWS→ADS）逻辑与物理模型设计、维度标准码规范（`dim-code-design`）及 dbt 工程制品管理。
- **控制流程**：模型变更须通过结构检查、跨库目标围栏预检、依赖拓扑校验与发布质量门禁（默认开启）；跨页批量发布严格区分 `PUBLISHED` 与 `PARTIAL` 部分成功状态并保留待重试项，永久删除必须先完成关联任务与运行记录影响预检。

### 5.3 元数据管理制度
- **管理范围**：覆盖自定义元模型（类型/属性/关系）、技术元数据、业务元数据、操作元数据、非结构化业务资产（`catalog_unstructured_asset`）、血缘关系及大数据量 SQL 下推资产目录。
- **控制流程**：手工或调度触发的元数据采集变更须先写入暂存区（`catalog_metadata_staging`），经比对确认与审批通过后方发布至正式目录，避免未审核差异直接覆盖线上资产目录。

### 5.4 主数据管理制度
- **管理目标与权威源原则**：围绕组织机构（`MDM_ORGANIZATION`）、人员（`MDM_PERSONNEL`）、供应商（`MDM_SUPPLIER`）等核心主数据，确立“单一权威源、统一 ASCII 稳定编码、全平台按需拉取对账”的管理机制，消除跨系统编码漂移与部门口径不一致问题。
- **编码与映射规范**：全平台业务表与权限表统一使用规范组织部门编码 `resp_dept_code` / `dept_code`，严禁以易变中文名称作为主关联键；历史旧 ID 到规范编码的迁移须先执行零写入预演（`dryRun`）、冲突清零与台账留痕，完成后在登录、目录、采集、大屏与共享边界统一执行严格编码校验。
- **全生命周期审批与同步流程**：
  1. **注册与变更**：权威主数据通过一体化平台接口或独立主数据服务（F6 `dts-mdm` / `MdmGatewayResource`）维护，调部门、新增、停用等变更须经归口部门审批后生效。
  2. **分发与消费对账**：管理端与数据服务通过 State-Pull 游标同步机制（`MdmChangePullSyncService`、`xid8` 事务提交序）消费主数据变更，仅在同步成功并完成 Keycloak 用户属性/部门组及本地只读快照更新后推进游标。
  3. **停用与回退保护**：已停用部门或离职人员自动同步禁用且不可在回退操作中误恢复授权；主数据实例文档（≥3 个正式主数据实例，见 [04-user-and-training-manual.md](04-user-and-training-manual.md) §5）随交付版本同步归档并接受甲方评审。

### 5.5 指标数据管理制度
- **管理目标与口径统一原则**：建立覆盖项目管理、采购、财务、质量、设备、专利等业务域的统一指标字典与元模型体系（支持 `custom_attributes` JSONB 扩展属性），确保同一指标在数仓汇总层、开放 API 与领导驾驶舱中的定义、统计口径和展示结果严格一致。
- **指标定义与计算规范**：
  1. **标准化要素**：每项指标须明确指标编码、业务名称、归口主题域、业务口径、技术口径、统计周期、计量单位、口径责任人及业务扩展属性。
  2. **分子分母原始留存**：凡涉及比率、完成率、准时率、合格率、均分等复合派生指标，DWS/ADS 层必须保留原始分子与分母列，禁止对已算百分比做二次平均；多部门组合授权查询（`IN ({{deptCodes}})`）时必须基于原始分子分母实时重算。
- **指标全生命周期治理流程**：申请定义（`MetricsPage`）→ 双重评审发布与 `metric-registry.json` 登记 → 口径变更影响评估与下线通知。

### 5.6 数据质量管理制度
- **管理范围**：覆盖完整性、唯一性、规范性、一致性、及时性与跨层对账规则（含采购域 `procurement-quality-rules.json`）。
- **控制流程**：支持由数据标准自动派生与同步质量规则（无 `LIMIT 1000` 截断）；支持基于违规样本匹配清洗函数预览并受控清洗；稽核失败写入结构化告警状态并自动派单给规则责任人（支持非维护者直接回填整改），复检通过后写入 `alert_recovered_at` 自动消警闭环。

### 5.7 数据安全管理制度
- **管理范围**：覆盖分级分类定密、全通道统一行列脱敏、敏感数据识别与批量脱敏、三员分立权限控制、口令复杂度/防暴力破解强校验及六要素集中审计。
- **控制流程**：所有读/写/导出/BI/OpenAPI 通道受 `DatasetRowColumnPolicyEvaluator` 统一治理；敏感扫描强制读取绑定源库并脱敏存样例；批量脱敏严格校验写目标权限；运行与接口审计日志防绕过全量记录协议六要素。

### 5.8 数据集成与共享管理制度
- **管理范围**：覆盖多库/HTTP/Kafka+SSL/离线文件与原生 `JSONB` 接入、实时微批与业务主键 Upsert、自定义数据填报（快照隔离），以及基于 `dts-dataservice` 的开放数据服务共享交换。
- **控制流程**：采集与填报严格遵循部门隔离与任务规则快照校验；外部应用访问 OpenAPI 须通过 Token、IP 白名单、显式授权、QPS 限流与 `maxLevel` 多重校验，受控写入须开启双开关并受行级 `data_level` 与行过滤规则保护。

### 5.9 数据生命周期管理制度
- **管理范围**：覆盖数据资产“在用—共享—归档—临时销毁—永久销毁”全周期状态治理以及应用数据与数据库全量/增量定时备份隔离恢复。
- **控制流程**：六阶段操作全部受严格审批门禁约束，归档自动收回权限，临时销毁防重复覆写支持一键还原，永久销毁不可逆并留存 `SUCCEEDED` 销毁证明；定时备份驱动 `JdbcBackupSnapshotExecutor` 或 `bin/dts-backup`（含 `app-data.tar.gz` 与隔离恢复校验），失败自动触发运维告警。

---

## 6. 需求追溯与实施方案基线（`PG-090 / PG-093`）

- 完整平台需求规格说明书（SRS，逐条映射 `2.1.1`、`2.3.2.1`～`2.3.2.10` 与 `2.3.3.1`～`2.3.3.5`）：[13-platform-requirements-specification.md](13-platform-requirements-specification.md)
- 技术协议原文对照 **125 条**、真实基线 GAP **45 条**及逐项跟踪 PG/Jira **144 项**（`PG-001`～`PG-144`）完整双向追溯矩阵：
  - `worklog/v2.2.5/sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/assets/protocol-gap-task-matrix.csv`
  - `worklog/v2.2.5/sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/assets/architecture-and-reuse-baseline.md`
