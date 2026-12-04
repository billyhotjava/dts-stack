# DTS 数据管理平台需求规格说明书（SRS）

- **对应协议事项**：`2.4.1-5`（`T085` / `PG-093`，数据管理平台需求规格说明书）；双向追溯覆盖 `2.1.1`（门户与总体能力）、`2.3.2.1`～`2.3.2.10`（全部 35 条平台功能与 2 条安全保密要求，共 37 项条款）、`2.3.3.1`～`2.3.3.5`（全部 22 条部署/兼容/可用/性能/测试要求）及 `2.3.1.2` / `2.4.1` / `2.4.2`（业务域成果与交付物要求）
- **源码与基线版本**：`v2.2.5 @ ab2ab9163`（仓库分支 `v2.2.5`，Batch R6-1 加固基线，对齐技术协议原件 [docs/req/dts.pdf](../req/dts.pdf) 125 条原文、45 条真实 GAP 与 144 项 `PG-001`～`PG-144` 跟踪矩阵）
- **编制日期**：2026-12-03
- **物理交付规格（协议 `2.4.1`）**：定稿评审通过后须提供纸质盖章版 1 套 + 不可擦写光盘 2 套（含兼容甲方 Office 版本的 `.docx` 可编辑版及盖章扫描 `.pdf` 版）

> **四阶段诚实交付边界声明（严禁混淆阶段状态）**
> - **阶段 1（源码、静态检查、本机单元/契约/集成测试与离线模型包）**：截至 `v2.2.5 @ ab2ab9163`（含 Batch R6-1 对抗审计加固与 Batch R6-2 文档校准），本文所映射的全部平台后端服务、REST 端点、Liquibase 数据模型、前端路由/页面、自动化校验脚本及采购域/PJM 离线 dbt 模型包均已基于真实仓库核验并完成阶段 1 验证。
> - **阶段 2（远程鲲鹏 `116.204.25.38` ARM64 正式构建与出包）**：**未执行 / PENDING**（须在构建机恢复连通并同步至已推送的最终提交 SHA 后，严格依据仓库根目录 `imgversion.conf` 完成 ARM64 镜像构建与离线交付包导出）。
> - **阶段 3（纯部署目录 `116.204.25.38:/data/dts-stack` 容器部署）**：**未执行 / PENDING**（须待阶段 2 正式出包且经用户确认后执行升级部署与存量 Keycloak `S10` Realm 安全策略加固）。
> - **阶段 4（真实页面验收、外部系统真机联调、实机压测、甲方口径书面确认、文档评审签收与指定机构离线/在线安全测评）**：**未执行 / PENDING**。本文严禁编造任何未执行的阶段 2–4 运行态或现场实测数据。

---

## 1. 引言

### 1.1 编写目的与依据
本需求规格说明书（Software Requirements Specification, SRS）旨在将技术协议 [docs/req/dts.pdf](../req/dts.pdf) 中的功能要求、安全保密要求、外部/内部接口要求与非功能指标，转化为可设计、可编码、可测试、可追溯的工程规格，并逐条绑定到 `v2.2.5 @ ab2ab9163` 真实系统实现与客观验收标准，作为甲方需求评审、测试验证与终验签收的核心依据。

### 1.2 系统边界与目标角色
DTS 数据管理平台面向研究所/企业内部数据治理、集成分析与领导决策场景，严格实行**三员分立**与**数据密级 + 部门范围双重隔离**：

| 角色类别 | 代表账号/角色标识 | 核心职责与权限边界 | 主要操作入口 |
|---|---|---|---|
| **系统管理员** | `SYSADMIN`（三员之一） | 组织机构与用户维护、菜单与系统配置、外部连接器/平台参数配置；不可越权修改安全密级策略或删除审计日志 | `dts-admin-webapp`（`/admin/**`） |
| **安全保密员** | `AUTHADMIN`（三员之一） | 角色授权、数据密级与行列/脱敏策略配置、Keycloak 口令与防爆破策略加固、生命周期/元数据审批 | `dts-admin-webapp` + `dts-platform-webapp`（`/security/**`） |
| **安全审计员** | `AUDITADMIN`（三员之一） | 只读查看、检索与导出六要素集中审计日志与权限策略注入审计；不具备业务配置或权限授予能力 | `dts-admin-webapp`（`/admin/audit`） |
| **数据治理/建模人员** | `ROLE_CATALOG_MAINTAINER` / `ROLE_DATA_ARCHITECT` | 主题域规划、数据标准与附件送审、多源采集与填报配置、数仓分层与图形化加工、质量规则与清洗、元数据与指标维护 | `dts-platform-webapp`（`/data-architecture`、`/foundation/**`、`/data-modeling/**`、`/catalog/**`、`/governance/**`） |
| **业务人员/填报人/责任人** | `ROLE_USER` / 部门数据责任人 | 在授权部门与密级范围内执行门户待办处理、数据填报提交、质量问题整改回填、即席查询、自助报表及需求反馈 | `dts-platform-webapp`（`/workbench/**`、`/foundation/data-filling`、`/explore/**`、`/bi/**`） |
| **领导/决策用户** | `INST_LEADER` / `DEPT_LEADER` | 查看领导驾驶舱（按授权部门组合 `deptCodes` 实时重算）、工作台领导总览、多端大屏展示与报表导出 | `dts-platform-webapp`（`/bi/portal`、`/bi/screens`、`/workbench/overview`） |
| **第三方消费应用** | `ds_external_app`（Token + IP 白名单） | 通过 `dts-dataservice` 独立网关按 `maxLevel` 与授权列表调用 OpenAPI 查询/批量/受控写入/元数据/字典/MDM | `dts-dataservice`（`/openapi/**`） |

### 1.3 需求优先级与条款标识约定
- **`★` 实质性条款**：合同强制必须满足的核心要求，任何范围调整须执行协议 `四-1-1`（`PG-142`）双方书面确认流程。
- **`△` 非实质性条款**：支持按现场资源条件与甲方确认口径落地（如集群部署、负载均衡、BI 标准口径等），未实机验证前须保持客观待确认状态。

---

## 2. 总体能力与门户需求规格（协议 `2.1.1`）

### 2.1 `2.1.1-1` 平台九大核心能力总览（★）
协议要求平台提供数据规划、数据采集、数据存储、数据管理、数据安全、数据质量、数据查询、数据共享、数据分析与可视化等完整功能。对应平台 5 大核心业务微服务（`dts-admin`、`dts-platform`、`dts-ingestion`、`dts-analytics`、`dts-dataservice`）+ 可选独立主数据服务（`dts-mdm`）及 2 套前端（`dts-platform-webapp`、`dts-admin-webapp`），详细功能规格见 §3。

### 2.2 `2.1.1-2` 门户四项核心能力规格（★，`GAP-02` / `PG-136`～`PG-139`）

| 能力编号 | 门户子需求 | 对应 PG | 后端服务与核心实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表与 Liquibase | 前端路由与页面组件 | 客观验收标准与当前状态 |
|---|---|---|---|---|---|---|---|
| `PT-01` | **多系统单点登录（SSO）** | `PG-136` | Keycloak 26.3.4（`S10` Realm，OIDC 1.0/OAuth 2.0/SAML 2.0，透传 `dept_code`/`roles`/`personnel_level`）+ `InfraExternalLinkService` 登记关联系统可信 `http/https` 入口 | `GET/PUT/DELETE /api/infra/external-links`、`POST /api/infra/external-links/{entryKey}/visit`、Keycloak `/realms/S10/protocol/openid-connect/**` | `infra_external_link`、`services/dts-keycloak/realm-dts.json` | `/workbench/todo`（`WorkflowCenterPage.tsx` `workbench-sso-links-card`）、`/login`（`login-form.tsx`） | 门户展示已登记的外部业务系统入口，点击免重复登录跳转并验证统一登出与权限映射。**阶段 1 代码就绪；阶段 4 待甲方提供目标系统联调签字。** |
| `PT-02` | **多系统任务待办集成** | `PG-137` | `WorkbenchService`（State-Pull 聚合审批、填报、质量告警、运维告警及外部待办）+ `WorkbenchExternalTodoService`（外部系统推送/更新与按用户/部门隔离展示） | `GET /api/workbench/todos`、`GET/PUT /api/internal/workbench/external-todos` | `workbench_external_todo`（`20261202_03_workbench_requirement_and_notification.xml`） | `/workbench/todo`（`WorkflowCenterPage.tsx` 含外部待办登记弹窗与来源筛选） | 服务端绑定当前登录用户与 `dept_code`（禁止非院领导伪造 `X-Active-Dept` 越权窥视）；外部系统写入待办后仅对授权责任人可见并支持跳转与状态同步。**阶段 1 单测通过；阶段 4 待外部系统实机联调。** |
| `PT-03` | **用户需求收集与全流程跟踪** | `PG-138` | `WorkbenchRequirementService`（支持提报、分类检索、本人/处理人视图隔离、状态流转 `SUBMITTED → IN_PROGRESS → RESOLVED/REJECTED` 及答复记录） | `GET/POST /api/workbench/requirements`、`PUT/DELETE /api/workbench/requirements/{id}`、`POST /api/workbench/requirements/{id}/status` | `workbench_requirement_feedback`（`20261202_03_workbench_requirement_and_notification.xml`） | `/workbench/todo`（`WorkflowCenterPage.tsx` 切换「用户需求反馈」页签 → `RequirementFeedbackPanel`） | 普通用户可提报、修改本人需求并实时跟踪受理与反馈；维护者可受理答复并更新状态；越权修改他人需求返回 403。**阶段 1 单测通过；阶段 4 待页面实测。** |
| `PT-04` | **新增报表通知** | `PG-139` | `PlatformNotificationQueryService`（基于 `bi_report_link.published_at` 与单调递增 `publish_seq` 精确识别延后发布与重新发布，按授权受众范围过滤并聚合质量/审批/告警通知） | `GET /api/notifications`、`GET /api/notifications/unread-count`、`POST /api/notifications/read` | `bi_report_link`（`20261202_13_bi_report_link_publish_seq.xml` 新增 `published_at`/`publish_seq`）、`platform_notification_read`（`20261202_03`） | 顶部全局 `NotificationBell` 通知铃铛 + `/workbench/todo` | 报表发布/重发后 `published_at` 与 `publish_seq` 递增，有权限用户在 30 天窗口内收到未读通知并可直达报表；无权限用户不可见；已读状态持久去重。**阶段 1 单测通过；阶段 4 待正式包验收。** |

### 2.3 `2.1.1-3` 安全保密总体要求（★）
平台严格参照 `BMB17.1-2024`、`BMB17.2-2024` 机密级应用系统要求开展三员分立、强制口令与防爆破保护、PKI/USBKey 硬件证书登录、密级与行列脱敏访问控制、六要素不可抵赖安全审计设计，详细规格见 §3.10 与 [05-security-and-compliance-matrix.md](05-security-and-compliance-matrix.md)。

---

## 3. 平台功能与安全保密需求规格（协议 `2.3.2.1`～`2.3.2.10`，共 37 条）

### 3.1 `2.3.2.1` 数据规划（★，2 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.1-1` | 根据业务域/职能、业务对象、分析主题进行多层级数据主题规划与维护（`PG-001` / `GAP-30`） | `SubjectDomainApplicationService`、`SubjectDomainContract`、`SubjectDomainRepository`（支持无限级 `parent_id` 父子主题树、`node_type` 区分 `DOMAIN`/`BUSINESS_OBJECT`/`ANALYSIS_THEME`、防环校验与引用保护） | `GET/POST /api/modeling/subject-domains`、`GET /api/modeling/subject-domains/tree`、`GET/PUT /{id}`、`POST /{id}/confirm`、`POST /{id}/retire` | `modeling_subject_domain`（`20261202_18_subject_domain_hierarchy.xml` 新增 `parent_id`、`node_type`） | `/data-architecture?view=subjects`（`DataArchitecturePage.tsx`、`PlanningPage.tsx`、`PlanningEditors.tsx`、`MartSubjectList.tsx`） | 可按甲方确认的业务域→业务对象→分析主题创建/调整多层级树，禁止循环父节点，支持关联模型查看。**阶段 1 单测/组件测试通过；阶段 4 待甲方业务口径验收。** |
| `2.3.2.1-2` | 制度/标准/规范全生命周期管理；支持 DOC/DOCX/PDF 等多格式分组、上传下载与维护审批；数据标准支持填写与模板导入（`PG-002`～`PG-004` / `GAP-08`、`GAP-35`） | `DataStandardAttachmentService`（OLE2 `.doc`/OOXML `.docx`/PDF 文件头魔数校验；上传/替换/删除强制进入 `PENDING` 审批，部分唯一索引 + 悲观锁防并发双现行附件；支持 `includePending` 与 `withdraw`）；`ModelingResource` 标准 CRUD 与原生 `.xlsx`/`.xls`/`.csv` 导入 | `GET/POST /api/modeling/standards`、`GET /api/modeling/standards/import-template`、`POST /api/modeling/standards/import`、`GET/POST /api/modeling/standards/{id}/attachments`、`GET /api/modeling/standards/attachments/pending`、`POST /api/modeling/standards/{id}/attachments/{attachmentId}/{approve\|reject\|withdraw\|delete-request}`、`GET .../download` | `data_standard`、`data_standard_attachment`（`20261202_01_standard_attachment_approval.xml`、`20261202_12_standard_attachment_replace_unique.xml`） | `/data-modeling/standards/fields`（`StandardsPage.tsx`）、`/governance/elements`（`ElementsPage.tsx`、`MetadataStandardImportModal.tsx`） | 真实 OLE2 DOC 可上传下载且伪造扩展名被拒绝；附件替换/删除审批通过前不影响现行生效版本；同一原件并发替换仅允许单一待审/生效版本；标准支持表单填写与 Excel/CSV 模板导入。**阶段 1 通过；阶段 4 待正式包演示验收。** |

### 3.2 `2.3.2.2` 数据采集与清洗转换加工（★，8 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.2-1` | 支持关系型数据库、RESTful API、消息队列、离线文件（日志、CSV、XLS/XLSX、JSON）多源迁移集成（`PG-005`～`PG-007` / `GAP-09`） | `AddaxJobService`、`ConnectorRegistryService`（21 类内置连接器含 JDBC/文件/API/ERP/PLM/QMIS/Kafka）；`FileUploadService`、`JsonParseService`、`LogParseService`（直落受管 ODS、错误行定位）；`ApiRawLandingService`；`KafkaIngestionService`（支持 SSL/TLS `truststore`/`keystore` 与断点恢复） | `POST /api/ingestion/files/{upload\|upload-and-parse\|parse\|land}`、`GET /api/ingestion/files/log-templates`、`POST /api/ingestion/mq/{test\|preview\|pull}`、`GET /api/ingestion/mq/checkpoints/{taskId}`、`POST /api/ingestion/tasks` | `ingestion_task`、`ingestion_execution`、`ingestion_mq_checkpoint`（`20261202_01_mq_and_realtime_state.xml`）、`infra_connector` | `/foundation/data-sources/access/new`、`/foundation/data-sources/files`（`AccessPlanWizardPage.tsx`、`ApiAccessStep.tsx`、`KafkaMqAccessModal.tsx`） | JDBC/REST/Kafka/Excel/CSV/JSON/Log 均能完成结构解析、错行报错拦截及受管 ODS 落库，Kafka 断点续采不重不漏。**阶段 1 通过；阶段 4 待真实数据源与样本对账。** |
| `2.3.2.2-2` | 支持实时、定时采集与批量数据采集（`PG-008`～`PG-009` / `GAP-10`） | `RealtimeIngestionRunner`（微批持续运行、PK 模式有界回看 + Upsert 防同水位低主键漏采、无主键 >10,000 行 PG 分页排空、非 PG 显式报错）；`AirflowDagService`（定时 Cron DAG 生成与批量调度） | `POST/GET /api/ingestion/realtime/**`、`POST /api/ingestion/tasks/{id}/execute`、`PUT /api/ingestion/tasks/{id}` | `ingestion_realtime_state`（`20261202_01_mq_and_realtime_state.xml`）、`ingestion_task` | `/foundation/data-sources/access/new`（`AccessPlanWizardPage.tsx`） | 实时任务持续落地、断连自动从断点恢复并可追踪水位；定时/批量任务按调度时间执行，核对输入条数与落库结果。**阶段 1 通过；阶段 4 待实机持续运行验证。** |
| `2.3.2.2-3` | 支持全量、增量更新、增量追加多同步策略及一致性保障（`PG-010` / `GAP-31`） | `ConnectorCapabilityService`（多源同步策略能力矩阵）；`IncrementalWatermarkSql`（跨多数据库精确水位字面量，禁止依赖 JVM 默认时区）；`ApiRawLandingService` & `KafkaIngestionService`（支持全量快照、追加与基于 `_dts_business_key` 的业务主键 `ON CONFLICT` Upsert） | `GET /api/ingestion/connectors/capabilities`、`POST /api/ingestion/tasks`、`POST /api/ingestion/mq/pull` | `ingestion_task`、`ingestion_incremental_state`、目标 ODS 表（含 `_dts_business_key`/`_dts_record_hash`/`_dts_ingested_at`） | `/foundation/data-sources/access/new`（`AccessPlanWizardPage.tsx`、`ApiAccessStep.tsx`、`KafkaMqAccessModal.tsx`） | 分别验证全量覆盖、增量更新（含同水位迟到记录更新）及增量追加、中断重跑后无漏数且无重复累积。**阶段 1 单测通过；阶段 4 待真实源对账。** |
| `2.3.2.2-4` | 自定义数据填报：表单创建维护、任务下发汇总、统计查询及导入导出（`PG-011`～`PG-015` / `GAP-11`） | `DataFillingService`（自定义字段类型含 `STRING`/`NUMBER`/`DATE`/`BOOLEAN`/`ENUM` 与必填/正则/值域校验；任务下发固化表单规则与目标表快照；校验失败禁止覆写草稿；支持 Excel/CSV 模板导入错行定位、部门隔离权限、审核汇总及一键入受管 ODS） | `GET/POST/PUT/DELETE /api/filling/forms*`、`POST /api/filling/forms/{id}/publish`、`GET/POST /api/filling/tasks*`、`GET /api/filling/my-tasks`、`POST /api/filling/tasks/{taskId}/{rows\|submit\|import}`、`POST /api/filling/submissions/{id}/review`、`GET /api/filling/{summary\|records}`、`GET /api/filling/{forms\|tasks}/{id}/template.xlsx` | `fill_form`、`fill_task`、`fill_submission`（`20261202_10_data_filling.xml`、`20261202_11_fill_task_snapshot.xml`）；`dts-admin` `portal_menu` 幂等升级（`20261202_03`/`04`） | `/foundation/data-filling`（`DataFillingPage.tsx`）、`/foundation/data-sources`（`AccessWorkspacePage.tsx`） | 创建表单并按部门/人员下发任务，接收人仅可见授权任务；提交失败精确标红字段且不损坏已保存草稿；Excel/CSV 模板导入定位错误行，汇总统计与原始提交逐条一致。**阶段 1 单测与升级契约通过；阶段 4 待存量库实机验收。** |
| `2.3.2.2-5` | 提供 ETL（提取、转换、加载）工具或服务（`PG-120`） | `dts-ingestion`（Addax 6.3.0 容器化抽取加载）+ `dts-platform`（dbt 1.10.0 分层转换 + Airflow 2.9.3 DAG 调度编排） | `/api/ingestion/**`、`/api/modeling/model-specs/**`、`/api/modeling/execution-bindings/**` | `ingestion_task`、`modeling_model_spec`、`modeling_execution_binding` | `/foundation/data-sources`、`/data-modeling/dimensions/workbench`（`ModelingWorkbenchPage.tsx`） | 端到端完成源数据抽取入 ODS → dbt 分层加工 STG/DWD/DWS/ADS → 定时调度执行与血缘留痕。**阶段 1 通过；阶段 4 待正式包全链路验收。** |
| `2.3.2.2-6` | 图形化数据加工：支持输入、输出、查询、转换、去重、合并、拆分、过滤、连接、统计、排序、批量加载、脚本操作 13 类组件及真实脚本执行（`PG-016`～`PG-028` / `GAP-12`） | `ModelTransformPipeline` + `ModelTransformPipelineSqlRenderer`（完整 12 类图形 SQL 组件含 `SORT`/`SPLIT` 多分支输出）+ `ModelTransformPipelineOrchestrationService`（State-Pull 轻编排层，支持多目标分支及 `QUERY`/`SCRIPT`/`BULK_LOAD` 阶段编排）+ `ScriptStudioService` + `AirflowScriptExecutionRunner`（SQL 按资产授权预览，Python/Shell 经 Airflow `dts_script_sandbox` DAG 在 `dts-dbt` 一次性隔离容器中执行） | `POST /api/modeling/model-specs/{id}/implementation/pipeline/{inspect\|inspect-step\|previews\|orchestrate/compile\|orchestrate/execute}`、`GET/POST /api/development/scripts/{scriptId}/{versions\|run\|runs}`、`GET /api/development/scripts/runs/{runId}` | `modeling_model_spec`、`dev_script`、`dev_script_version`、`dev_script_run`（`20261202_04_script_studio_real_exec.xml`） | `/data-modeling/dimensions/workbench`（`ModelingWorkbenchPage.tsx`）、`/explore/etl/scripts`（`ScriptStudioPage.tsx`） | 批量加载按已准入任务提交全量或增量执行并返回执行编号，查询返回预览。多目标落库和跨阶段物化结果传递仍待完成，Python 与 Shell 沙箱已在本机以真实 Docker 验证隔离，待现场部署后实机验证。 |
| `2.3.2.2-7` | 支持多数据库之间跨库数据融合加工（`PG-029` / `GAP-32`） | `ModelExecutionTargetSourceFence`（检测跨数据源表引用时明确拦截 `MODEL_SOURCE_OUTSIDE_EXECUTION_TARGET`，通过纯 State-Pull 返回结构化 `SuggestedIngestionAction` 与一键跳转路由 `/foundation/data-sources/access?prefillSourceId=...&prefillTable=...` 引导先入目标数仓融合）；`Trino` 联邦查询辅助跨库即席关联 | `/api/modeling/model-specs/**`、`/api/sql/submit`、`/api/ingestion/tasks` | `modeling_model_spec`、`infra_data_source`、`ingestion_task` | `/data-modeling/dimensions/workbench`（`SuggestedIngestionActionButton.tsx`）、`/foundation/data-sources/access`（`useAccessPlanWizard.ts`） | 至少两个异构源库数据通过接入入湖至执行目标库（或 Trino 联邦视图）后参与同一加工模型，融合结果与源库关联对账一致，外部表引用给出清晰一键接入引导。**阶段 1 单测通过；阶段 4 待甲方确认跨库融合口径并双库实测。** |
| `2.3.2.2-8` | 支持根据数据规则匹配对应的模型进行数据清洗（`PG-030` / `GAP-33`） | `QualityRuleCleansingService`（State-Pull 读取质量规则/运行结果与 `gov_cleansing_function` 清洗函数库，支持自动匹配受管 `ods_*` 模型字段、只读采样预览 `DEFAULT_SAMPLE_LIMIT=20`、受控事务将 `ods_*` 复制重建为加工层表 `dwd_<名>_cleansed` 后在副本上清洗（贴源表保持原样）并写入 `gov_data_edit_log` 审计轨迹，保护系统技术列与禁危 SQL 关键字） | `GET /api/governance/quality/cleansing/functions`、`POST /api/governance/quality/cleansing/preview`、`POST /api/governance/quality/cleansing/execute` | `gov_cleansing_function`、`gov_quality_run`、`gov_data_edit_log` | `/governance/rules/runs/:runId`（`RunPages.tsx` `RunDetailPage` 挂载 `QualityCleansingModal`，列表入口 `/governance/rules/runs`） | 基于规则违规样本匹配清洗函数，先只读预览前后差异再受控执行，清洗后复检通过且变更全量记入 `gov_data_edit_log`。**阶段 1 单测通过；阶段 4 待实机闭环验收。** |

### 3.3 `2.3.2.3` 数据存储（★，3 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.3-1` | 数仓分层规划：支持 ODS/DWD/DWS/ADS 或自定义层级，各层按数据主题规划（`PG-121`） | `SubjectDomainApplicationService`、`ModelWorkbenchCatalogService`、`ModelingGovernancePolicy`（支持 ODS/STG/DWD/DWS/ADS 及自定义分层与主题域绑定） | `/api/modeling/subject-domains/**`、`/api/modeling/model-specs/workbench/**` | `modeling_subject_domain`、`modeling_model_spec` | `/data-architecture?view=subjects`（`DataArchitecturePage.tsx`） | 可按分层与主题域浏览、规划与过滤模型资产，校验五层依赖规范。**阶段 1 通过；阶段 4 待正式模型验收。** |
| `2.3.2.3-2` | 灵活数据模型定义与管理，支持模型导入及模型关联关系维护（`PG-122`） | `ModelLifecycleResource`、`ModelMetadataTransferResource`、`ModelSpecImportPreviewService`（支持物理表逆向导入、结构预览、上下游关联与血缘关系维护、跨页批量发布与失败重试、删除影响预检） | `/api/modeling/model-specs/**`、`/api/modeling/model-metadata/**` | `modeling_model_spec`、`modeling_model_column`、`modeling_model_relation` | `/data-modeling/dimensions/workbench`（`ModelingWorkbenchPage.tsx`、`ReverseImportPreviewItemsTable.tsx`、`ModelReleaseProgressDialog.tsx`） | 支持逻辑/物理模型定义、反向导入同步、外键/血缘关联维护与发布回滚，与物理表结构一致。**阶段 1 通过；阶段 4 待实机验收。** |
| `2.3.2.3-3` | 支持结构化、半结构化和非结构化数据存储（`PG-031` / `GAP-34`） | 结构化：PostgreSQL 17.6 受管数仓表；半结构化：`JsonParseService` 自动识别嵌套对象/数组为原生 `JSONB` 类型并入湖 + `ApiRawLandingService` 原生 `_dts_raw_record JSONB` 存储；非结构化：`UnstructuredAssetService`（支持文档/图片/音视频/附件元数据登记、SHA-256 校验、受控密级/部门权限管理与安全上传下载） | `POST /api/ingestion/files/land`、`GET/POST/PUT/DELETE /api/catalog/unstructured-assets`、`GET /api/catalog/unstructured-assets/{id}/download` | 受管 ODS `JSONB` 列、`catalog_unstructured_asset`（`20261202_19_unstructured_file_asset.xml`） | `/foundation/data-sources/files`、`/catalog/metadata-management`（`UnstructuredAssetPanel.tsx`） | 验证结构化表读写、嵌套 JSON 以原生 `JSONB` 落库可 `->>` 查询、非结构化文件按密级/部门权限上传下载且 SHA-256 一致。**阶段 1 单测通过；阶段 4 待甲方确认非结构化业务样本范围。** |

### 3.4 `2.3.2.4` 数据管理（★，6 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.4-1` | 数据标准全生命周期管理、多维度属性定义，支持手动与 Excel 导入建立（`PG-123` / `GAP-35`） | `ModelingResource` + `DataStandardService` + `MetadataStandardResource`（支持草稿/审核/生效/修订/归档生命周期、业务/技术/管理多维属性、模板下载及原生 `.xlsx`/`.xls`/`.csv` 直接解析导入） | `GET/POST/PUT/DELETE /api/modeling/standards*`、`GET /api/modeling/standards/template.xlsx`、`POST /api/modeling/standards/import`、`POST /api/modeling/metadata-standards/import` | `data_standard`、`data_standard_version`、`modeling_metadata_standard` | `/data-modeling/standards/fields`（`StandardsPage.tsx`）、`/governance/elements`（`ElementsPage.tsx`、`MetadataStandardImportModal.tsx`） | 手动创建与原生 Excel 模板批量导入均成功生成标准记录并可追溯版本与引用关系。**阶段 1 通过；阶段 4 待正式标准样本验收。** |
| `2.3.2.4-2` | 数据资产目录清单自动生成、维护与查询查看（`PG-124` / `GAP-36`） | `CatalogUnifiedAssetDirectoryService`（重构为数据库 SQL 下推筛选与原生分页，彻底突破原 5,000 条内存上限）、`OpenMetadataAssetSyncService`、`CatalogAssetPortalResource` | `GET /api/catalog/assets-v2/overview`、`GET /api/catalog/assets-v2/{id}`、`POST /api/catalog/assets-v2/sync`、`GET /api/catalog/search` | `catalog_dataset`、`catalog_domain`、`catalog_schema` | `/catalog/search`（`AssetOverviewPage.tsx`）、`/catalog/assets` | 采集/建模发布后自动汇入资产目录，>5,000 资产规模下按关键词/域/部门分页检索不截断不报错，可见性与权限严格一致。**阶段 1 通过；阶段 4 待大数据量实测。** |
| `2.3.2.4-3` | 数据标签及标签目录管理，预置常用标签、支持自定义标签及资源打标（`PG-125`） | `CatalogTagResource`、`CatalogTagService`（标签分类目录 CRUD、内置常用标签一键安装、资产单条/批量打标及按标签检索） | `GET/POST/PUT/DELETE /api/catalog/tag-categories*`、`GET/POST/PUT/DELETE /api/catalog/tags*`、`POST /api/catalog/tags/builtin/install`、`GET/POST/DELETE /api/catalog/asset-tags*` | `catalog_tag_category`、`catalog_tag`、`catalog_asset_tag` | `/catalog/search`（`AssetOverviewPage.tsx`）、`/catalog/tags` | 可维护多级标签目录、安装预置标签、创建自定义标签并为数据集打标与反查。**阶段 1 通过；阶段 4 待抽样验收。** |
| `2.3.2.4-4` | 元模型定义和管理；元数据采集、审批、发布、维护和查询；血缘分析、影响分析及图形化展示（`PG-032` / `GAP-13`） | `CatalogMetamodelService`（自定义元模型类型、属性、关系及资产实例值/影响分析）；`MetadataStagingApprovalService`（采集变更先入暂存区比对，审批通过发布、驳回留痕）；`CatalogLineageService` + OpenMetadata/OpenLineage 图形化血缘 | `/api/catalog/metamodel/{types\|attributes\|relations}*`、`/api/catalog/assets-v2/{assetId}/custom-{attributes\|relations}*`、`/api/catalog/metadata-approvals/{pending\|{id}\|{id}/approve\|{id}/reject}`、`/api/catalog/lineage/{impact\|diff\|sync-addax}` | `catalog_metamodel_type`、`catalog_metamodel_attribute`、`catalog_metamodel_relation`、`catalog_asset_custom_attr_value`、`catalog_asset_relation_instance`（`20261202_14`）；`catalog_metadata_staging`（`20261202_02`） | `/catalog/metadata-management`（`MetadataManagementPage.tsx` 含「元模型管理」与「采集待审」页签）、血缘图谱视图 | 可自定义元模型类型/属性/关系并挂载至资产；元数据采集变更经审批后才更新正式目录；上下游血缘与影响分析图形化展示。**阶段 1 单测通过；阶段 4 待页面实测。** |
| `2.3.2.4-5` | 数据全生命周期（创建、存储、使用、共享、归档、销毁）六阶段审批门禁与在用/共享/归档/销毁数据量监控统计（`PG-033`～`PG-036` / `GAP-14`） | `GovernanceProperties`（默认严格审批模式）；`CatalogDatasetResource`（手工登记强制消费创建审批单）；`CatalogLifecycleControlService`（数据维护者分级审批校验、归档收回权限、常规事件写入真实 `data_volume`）；`CatalogGovernanceWorkbenchService`（准确关联真实共享对象数据量，修复 `SUCCEEDED` 销毁证明统计） | `GET/POST /api/catalog/lifecycle/requests*`、`POST /api/catalog/lifecycle/requests/{id}/{decide\|cancel}`、`GET /api/catalog/governance-workbench/lifecycle-metrics`、`GET /api/catalog/governance-workbench/lifecycle-requests/pending` | `catalog_lifecycle_request`、`catalog_destruction_proof`、`catalog_dataset` | `/catalog/assets`（`AssetLifecycleWorkbenchDrawer.tsx`） | 六阶段操作未经审批严禁越权执行；监控大盘分别准确展示资产个数与真实数据量（在用/共享/归档/临时销毁/永久销毁），未知数据量显式标注不以授权条数冒充。**阶段 1 P0 收口通过；阶段 4 待严格模式实机演练。** |
| `2.3.2.4-6` | 数据销毁支持临时销毁（可一键还原）与永久销毁（`PG-037` / `GAP-37`） | `CatalogLifecycleControlService`（防重复临时销毁覆写首次快照，保留可还原前态与物理受管表隔离恢复能力；永久销毁不可逆并生成 `catalog_destruction_proof`，外部源库只读不受影响） | `POST /api/catalog/lifecycle/requests`（`TEMPORARY_DESTROY`/`RESTORE`/`PERMANENT_DESTROY`）、`POST /api/catalog/lifecycle/requests/{id}/decide` | `catalog_lifecycle_request`、`catalog_destruction_proof`、`catalog_dataset` | `/catalog/assets`（`AssetLifecycleWorkbenchDrawer.tsx`） | 仅针对约定受管对象验证：临时销毁不可见但可一键还原且重复触发不破坏原态；永久销毁不可还原并留存销毁证明；外部源数据零影响。**阶段 1 通过；阶段 4 待授权环境演练。** |

### 3.5 `2.3.2.5` 数据安全（★，3 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.5-1` | 按角色设置目录、数据表、行、列及 8 类操作权限（新增/删除/修改/复制/导入导出/归档/销毁），全通道一致执行（`PG-038` / `GAP-38`） | `AssetActionPolicyService` + `AssetActionPolicyEvaluator`（目录/表级 8 类动作矩阵）；**`DatasetRowColumnPolicyEvaluator`**（统一无状态 State-Pull 评估器，收口目录预览、即席 SQL、BI 查询、报表导出、数据 API、开放写入 6 大通道的 `data_level`/部门行过滤与列脱敏策略）；`dts-analytics` `PlatformPermissionClient` 每次读查询无缓存拉取 `/api/internal/v1/asset-permission/policy` | `/api/iam/action-policies/{matrix\|requests*}`、`/api/security/{matrix\|datasets/{id}/policy-explain\|datasets/{id}/permission-impact}`、`POST /api/internal/v1/asset-permission/policy` | `iam_asset_action_policy`、`catalog_row_filter_rule`、`catalog_masking_rule`、`catalog_access_policy` | `/security/data-security`（`AssetActionMatrixPanel.tsx`、`data-security.tsx`） | 用允许/拒绝角色覆盖目录/表/行/列及 8 类操作，验证页面、SQL 工作台、BI 看板、导出与 OpenAPI 策略完全一致，无绕过缺口。**阶段 1 单测与契约全过；阶段 4 待多角色实机验证。** |
| `2.3.2.5-2` | 敏感数据分类分级、识别规则定义、自动识别扫描与监控查询；自定义脱敏规则与批量脱敏任务执行及结果查询（`PG-039`～`PG-040` / `GAP-15`） | `SensitiveScanService`（绑定数据集真实源库抽样 SQL 扫描，连接/读取失败显式记录 `FAILED` 而非空样本，命中样例脱敏后落库）；`BatchMaskingJobService`（复用 `MaskingFunctions`，写目标表前执行独立写权限校验，精确统计本次实写行数而不把历史追加行混入） | `GET/POST/PUT/DELETE /api/security/sensitive/rules*`、`POST /api/security/sensitive/scans`、`GET /api/security/sensitive/{findings\|monitor}`、`POST /api/security/sensitive/findings/{id}/{confirm\|ignore}`、`GET/POST/PUT/DELETE /api/security/masking-jobs*`、`POST /api/security/masking-jobs/{id}/run`、`POST /api/security/masking-jobs/preview` | `security_sensitive_rule`、`security_sensitive_finding`、`security_masking_job`、`security_masking_run`（`20261202_05_sensitive_scan_and_masking_job.xml`） | `/security/data-security`（`SensitiveFieldDetectionPanel.tsx`、`BatchMaskingJobsPanel.tsx`、`data-security.tsx`） | 维护正则/关键字规则扫描真实表数据值并确认命中；执行批量脱敏任务，校验输出已脱敏、实写行数准确，失败任务不记成功且不泄露原敏感值。**阶段 1 通过；阶段 4 待脱敏样本验收。** |
| `2.3.2.5-3` | 应用系统本身及数据库备份与恢复，支持手动/定时自动全量与增量备份及恢复验证（`PG-041`～`PG-043` / `GAP-16`） | `SecurityBackupScheduler` + `SecurityBackupRecoveryService` + **`JdbcBackupSnapshotExecutor`**（纯 Java `.json.gz` 逻辑快照、增量无时间列表自动降级全量+删行跟踪、SHA-256 校验与隔离 Schema 恢复演练）+ **`bin/dts-backup`**（PG 17 `pg_basebackup --incremental` + `summarize_wal` + `pg_verifybackup` + `pg_combinebackup` + `app-data.tar.gz` 应用数据归档 + `--restore` 隔离恢复） | `GET/POST/PUT/DELETE /api/security/backup/plans*`、`POST /api/security/backup/plans/{id}/trigger`、`POST /api/security/backup/runs/{id}/{verify\|restore}`、`GET/POST /api/security/backup/drills`、`POST /api/internal/security/backups/plans/{planId}/runs` | `security_backup_plan`（`20261202_06_security_backup_schedule.xml`）、`security_backup_run`、`security_backup_drill` | `/security/data-security`（`data-security.tsx` 备份恢复页签） | 定时计划到期产出非空可校验制品；执行全量+增量备份并在独立隔离 Schema/验证环境按序恢复，数据与备份时点及 SHA-256 校验和一致；失败触发运维告警。**阶段 1 单测通过；阶段 4 待鲲鹏环境实操演练取证。** |

### 3.6 `2.3.2.6` 数据质量（★，4 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.6-1` | 质量规则定义、发布、维护（内置非空/唯一/正则/阈值等）；基于数据标准快速建规则且标准变更自动同步（`PG-044` / `GAP-17`） | `QualityRuleService` + `QualityRuleStandardSyncService`（由数据标准一键生成质量规则，检测 `data_standard.version` 漂移并同步更新；已剥离标准质量 SQL 硬编码 `LIMIT 1000` 上限，保障大批量违规全量精确计数，历史运行保留原版本快照） | `POST /api/governance/quality/rules/from-standard`、`GET /api/governance/quality/rules/standard-drift`、`POST /api/governance/quality/rules/sync-standards`、`/api/governance/rules/**` | `gov_rule`（`20261202_07_quality_standard_sync_and_alert.xml` 标准关联列）、`gov_rule_version`、`gov_rule_binding` | `/governance/rules/catalog`（`RulesPages.tsx`） | 发布标准变更后关联规则识别漂移并自动同步，未受影响规则不变；大批量 >1,000 行违规统计准确不截断。**阶段 1 通过；阶段 4 待样本实测。** |
| `2.3.2.6-2` | 可视化质量检查任务定义、执行、监控与预警（`PG-045` / `GAP-18`） | `QualityRunService` + `PlatformNotificationQueryService`（失败写入结构化 `alert_status` 与 `alert_recipient`，复检恢复记录无限窗口 `alert_recovered_at` 并自动收敛消警；支持被指派人转派通知收敛） | `/api/governance/quality/tasks/**`、`/api/governance/quality/workflows/**`、`GET /api/notifications` | `gov_quality_run`（`20261202_07` 预警列、`20261202_16_quality_alert_recovered_at.xml` 新增 `alert_recovered_at`） | `/governance/rules/monitors`（`MonitorPages.tsx`）、`NotificationBell` | 触发真实质量失败后，责任人在站内通知铃铛与工作台可见精确预警与任务链接；修复复检通过后自动消警并记录恢复时间。**阶段 1 通过；阶段 4 待正式包实测。** |
| `2.3.2.6-3` | 质量检查分析、结果查询与检查分析报告生成（`PG-126` / `GAP-39`） | `QualityReportService`、`QualityRunService`（基于精确全量违规数与合格率计算，导出结构化质量分析报告，采购域配套 `procurement-quality-rules.json` 规则集） | `/api/governance/quality/datasets/**`、`/api/governance/reports/**` | `gov_quality_run`、`gov_compliance_check` | `/governance/quality`（`ReportPages.tsx`） | 真实失败与复检样本下，违规行数、合格率及生成报告数值与底表 SQL 对账完全一致。**阶段 1 通过；阶段 4 待实测。** |
| `2.3.2.6-4` | 向数据责任人下发质量问题处理任务并记录执行结果（`PG-127` / `GAP-40`） | `IssueTicketService` + `GovernanceResource`（质量失败自动建单并将 `assignedTo` 绑定至规则责任人；`PUT /issues/{id}`、`POST /issues/{id}/actions`、`POST /issues/{id}/close` 放宽 `@PreAuthorize("isAuthenticated()")` 并在服务层校验“治理维护者 OR 当前被指派人”，支持普通非维护者责任人直接处理回填） | `GET/POST /api/governance/issues`、`GET/PUT /api/governance/issues/{id}`、`POST /api/governance/issues/{id}/actions`、`POST /api/governance/issues/{id}/close` | `gov_issue_ticket`、`gov_issue_action` | `/governance/rules/monitors`（`MonitorPages.tsx`）、`/workbench/todo` | 质量异常自动派单给规则责任人，普通业务被指派人无需治理管理员角色即可登录处理、填报整改动作并关闭工单，全程审计留痕。**阶段 1 通过；阶段 4 待业务账号实操验收。** |

### 3.7 `2.3.2.7` 数据服务管理（★，2 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.7-1` | 面向不同场景的数据统一查询查看与即席查询服务（`PG-128`） | `SqlWorkbenchService` + `DatasetRowColumnPolicyEvaluator`（统一 SQL 校验、异步查询分页、保存查询、Trino/PG 路由及全通道行列权限与动态脱敏） | `POST /api/sql/{catalog\|validate\|submit}`、`GET /api/sql/{status\|result-page}/{id}`、`POST /api/sql/cancel/{id}`、`/api/sql/saved-queries*` | `explore_saved_query`、`explore_query_execution` | `/explore/workbench`（`QueryWorkbenchPage.tsx`） | 支持多数据源/数仓表统一检索与即席 SQL 执行，严格执行密级/部门行过滤与列脱敏，查询时延满足 `2.3.3.4-2`。**阶段 1 通过；阶段 4 待性能与权限联合验收。** |
| `2.3.2.7-2` | 界面自定义数据 API；内置元数据查询、数据查询、数据更新、数据字典查询开放接口；支持 JSON/XML/CSV 三格式（`PG-046`～`PG-049` / `GAP-19`） | `dts-dataservice`（独立开放网关：`OpenApiAccessFilter` Token/IP/Grant/限流/`maxLevel` 拦截；`OpenDataResource`、`OpenMetadataResource`、`OpenDictResource`、`OpenMdmResource`；`OpenApiFormat`/`SimpleXml`/`SimpleCsv` 三格式协商）+ `dts-platform`（`SvcApiQueryService` 受控写入执行双开关+可写列白名单+行级 `data_level`/行过滤守卫） | `POST /openapi/data/v1/{code}[\|/batch\|/write]`、`GET /openapi/metadata/v1/assets[\|/{id}/columns]`、`GET /openapi/dict/v1/codes[\|/{code}/items]`、`GET /openapi/mdm/v1/{ping\|depts\|users}` | `svc_api`（`20261202_08_data_api_write_policy.xml`）、`ds_external_app`、`ds_app_api_grant`（`dts-dataservice` `20261202_01_app_write_grant.sql`） | `/services/apis`（`ApiServicesPage.tsx`）、`/services/external-apps` | 第三方应用按授权与密级上限调用 4 类内置接口与自定义数据 API，验证 JSON/XML/CSV 三格式中文/空值/特殊字符、受控写入行级防越权及越权拒绝审计。**阶段 1 契约单测全过；阶段 4 待第三方应用实机联调。** |

### 3.8 `2.3.2.8` 数据分析与可视化（★，6 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.8-1` | 指标管理与维护，支持自定义各类指标和指标属性（`PG-129` / `GAP-41`） | `GovernanceIndicatorResource` + `IndicatorService`（支持原子/派生/复合指标口径、血缘依赖、版本对比、发布预览及 **JSONB 自定义扩展属性 `custom_attributes`** 的定义、维护与展示） | `GET/POST/PUT/DELETE /api/governance/indicators*`、`POST /api/governance/indicators/{id}/publish-preview`、`POST /api/internal/indicators/plan` | `gov_indicator_definition`（`20261202_17_indicator_custom_attributes.xml` 新增 `custom_attributes`）、`gov_indicator_version` | `/data-modeling/metrics/atomic`（`MetricsPage.tsx`） | 支持按采购/供应商/财务/项目四类创建维护指标，并可自由增改自定义扩展属性字段与约束。**阶段 1 通过；阶段 4 待甲方确认指标口径验收。** |
| `2.3.2.8-2` | 提供饼图、柱图、折线图、地图等丰富组件与多主题配色（`PG-130` / `GAP-42`） | `dts-analytics` 大屏与卡片组件引擎；内置 ECharts 多类型图表与多套主题配色；**内置 36 套全离线中国/世界/省级 GeoJSON 地图资产（3.4 MB）**，彻底消除公网地图依赖 | `GET /api/screens/**`、静态离线资源 `/assets/geojson/*.json`（36 份） | `analytics_screen`、`analytics_card` | `/bi/screens`（`ScreensPage.tsx`、`ScreenDesignerPage.tsx`）、`public/assets/geojson/`（36 套 GeoJSON） | 在纯离线无外网环境下正常渲染饼/柱/折线/雷达/散点/地理地图及主题切换，不发生地图降级为列表。**阶段 1 通过；阶段 4 待离线环境实测。** |
| `2.3.2.8-3` | 拖拽布局与交互式可视化：高亮/选中事件，钻取/联动/跳转动作，触发器/转换器/定时器逻辑，弹层/显隐/切页交互（`PG-050`～`PG-055` / `GAP-20`） | `dts-analytics` `ScreenResource` + `ScreenPublishedQueryService`（服务端部门行级过滤 `deptCodes`）；前端运行态引擎 `ScreenRuntimeContext.tsx`、`InteractionLayer.tsx`、`dataTransformPipeline.ts` 完整实现 6 类事件/动作/逻辑与组件显隐/带参切页 | `GET/POST/PUT /api/screens/**`、`POST /api/screens/{id}/publish`、`POST /api/screens/{id}/validate-spec` | `analytics_screen`、`analytics_screen_version`、`analytics_screen_dept_migration_record`（`0058`） | `/bi/screens`（`ScreenDesignerPage.tsx`、`ScreenPreviewPage.tsx`、`PublicScreenPage.tsx`） | 在同一正式发布大屏上配置触发器、转换器、定时器、高亮/选中、显隐切换与带参跳页，保存重开并在 Chrome 95 下完整生效且离开页面正确释放定时器。**阶段 1 单测通过；阶段 4 待正式发布屏实机验收。** |
| `2.3.2.8-4` | 可视化素材与模板资源管理，支持选择模板一键复制、修改配置形成个性化看板（`PG-131` / `GAP-43`） | `ScreenTemplateResource`（完整持久化与复制多页大屏 `pages_json`、`carousel_json`、`v2_spec_json` 与模板版本恢复）；`ScreenImageResource`（设计者图片素材库上传、分类、重命名、删除与画布复用） | `GET/POST/PUT/DELETE /api/screen-templates*`、`POST /api/screen-templates/from-screen/{screenId}`、`POST /api/screen-templates/{id}/create-screen`、`GET/POST/PUT/DELETE /api/infra/screen-images*` | `analytics_screen_template`（`0059_screen_template_multipage_spec.xml`）、`infra_screen_image_asset`（`20261202_15_screen_image_asset.xml`） | `/bi/screens`（`TemplateGallery.tsx`、`ScreenImageLibraryModal.tsx`） | 从模板库一键复制多页模板生成新大屏时不丢失多页切页与轮播配置；设计者可在素材库上传、检索、维护并引用自定义图片素材。**阶段 1 通过；阶段 4 待客户模板实测。** |
| `2.3.2.8-5` | 支持多终端展示及多种屏幕自适应方式（大屏、PC、电视等）（`PG-056` / `GAP-44`） | `ScaleAdapter.tsx` + `PreviewScaleControl.tsx` + `runtimeScale.ts`（统一对齐 `ScreenPreviewPage` 与 `PublicScreenPage`，支持 `fit` 等比自适应 / `fill` 铺满 / `stretch` 拉伸三种模式，优先级：用户切换器 > `?scaleMode=` > 大屏配置 > 默认 `fit`） | `/bi/screens/{id}/preview`、`/public/screen/{uuid}` | `analytics_screen`（`scale_mode` 配置） | `ScreenPreviewPage.tsx`、`PublicScreenPage.tsx`、`ScaleAdapter.tsx` | 在约定 PC（1920×1080/1366×768）、大屏（3840×2160/超宽屏）与电视终端分别打开公开发布屏，验证等比缩放、切换控制与交互响应。**阶段 1 组件测试通过；阶段 4 待多终端实机验收。** |
| `2.3.2.8-6` | 支持 Excel、PDF、Word 等多格式报表输出，支持用户自建报表、仪表盘、驾驶舱（`PG-057`～`PG-058` / `GAP-21`） | `ReportFactoryService` + `ReportWordRenderer`（Apache POI-OOXML `.docx`）+ **`ReportPdfRenderer`**（Apache PDFBox + CJK TrueType 中文字体嵌入，支持自建分析卡片、报表工厂报告与大屏服务端 PDF 真图渲染）+ `QueryExportService`（`.xlsx`/`.csv`/`.json`） | `POST /api/card/{cardId}/query/{xlsx\|csv\|json\|docx\|pdf}`、`POST /api/report-factory/generate`、`GET /api/report-factory/runs/{id}/export`、`POST /api/screens/{id}/export-render` | `analytics_report_template`、`analytics_report_run`、`analytics_card`、`analytics_dashboard` | `/bi/report-factory`（`ReportFactoryPage.tsx`）、`CardDetailPage.tsx`、`CardEditorPage.tsx`、`SemanticCardEditorPage.tsx` | 用户自建卡片/报表可一键导出真实 `.xlsx`、`.pdf`、`.docx`，正文、分页、表格与中文显示无乱码且与授权权限一致，兼容甲方 Office 版本。**阶段 1 单测通过；阶段 4 待真机打开验证。** |

### 3.9 `2.3.2.9` 监控和告警（★，1 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.9-1` | 性能监控、错误日志、资源使用、采集任务执行监控与自定义告警规则；运行及接口日志包含时间、源 IP、目标 IP、操作、异常原因、受影响功能六要素（`PG-059`～`PG-060` / `GAP-22`） | `OpsAlertRuleService` + `OpsSystemMonitorService`（按规则 ID 与时间窗口评估性能/错误/资源/采集/备份指标，精准按目标对象过滤并记录确认 `ack`、处置 `resolve` 与恢复；修正服务健康探测端口与内部令牌）；`AuditEntry` + `AuditV2Service` + `AuditIngestResource` + 三处审计过滤器加固防绕过（含未知路由/405/异常） | `GET/POST/PUT/DELETE /api/ops/alert-rules*`、`POST /api/ops/alert-rules/evaluate`、`GET /api/ops/alert-events`、`POST /api/ops/alert-events/{id}/{ack\|resolve}`、`GET /api/ops/metrics/{resources\|performance}`、`GET /api/audit-entries`、`POST /api/audit-events` | `ops_alert_rule`、`ops_alert_event`（`20261202_09_ops_custom_alerts.xml`）；`dts-admin` `audit_entry`（`20261202_01_audit_entry_protocol_elements.xml` 补齐 `target_ip`/`affected_feature`/`error_message`/`http_status`/`duration_ms`） | `/ops/alerts`（`OpsAlertLogPage.tsx`）、`/admin/audit`（`audit-center.tsx`） | 自定义资源/错误/采集告警规则触发后可确认、处置并按规则 ID 自动恢复；抽查成功、401/403、404/405、异常与后台任务日志，六要素 100% 齐全可读。**阶段 1 通过；阶段 4 待实机抽查验收。** |

### 3.10 `2.3.2.10` 安全保密功能（★，2 条）

| 条款编号 | 协议要求摘要（对应 PG / GAP） | 后端服务实现（`v2.2.5 @ ab2ab9163`） | REST 端点 | 数据表 / Liquibase / 配置 | 前端路由与页面组件 | 验收标准与阶段状态 |
|---|---|---|---|---|---|---|
| `2.3.2.10-1` | 参照 `BMB17.1-2024`、`BMB17.2-2024` 机密级应用系统要求设计开发，通过甲方指定机构离线/在线测评与安全检测并整改归零（`PG-061`～`PG-065` / `GAP-23`） | Keycloak `S10` Realm 强制口令复杂度（`length(10)`、大小写/数字/特殊字符、`passwordHistory(5)`、`notUsername`）与防爆破（`bruteForceProtected=true`, `failureFactor=5`, `waitIncrementSeconds=900`, `maxFailureWaitSeconds=1800`）；`KeycloakAdminRestClient` 数值正则全项校验（读回为空 fail-closed 严禁误报合规）；`bin/dts-keycloak-apply-security-policy.sh` 存量加固脚本；三员分立与全通道行列脱敏审计 | `GET/PUT /api/keycloak/realm/security-policy`、`/api/security/baseline`、`/api/audit-entries` | `services/dts-keycloak/realm-dts.json`、`bin/lib/dts-keycloak-realm.sh`、`bin/dts-keycloak-apply-security-policy.sh` | `/admin/users`（`user-management.tsx`）、`/admin/ops-config`（`ops-config.tsx`） | 弱口令被拒绝、连续失败触发锁定且合规账号正常登录；管理端精确核验策略阈值；离线/在线安全与密评报告由甲方指定测评机构出具。**阶段 1 代码与校验矩阵就绪；阶段 3 待存量加固；阶段 4 待指定机构测评出证。** |
| `2.3.2.10-2` | 支持与甲方 PKI/CA 系统兼容，集成基于 USBKey 的用户认证登录管理（`PG-066`） | `PkiChallengeService`、`PkiVerificationService`、`PkiAuthProperties`（随机挑战码防重放 + 客户端 PKCS#7/CMS SignedData 签名 + 按 `signType` 自动路由普密 `RSA/PM` 或商密 `SM2` 验签网关/SDK JAR） | `POST /api/security/pki/challenge`、`POST /api/security/pki/login`（`/pki-session` 链路） | `docs/intergration/pki/pki-auth.md`、`pki-crypto-modes.md` | `/login`（`login-form.tsx` USBKey 登录模式） | 真机插 Key 正常登录、拔 Key 拦截、无效/过期/吊销证书拒绝并完整记录审计日志。**阶段 1 代码链路就绪；阶段 4 待甲方提供真机 USBKey/CA 联调验收。** |

---

## 4. 接口需求规格摘要

平台对外与对内全部接口均遵循“单一外部入口（`dts-dataservice`）+ 内部 State-Pull 服务令牌鉴权（`X-DTS-Service` + `X-DTS-Service-Token`）”架构原则，完整报文契约、错误码、安全守卫与外部联调台账详见 [02-interface-and-integration-spec.md](02-interface-and-integration-spec.md)：

1. **对外开放数据服务接口（`dts-dataservice`）**：
   - `POST /openapi/data/v1/{code}`、`/batch`（JSON/XML/CSV 三格式）、`/write`（双授权开关 + 列白名单 + 行级 `data_level` & 行过滤保护）；
   - `GET /openapi/metadata/v1/assets`（`size <= 200`）、`/assets/{id}/columns`（UUID 严格校验、`maxLevel` 只降不升）；
   - `GET /openapi/dict/v1/codes`、`/codes/{code}/items`（支持 `includeDisabled`）；
   - `GET /openapi/mdm/v1/{ping|depts|users}`（本地主数据只读快照，不因 `dts-platform` 停机中断）。
2. **上游业务与主数据集成接口**：
   - 用友 ERP YonBIP OPM（`erp_yonbip_opm`）、PLM（`plm_http`）、QMIS（`qmis_http`）内置企业级连接器；
   - 一体化平台组织/人员主数据接收网关（`dts-admin` `/api/mdm/*`）与可选独立主数据服务（F6 `dts-mdm` `/api/internal/mdm/v1/*`、`/api/internal/open-mdm/v1/*`）；
   - 门户 SSO 入口（`/api/infra/external-links`）、外部待办写入（`/api/internal/workbench/external-todos`）与需求反馈（`/api/workbench/requirements`）。
3. **内部 State-Pull 服务接口**：
   - 权限与脱敏策略实时拉取：`POST /api/internal/v1/asset-permission/policy`（返回 `applyRls`/`predicates`/`maskedColumns`/`maskingStrategies`/`bypassed`，失败 403/422 fail-closed）；
   - 数据/元数据/字典内部转发：`/api/internal/data-api/v1/**`、`/api/internal/metadata/v1/**`、`/api/internal/dict/v1/**`。

---

## 5. 非功能需求规格（协议 `2.3.3.1`～`2.3.3.5`，共 22 条）

### 5.1 `2.3.3.1` 部署要求（5 条）

| 条款编号 | 标识 | 需求规格描述（对应 PG） | `v2.2.5 @ ab2ab9163` 工程实现与交付载体 | 验收标准与阶段状态 |
|---|---|---|---|---|
| `2.3.3.1-1` | `★` | 在测试环境与正式环境各部署一套（`PG-067`） | 统一使用 `imgversion.conf` + 离线正式交付包在隔离目录 `/data/dts-stack` 部署，双环境配置/数据库/网络严格分离 | 提供两套环境清单、用途、源码 SHA、镜像 Digest 与验收签字。**阶段 4 PENDING（待甲方双环境到位）。** |
| `2.3.3.1-2` | `△` | 提供一键化运维部署脚本（`PG-132`） | `init.sh`、`bin/dts-upgrade-lite`、`bin/dts-upgrade-rollback`、`bin/dts-backup`、`bin/dts-keycloak-apply-security-policy.sh`、`bin/dts-ha-check.sh` | 在离线环境执行脚本完成安装、健康检查与一键回滚。**阶段 1 脚本完备；阶段 3–4 待实机演练。** |
| `2.3.3.1-3` | `★` | 提供详细部署手册（`PG-068` / `2.4.1-9`） | [03-deployment-ops-backup-and-migration.md](03-deployment-ops-backup-and-migration.md) + `docs/release/v2.2.3/offline-upgrade-guide-kylin-kunpeng.md` | 涵盖环境准备、离线安装、初始化、升级、检查、备份与回滚并经操作验证评审签收。**阶段 1 底稿已交付；阶段 4 待定稿签收。** |
| `2.3.3.1-4` | `△` | 记录部署技术问题及解决方案形成问题库（`PG-069`） | [16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md)（索引见 [03-deployment-ops-backup-and-migration.md](03-deployment-ops-backup-and-migration.md) §7） | 按适用版本、根因、处理步骤、验证结果持续归档形成可检索问题库。**阶段 1 真实闭环问题库（`KB-001`～`KB-016`）已建档；阶段 3–4 持续补充。** |
| `2.3.3.1-5` | `△` | 更新部署须提供《影响范围说明》并先测试后正式发布（`PG-070`） | [03-deployment-ops-backup-and-migration.md](03-deployment-ops-backup-and-migration.md) 发布流程与台账 + [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md) | 每次正式升级归档影响说明、测试环境回归结论、批准单与包校验和。**阶段 1 模板就绪；阶段 3–4 按实单归档。** |

### 5.2 `2.3.3.2` 兼容性要求（★，4 条）

| 条款编号 | 标识 | 需求规格描述（对应 PG / GAP） | `v2.2.5 @ ab2ab9163` 工程实现与兼容边界 | 验收标准与阶段状态 |
|---|---|---|---|---|
| `2.3.3.2-1` | `★` | 服务端适配信创 CPU、操作系统（`PG-071`） | 全栈容器镜像面向 `linux/arm64`（鲲鹏）构建，适配银河麒麟 V10 / openEuler 22.03 | 在甲方指定的国家安全测评版本信创 CPU/OS 实机完成部署与核心场景回归。**阶段 2–4 PENDING。** |
| `2.3.3.2-2` | `★` | 客户端支持信创 OS、Windows 及 360 极速（78+）/奇安信浏览器（`PG-072`） | `dts-platform-webapp` / `dts-admin-webapp` 遵循 Chrome 95/ES2019 编码红线与 Vite legacy 构建，无外网 CDN 依赖，内置 36 套离线 GeoJSON | 在统信 UOS/麒麟桌面/Windows 下使用 360 极速（78+）与奇安信浏览器回归登录、菜单、建模、填报、大屏交互及导出。**阶段 1 构建兼容就绪；阶段 4 待终端回归。** |
| `2.3.3.2-3` | `★` | 服务端适配信创数据库；支持达梦、Oracle、MySQL、SQL Server 等多库接入和分析（`PG-073`～`PG-074` / `GAP-24`） | 详查见 [06-xinchuang-db-and-cluster-decision.md](06-xinchuang-db-and-cluster-decision.md)：代码侧已完成 `ConnectorRegistryService`、`IncrementalWatermarkSql`、`AirflowDagService` 多驱动挂载、`SqlDialectHelper` 7 库方言支持与全仓 623 份 Liquibase PG 依赖量化扫描 | ① 运行库选型（维持 PG 17.6 走 `PG-142` 或锁定 KingbaseES/openGauss）须甲方书面确认；② 商业驱动 JAR 补齐后对达梦/Oracle/MySQL/SQL Server 逐库实测采集→建模→分析闭环。**阶段 1 代码与评估就绪；阶段 4 待甲方决策与实库验收。** |
| `2.3.3.2-4` | `★` | 采用 B/S 架构与 Java 开发（`PG-133`） | 后端 6 服务统一采用 Java 21 + Spring Boot 3 + Liquibase；前端 React 18 + TypeScript 浏览器访问 | 核验源码与架构设计文档一致。**阶段 1 已满足；阶段 4 随设计方案评审确认。** |

### 5.3 `2.3.3.3` 易用性与可维护性（7 条）

| 条款编号 | 标识 | 需求规格描述（对应 PG / GAP） | `v2.2.5 @ ab2ab9163` 工程实现 | 验收标准与阶段状态 |
|---|---|---|---|---|
| `2.3.3.3-1` | `△` | 遵循业界公认 BI 技术标准与规范（`PG-075` / `GAP-25`） | 遵循 ISO/IEC 9075 (SQL:2016)、OpenAPI 3.0、OAuth2/OIDC、RFC 4180 (CSV)、OOXML/PDF 1.7、ECharts/GeoJSON RFC 7946、Chrome 95/ES2019、BMB17.1/17.2-2024，对照表见 [06-xinchuang-db-and-cluster-decision.md](06-xinchuang-db-and-cluster-decision.md) §3 | 甲方书面认可适用标准清单与验证方式。**阶段 1 对照表就绪；阶段 4 待甲方确认。** |
| `2.3.3.3-2` | `△` | 友好界面与详尽用户手册、技术文档、在线帮助（`PG-076`～`PG-077`） | [04-user-and-training-manual.md](04-user-and-training-manual.md) + 产品内置在线帮助中心 `/settings/help`（`source/dts-platform-webapp/src/features/help-center/HelpCenterPage.tsx`、`helpTopics.ts` 覆盖 **23 项**业务与运维帮助主题，含 v2.2.5 全部新增能力） | 页面内可按权限直达对应帮助主题，手册与正式交付界面逐页一致。**阶段 1 帮助内容与测试通过；阶段 4 待实机截图补全与评审。** |
| `2.3.3.3-3` | `△` | 自动化运维工具与技术手段（`PG-134`） | 运维告警与资源/性能监控中心（`/ops/alerts`）、一键部署/升级/回滚/增量备份/HA 合规校验脚本套件 | 实机演示自动巡检、告警闭环、自动备份与故障恢复。**阶段 1 就绪；阶段 3–4 待演练取证。** |
| `2.3.3.3-4` | `★` | 无需编程通过界面配置数据模型、工作流和权限（`PG-078`） | 建模工作台图形化拖拽加工（13 类组件）、自定义填报表单配置、规则可视化配置、角色/目录/行列/8 类动作矩阵配置界面 | 由业务/治理人员仅通过界面完成模型、审批流与权限配置并执行通过，不依赖临时代码补丁。**阶段 1 就绪；阶段 4 待业务实操验收。** |
| `2.3.3.3-5` | `△` | 良好可扩展性，支持后续升级扩展（`PG-135`） | State-Pull 模块解耦、Liquibase 幂等版本演进、可插拔连接器注册中心（`ConnectorRegistryService`）、可选独立 F6 `dts-mdm` 模块 | 随跨版本交付包验证平滑兼容升级与扩展模块挂载。**阶段 1 就绪；阶段 3–4 待升级验证。** |
| `2.3.3.3-6` | `△` | 多节点集群高可用与容错（`PG-079` / `GAP-26`） | 新增 `docker-compose.ha.yml`（4 个无状态服务默认 `replicas: ${DTS_HA_REPLICAS:-2}` + Traefik 主动健康检查自动摘除故障实例；`dts-platform` 按 R3-08 决策 A 保持单实例）与 `./bin/dts-ha-check.sh --config-only/--live`；多机全栈方案见 [06-xinchuang-db-and-cluster-decision.md](06-xinchuang-db-and-cluster-decision.md) §4 | ① `--config-only` 配置校验在阶段 1 已通过；② 若现场单机走 `PG-142` 书面确认单节点交付，若多机提供硬件则执行 `--live` 故障切换实测。**阶段 4 PENDING。** |
| `2.3.3.3-7` | `△` | 多节点负载均衡与高并发稳定性（`PG-080` / `GAP-27`） | Traefik v3.5.2 无状态轮询负载均衡（支持可选 sticky cookie）、活跃健康检查（10s 间隔 / 3s 超时）与 `./bin/dts-ha-check.sh --live` 实时上游核验 | 多实例环境下验证流量分发、单实例故障自动摘除及恢复稳定性。**阶段 1 配置校验通过；阶段 4 待多机实测或 `PG-142` 确认。** |

### 5.4 `2.3.3.4` 性能要求（★，3 条）

| 条款编号 | 标识 | 性能指标规格（对应 PG / GAP） | 架构保障与可执行压测工具 | 验收门禁与阶段状态 |
|---|---|---|---|---|
| `2.3.3.4-1` | `★` | 不限制用户数；支持同时在线用户 ≥ 1,000；支持并发用户 ≥ 200（`PG-081`） | 源码与 Keycloak 无用户数 License 硬限制；JWT 无状态认证 + HikariCP 连接池 + Caffeine 本地缓存 | 核验无用户数上限；1,000 活跃会话 + 200 并发持续 ≥ 15 分钟，错误率 < 0.5%，无 OOM/连接池耗尽。**阶段 1 压测方案就绪；阶段 4 待鲲鹏实机压测。** |
| `2.3.3.4-2` | `★` | 单表查询响应 ≤ 3s；复杂查询响应 ≤ 6s（排除文件传输、大模型运算等资源密集场景）（`PG-082`） | PostgreSQL 17.6 索引与预聚合 DWS/ADS 分层 + `dts-analytics` 查询结果缓存 + [scripts/benchmark-dts-api.sh](scripts/benchmark-dts-api.sh) `--scenario bi` | ≥ 10 万行明细 / ≥ 50 万行大表下 P95 响应：单表 ≤ 3,000ms、复杂关联聚合 ≤ 6,000ms。**阶段 1 脚本就绪；阶段 4 待鲲鹏实机压测。** |
| `2.3.3.4-3` | `★` | 常用核心功能及接口并发量 ≥ 500 QPS（`PG-083` / `GAP-45`） | [07-performance-benchmark-plan-and-scripts.md](07-performance-benchmark-plan-and-scripts.md) + [scripts/benchmark-dts-api.sh](scripts/benchmark-dts-api.sh)（内置 `mixed_core` 混合核心业务接口 5 分钟稳态 ≥ 500 QPS 自动门禁，严禁以单一 `/ping` 代替） | 混合核心业务接口（OpenAPI 数据/元数据/字典 + BI 核心 KPI）持续 5 分钟稳态吞吐 ≥ 500 QPS、错误率 < 1%。**阶段 1 脚本通过 `bash -n`；阶段 4 待鲲鹏实机压测。** |

### 5.5 `2.3.3.5` 测试要求（△，3 条）

| 条款编号 | 标识 | 测试规格要求（对应 PG） | 工程测试资产与证据基线 | 验收标准与阶段状态 |
|---|---|---|---|---|
| `2.3.3.5-1` | `△` | 制定完备测试计划并完成覆盖功能、性能、接口的内部测试报告（`PG-084` / `2.4.1-7`） | [14-internal-test-plan-and-report.md](14-internal-test-plan-and-report.md)（汇总阶段 1 Maven JUnit 5/Mockito/PostgreSQL IT + Vitest 前端单元与契约测试实证）+ [07-performance-benchmark-plan-and-scripts.md](07-performance-benchmark-plan-and-scripts.md) + [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md) | 汇总完整测试计划、需求-用例追踪矩阵、正式包版本、原始日志与评审报告。**阶段 1 单测通过；阶段 4 待整栈测试报告定稿。** |
| `2.3.3.5-2` | `△` | 覆盖压力测试及异常/故障场景测试（`PG-085`） | [07-performance-benchmark-plan-and-scripts.md](07-performance-benchmark-plan-and-scripts.md) §4 `ABN-01`～`ABN-06` 异常故障测试矩阵（畸形输入、越权、限流、依赖降级、中断重跑、备份兜底） | 全部异常场景返回确定性错误码与六要素审计，无脏数据与敏感泄露。**阶段 1 单测覆盖；阶段 4 待实机取证。** |
| `2.3.3.5-3` | `△` | 重要 BUG 追踪台账与回归测试用例固化（`PG-086`） | [14-internal-test-plan-and-report.md](14-internal-test-plan-and-report.md) §4 + [16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md) + [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md) §3 BUG 回归台账 + 仓库 `*.test.ts` / `*ContractTest.java` 回归测试集 | 重要缺陷逐项关联修复 SHA、正式包及回归用例结论，验收前归零。**阶段 1 已建立；阶段 4 随终验归零。** |

---

## 6. 业务域治理成果与正式交付物需求（协议 `2.3.1.2` / `2.4.1` / `2.4.2`）

1. **项目管理与采购两业务域治理成果（`PG-100`～`PG-105`, `PG-140`）**：
   - **项目管理域（PJM）**：已完成数仓分层、权限改造（F3 PJM r8 ZIP 及 `PjmR8DeliveryPackageContractTest`）与多份领导驾驶舱；待与甲方真实源及权威部门目录对账验收。
   - **采购业务域（Procurement）**：已在 `worklog/v2.2.4/s10/datagovernance/` 产出主题规划、数据标准、指标标准、ODS 采集模板、质量规则集（`procurement-quality-rules.json` + `ProcurementGovernanceAssetsContractTest`）、3 份 BI 驾驶舱及隔离 PG 17.6 + dbt 1.10.0 构建验证通过的离线交付包 `procurement-dbt-model-20261202-r1-integrated.zip`（12 模型 / 3 外部源 / 46 dbt 测试全过 / 二次全量构建零漂移，已注册 `delivery-manifest.json`）；**阶段 4 待甲方定版采购域范围并用真实源数据三方对账签收**。
2. **表一 5 项实施成果（`2.4.1-表一-1`～`5`）**：四类数据标准元模型平台化展示（`PG-098`）与 ≥3 个主数据实例文档（`PG-099`，见独立交付文档 [12-data-standard-system-and-mdm-instances.md](12-data-standard-system-and-mdm-instances.md) 及 [04-user-and-training-manual.md](04-user-and-training-manual.md) §5）、采购/供应商/财务/项目管理四类指标标准平台展示（`PG-100`～`PG-103`）、数仓分层逻辑与物理模型（`PG-104`）、甲方指定领导驾驶舱（`PG-105`）。
3. **16 份正式交付文档与双套软件介质（覆盖协议 `2.4.1-1`～`12` 及专项交付文档，`2.4.2-1`）**：完整索引与当前底稿定位见 [README.md](README.md) §1～§2、[09-project-delivery-manifest.md](09-project-delivery-manifest.md)、[12-data-standard-system-and-mdm-instances.md](12-data-standard-system-and-mdm-instances.md)、[14-internal-test-plan-and-report.md](14-internal-test-plan-and-report.md)、[15-three-admins-ops-and-security-manual.md](15-three-admins-ops-and-security-manual.md)、[16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md) 与 [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md)。

---

## 7. 需求双向追溯与四阶段验证状态汇总

| 需求域 | 条款数 | 对应 PG 范围 | 阶段 1（源码与本机验证） | 阶段 2（ARM64 正式包） | 阶段 3（容器部署） | 阶段 4（真机联调/压测/签收） |
|---|---|---|---|---|---|---|
| 门户能力（`2.1.1-2`） | 4 项 | `PG-136`～`PG-139` | **PASS**（SSO 入口/外部待办/需求反馈/报表通知均已收口并单测通过） | PENDING | PENDING | PENDING（待外部 SSO/待办联调与页面验收） |
| 数据规划（`2.3.2.1`） | 2 条 | `PG-001`～`PG-004` | **PASS**（多层级主题域 + 附件魔数校验/并发审批 + 标准导入） | PENDING | PENDING | PENDING |
| 数据采集与加工（`2.3.2.2`） | 8 条 | `PG-005`～`PG-030`, `PG-120` | **PASS**（多源/实时/Upsert+SSL/填报/13 组件/沙箱脚本/跨库引导/规则清洗） | PENDING | PENDING | PENDING（待真实源对账与跨库口径确认） |
| 数据存储（`2.3.2.3`） | 3 条 | `PG-031`, `PG-121`～`PG-122` | **PASS**（分层模型 + 原生 JSONB + 非结构化资产库） | PENDING | PENDING | PENDING |
| 数据管理（`2.3.2.4`） | 6 条 | `PG-032`～`PG-037`, `PG-123`～`PG-125` | **PASS**（Excel 标准导入/SQL 下推目录/标签/元模型与暂存审批/严控生命周期与销毁） | PENDING | PENDING | PENDING |
| 数据安全（`2.3.2.5`） | 3 条 | `PG-038`～`PG-043` | **PASS**（6 通道统一行列脱敏/敏感值扫描与批量脱敏/定时全量增量备份与隔离恢复） | PENDING | PENDING | PENDING |
| 数据质量（`2.3.2.6`） | 4 条 | `PG-044`～`PG-045`, `PG-126`～`PG-127` | **PASS**（标准联动无截断/恢复消警/非维护者责任人闭环处理） | PENDING | PENDING | PENDING |
| 数据服务（`2.3.2.7`） | 2 条 | `PG-046`～`PG-049`, `PG-128` | **PASS**（即席查询 + OpenAPI 4 类内置接口/三格式/行级受控写） | PENDING | PENDING | PENDING（待第三方应用联调） |
| 数据分析与可视化（`2.3.2.8`） | 6 条 | `PG-050`～`PG-058`, `PG-129`～`PG-131` | **PASS**（自定义指标属性/36 离线地图/6 类交互/多页模板与素材库/多端缩放/Word-Excel-PDF） | PENDING | PENDING | PENDING（待多端与 Chrome 95/360/奇安信验收） |
| 监控与告警（`2.3.2.9`） | 1 条 | `PG-059`～`PG-060` | **PASS**（自定义告警闭环 + 协议六要素审计加固） | PENDING | PENDING | PENDING |
| 安全保密（`2.3.2.10`） | 2 条 | `PG-061`～`PG-066` | **PASS**（Keycloak 强校验 + PKI 验签链路 + 控制项映射矩阵） | PENDING | PENDING（待加固存量 Realm） | PENDING（待 USBKey 真机与第三方测评） |
| 非功能与测试（`2.3.3.1`～`2.3.3.5`） | 22 条 | `PG-067`～`PG-086`, `PG-132`～`PG-135` | **PASS**（多库方言/在线帮助 23 主题/HA 校验 `--config-only`/压测套件 `mixed_core`） | PENDING | PENDING | PENDING（待信创库与集群决策、实机压测与回归） |

> 完整 144 项 PG/Jira 细粒度追溯清单见：[protocol-gap-task-matrix.csv](../../worklog/v2.2.5/sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/assets/protocol-gap-task-matrix.csv)。
