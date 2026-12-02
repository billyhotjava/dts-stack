# DTS 数据管理平台 v2.2.5 数据管理制度与流程体系文件

## 1. 文档控制信息、编制依据与治理组织架构

### 1.1 文档控制信息

| 属性项 | 内容 |
|---|---|
| 文档编号 | `S10-DTS-V225-DOC-11` |
| 文档名称 | DTS 数据管理平台 v2.2.5 数据管理制度与流程体系文件（九大管理办法与审批流程汇编） |
| 对应技术协议条款 | `2.4.1-3`（PDF p.13，★实质性）、`2.3.1.1-1`（PDF p.3，★实质性：九类数据管理制度及流程）、`2.1.2`（治理制度与流程落地） |
| 对应内部跟踪编号 | `T083` / `T010` / `PG-091` / `S10DC-337` |
| 合规与参考基线 | `BMB17.1-2024` / `BMB17.2-2024`（涉密信息系统分级保护要求）、信息安全等级保护三级规范、商用密码应用安全性评估要求 |
| 对应平台版本与源码基线 | `v2.2.5`（Git 分支 `v2.2.5`，源码基线 `b226dfb35`） |
| 编制日期与当前状态 | `2026-12-03` / `v2.2.5-R5 正式送审工程稿（阶段 1 制度正文与平台 API 映射已完成；甲方评审发文与受控发布为 PENDING）` |

### 1.2 总则与适用范围

1. **制定目的**：建立覆盖研究所数据全生命周期的制度约束、岗位权责与刚性审批闭环，确保项目管理、采购业务及协同财务、质量、设备、专利等全业务域数据“来源可溯、标准统一、质量受控、安全保密、合规共享、有序消亡”。
2. **适用范围**：适用于所内使用 DTS 数据管理平台的全部业务处室、科研研究室、信息中心开发治理团队、三员管理员以及经批准接入平台的外部业务系统与第三方消费应用。
3. **制度刚性落地原则**：本体系全部关键审批控制点均在 `DTS v2.2.5` 平台中通过默认严格审批模式（`GovernanceProperties`）、默认质量门禁（`ModelPublicationQualityReconciler`）、三员分立互斥与六要素集中审计强制执行，严禁通过直接修改数据库或绕过流程审批操作生产受管资产。

### 1.3 数据治理组织架构与 RACI 权责矩阵

| 组织层级 | 组成人员 | 核心管理职责 |
|---|---|---|
| **数据治理委员会（决策层）** | 分管所领导、保密办负责人、信息中心主任、核心业务处室负责人 | 审定全所数据战略、数据管理制度、重大标准争议与跨部门数据共享裁决 |
| **数据治理办公室 / 信息中心（统筹与执行层）** | 数据架构师、数据标准管理员、元数据管理员、质量管理员、主数据管理员、建模工程师 | 组织制度标准落地、数仓建模、元数据与质量巡检、指标技术口径审核与开放接口运维 |
| **归口业务部门（数据责任层）** | 项目管理部、物资采购部、财务处、质量部、设备处、科研部门数据责任人 | 提出数据需求、审定业务标准与指标口径、执行数据填报、落实质量异常整改与业务审批 |
| **三员与安全审计团队（监督保障层）** | 系统管理员（`SYSADMIN`）、安全保密员（`AUTHADMIN`）、安全审计员（`AUDITADMIN`） | 严格遵循三员分立互斥原则，分别负责系统运维与账号建管、密级/权限/脱敏/生命周期安全审批、六要素审计监督 |

### 1.4 九类管理制度与 DTS v2.2.5 平台落地总览

| 编号 | 管理办法名称 | 核心门禁控制点 | 平台前端菜单入口 | 对应核心后端 REST API / 服务（`b226dfb35` 核验） |
|---|---|---|---|---|
| 第一章 | [数据标准管理办法](#2-第一章数据标准管理办法) | 附件上传/替换/删除强制审批 + 替换并发互斥锁（`uk_std_att_pending_replace`） | `/data-modeling/standards/fields` | `ModelingResource` (`/api/modeling/standards/**`)、`StandardPackageResource`、`MetadataStandardResource`、`GovernanceReferenceCodeResource` |
| 第二章 | [数据模型管理办法](#3-第二章数据模型管理办法) | 三级主题域规划 + 模型质量门禁发布 + 部分失败精确重试 + 版本回滚 | `/data-architecture`、`/data-modeling/dimensions/workbench` | `SubjectDomainResource` (`/api/modeling/subject-domains/**`)、`ModelReleaseCandidateResource`、`ModelLifecycleResource`、`ModelVersionGraphResource` |
| 第三章 | [元数据管理办法](#4-第三章元数据管理办法) | 自定义元模型 5 表维护 + 采集变更暂存审批 + 端到端血缘影响分析 | `/catalog/metadata-management`、`/catalog/search` | `CatalogMetamodelResource` (`/api/catalog/metamodel/**`)、`MetadataStagingApprovalResource` (`/api/catalog/metadata-approvals/**`)、`CatalogLineageResource`、`UnstructuredAssetResource` |
| 第四章 | [主数据管理办法](#5-第四章主数据管理办法) | 单一权威源 + 全平台 `dept_code` 统一 + 变更游标同步 + 离职/停用不可逆防护 | `/admin/users`、主数据同步与部门统一治理页 | `MdmGatewayResource` (`/api/mdm/**`)、`PersonnelMasterResource`、`DeptCodeUnificationResource`；可选 `dts-mdm` (`/api/internal/mdm/v1/**`) |
| 第五章 | [指标数据管理办法](#6-第五章指标数据管理办法) | 口径双审 + 自定义扩展属性 + 分子分母留存 + 血缘追溯 + 版本对比回滚 | `/data-modeling/metrics/atomic` | `GovernanceIndicatorResource` (`/api/governance/indicators/**`)、`GovernanceIndicatorTemplateImportResource`、`GovernanceIndicatorDependencyResource` |
| 第六章 | [数据质量管理办法](#7-第六章数据质量管理办法) | 标准版本漂移自动同步 + 全量无 `LIMIT` 核查 + 自动派单消警 + 受控清洗预览执行 | `/governance/rules/catalog`、`/governance/rules/monitors`、`/governance/quality` | `QualityRuleStandardSyncResource` (`/api/governance/quality/rules/**`)、`GovernanceResource` (`/api/governance/quality/**`, `/api/governance/issues/**`) |
| 第七章 | [数据安全管理办法](#8-第七章数据安全管理办法) | BMB17 分级保护 + 三员分立 + 6 通道统一行列脱敏 + 敏感扫描/批量脱敏 + Keycloak 强基线 + 备份隔离恢复 | `/security/data-security`、`/admin/users`、`/admin/audit` | `AssetActionPolicyResource`、`SecuritySensitiveResource`、`SecurityMaskingJobResource`、`SecurityBackupRecoveryResource`、`KeycloakApiResource`、`AuditEntryResource` |
| 第八章 | [数据集成与共享管理办法](#9-第八章数据集成与共享管理办法) | 多源入受管 ODS + 填报快照隔离 + OpenAPI 四级管道与双白名单受控写 + SSO/待办集成 | `/foundation/data-sources/*`、`/foundation/data-sources/filling`、`/services/apis` | `FileUploadResource`、`MqIngestionResource`、`RealtimeIngestionResource`、`YonbipOpmCredentialResource`、`DataFillingResource`、`ApiServicesResource`、`dts-dataservice` (`/openapi/**`) |
| 第九章 | [数据生命周期管理办法](#10-第九章数据生命周期管理办法) | 创建→存储→使用→共享→归档→临时销毁（可还原防覆写）→永久销毁（强制销毁证明）+ 容量统计 | `/catalog/assets`（生命周期工作台抽屉） | `CatalogLifecycleRequestResource` (`/api/catalog/lifecycle/requests/**`)、`CatalogLifecycleGovernanceResource` (`/api/catalog/lifecycle/governance/**`)、`CatalogGovernanceWorkbenchResource` |

### 1.5 跨制度统一受控审批流转总图

```mermaid
flowchart TD
    A["业务/治理人员发起申请 (草稿/暂存态)"] --> B{"前置技术与完整性自检"}
    B -- 不通过 --> A
    B -- 通过 --> C["进入待审队列 (PENDING)，原线上生效版本不受影响"]
    C --> D["归口业务/数据治理审核人复核"]
    D -- 驳回/退回修改 --> E["记录驳回意见并写入六要素审计日志"]
    E --> A
    D -- 审核通过 --> F{"是否涉及涉密/脱敏/共享/销毁?"}
    F -- 是 --> G["安全保密员 AUTHADMIN 复核签批"]
    G -- 驳回 --> E
    G -- 批准 --> H["生效发布 / 受控执行 + State-Pull 刷新统计与通知"]
    F -- 否 --> H
    H --> I["留存受控版本快照 / 销毁证明 / 六要素审计备查"]
```

---

## 2. 第一章：数据标准管理办法

### 2.1 总则与管理对象
- **管理范围**：覆盖基础数据元素标准、元数据标准、参考代码字典（枚举码表）、标准内容包及配套制度标准规范文档附件（支持 `.doc`、`.docx`、`.pdf`、`.xlsx` 格式）。
- **核心原则**：凡纳入所级数仓和共享接口的核心字段，必须优先引用已发布数据标准；严禁业务系统或模型私自发明冲突枚举编码。

### 2.2 岗位职责
- **数据标准管理员**：负责标准草案编制、原生 Excel/CSV 模板批量导入、标准版本维护、标准包发布与回滚管理。
- **归口业务负责人**：负责本业务域字段定义、值域口径与制度附件内容准确性审核。
- **标准审批人**：负责标准发布及制度附件上传、替换、删除申请的最终审批签发。

### 2.3 管理细则与强制控制红线
1. **原生模板导入规范**：批量维护数据标准与参考代码时，须下载平台标准模板（`.xlsx`/`.xls`/`.csv`），经 `import/preview` 校验通过后再 `import/apply` 生效，每次导入自动记录批次 `runId` 支持受控回滚。
2. **制度与标准附件全周期审批（含 DOC/DOCX/PDF）**：
   - 上传文件强制执行文件头魔数校验与安全密级标定；
   - 新增上传、替换更新、申请删除的制度标准附件必须先进入待审态（`PENDING` / `PENDING_REPLACE` / `PENDING_DELETE`），**待审附件对普通业务用户默认完全不可见**，线上仍持续展示当前已生效版本；
   - 发起人可在审批前主动撤回申请（`withdraw`），审批人驳回须填写明确意见且不破坏当前生效附件。
3. **附件替换互斥并发控制（防竞态覆盖）**：
   - 针对同一生效附件，系统通过数据库部分唯一索引 `uk_std_att_pending_replace`（`ON data_standard_attachment(supersedes_attachment_id) WHERE approval_status = 'PENDING_REPLACE'`）叠加服务端悲观行锁强制实施替换互斥；
   - 存在未办结替换单时，严禁并发提交第二份替换申请，杜绝审批错乱与版本覆盖。
4. **标准变更向下游传导**：数据标准版本升级后，须在 1 个工作日内通过“标准—质量规则同步”检查关联质量规则漂移并完成同步。

### 2.4 审批流程与办理时限
1. **标准新建/变更**：起草 → 模板校验 → 归口业务复核（2 工作日）→ 标准审批人发布生效（1 工作日）→ 触发质量规则漂移通知。
2. **制度附件上传/替换/删除**：上传/发起替换或删除请求 → 进入待审队列 → 审批人核对文件完整性、密级与正文版本（2 工作日）→ 批准后原子切换生效状态并留痕，或驳回/撤回闭环。

### 2.5 DTS v2.2.5 平台功能与 API 落地映射
- **前端界面**：`/data-modeling/standards/fields`（`StandardsPage`）、元数据标准与参考代码维护页（`ElementsPage`、`MetadataStandardImportModal`）。
- **核心后端接口与表**：
  - `GET/POST/PUT /api/modeling/standards`、`POST /api/modeling/standards/import`、`GET /api/modeling/standards/template.xlsx`、`POST /api/modeling/standards/{id}/archive`（`ModelingResource`）；
  - `POST /api/modeling/standards/{id}/attachments`、`GET /api/modeling/standards/attachments/pending`、`POST /api/modeling/standards/{id}/attachments/{attachmentId}/{approve,reject,withdraw,delete-request}`（`DataStandardAttachmentService`、`data_standard_attachment`、`20261202_01` & `20261202_12`）；
  - `POST /api/modeling/standard-packages/import/{preview,apply}`、`POST /api/modeling/standard-packages/runs/{runId}/rollback`（`StandardPackageResource`）；
  - `POST /api/modeling/metadata-standards/import`（`MetadataStandardResource`）；`POST /api/governance/reference-codes/{codeTypeId}/items/import/{preview,apply}`（`GovernanceReferenceCodeResource`）。

---

## 3. 第二章：数据模型管理办法

### 3.1 总则与管理对象
- **管理范围**：覆盖业务分类、数据域、数据集市、多级主题域、数仓五层逻辑与物理模型（ODS → STG → DWD/DIM → DWS → ADS）、12 组件图形化加工流水线、脚本加工任务及离线 dbt 模型交付包。

### 3.2 岗位职责
- **数据架构师**：负责业务分类、数据域、数据集市与多级主题域规划审批，评审跨层依赖合理性与标准符合度。
- **建模开发工程师**：负责 STM 映射编写、物理模型/dbt SQL 开发、图形化编排或脚本调试及自测预检。
- **建模发布审批人**：负责模型发布候选核验、质量门禁复核、正式发布及异常回滚审批。

### 3.3 管理细则与强制控制红线
1. **主题域多级层级规划**：统一遵循 `SUBJECT_DOMAIN`（主题域）→ `BUSINESS_OBJECT`（业务对象）→ `ANALYSIS_SUBJECT`（分析主题）三级结构（`modeling_subject_domain.parent_id` + `node_type`），须经 `confirm` 确认生效后方可挂载正式模型，停用走 `retire` 保留历史追溯。
2. **分层与编码强制规范**：
   - ODS 层必须使用统一受管目标表及 `_dts_*` 技术列；
   - DIM/DWD 层必须遵守 `dim-code-design`（枚举用大写 ASCII 稳定码）且强制保留 `resp_dept_code`；
   - DWS/ADS 层凡含比率/均分指标必须保留原始分子分母列；
   - 严禁模型引用未授权跨库源，由 `ModelExecutionTargetSourceFence` 执行源表围栏检查。
3. **图形化加工与脚本真实执行**：图形画布统一采用 12 类标准组件（含 `SORT` 排序与 `SPLIT` 拆分）；脚本工作室在受控沙箱中真实执行并强制留存超时、退出码与运行日志，禁止无记录的线上手工改表。
4. **评审、质量门禁发布与版本回滚**：
   - 模型发布必须先通过结构预检（`preflight`）、依赖拓扑校验及默认开启的质量门禁（`ModelPublicationQualityReconciler`）；
   - 批量发布时严格区分全量 `PUBLISHED` 与部分成功 `PARTIAL`，失败项自动留存原因支持单点重跑重试；
   - 重大结构变更或发布异常时，依据 `ModelVersionGraphResource` 版本谱系与 `ModelDefinitionRestoreResource` 执行受控版本回滚；
   - 永久删除任何模型前，必须先通过关联调度任务、下游血缘与运行记录影响预检，存在未解绑依赖时系统硬拦截。

### 3.4 审批流程与办理时限
- **架构主题规划**：架构师起草多级主题树 → 业务部门确认边界（2 工作日）→ 架构确认生效（`confirm`）。
- **模型发布与变更**：建模工程师提交发布候选 → 自动结构构建与质量门禁校验 → 架构师/发布审批人复核（1 工作日）→ 审批发布并同步资产目录；如上线异常，经发布审批人批准在 30 分钟内触发版本回滚。

### 3.5 DTS v2.2.5 平台功能与 API 落地映射
- **前端界面**：`/data-architecture?view=subjects`（`PlanningPage`）、`/data-modeling/dimensions/workbench`（`ModelingWorkbenchPage`）、`/explore/etl/scripts`。
- **核心后端接口与表**：
  - `GET /api/modeling/subject-domains/tree`、`PUT /{id}`、`POST /{id}/{confirm,retire}`（`SubjectDomainResource`、`modeling_subject_domain`、`20261202_18`）；
  - `POST /api/modeling/plans/{planId}/release-candidates/{preflight,structure-builds,checks}`、`GET /workspace`、`GET /{candidateId}/quality-context`（`ModelReleaseCandidateResource`）；
  - `ModelLifecycleResource`（`/api/modeling/model-specs/**`）、`ModelTransformPipelineResource`、`ScriptStudioResource`、`ModelVersionGraphResource`、`ModelDefinitionRestoreResource`。

---

## 4. 第三章：元数据管理办法

### 4.1 总则与管理对象
- **管理范围**：覆盖全平台技术元数据（库/模式/表/字段/索引）、业务元数据（业务术语、归属域、指标关联、密级与部门归属）、操作元数据（采集批次、调度耗时、质量评分）、端到端数据血缘及非结构化文件资产元数据。

### 4.2 岗位职责
- **元数据管理员**：负责自定义元模型维护、定时/手工元数据采集任务配置、暂存差异比对及血缘巡检。
- **元数据审批人**：负责元数据采集变更暂存单审核发布或驳回，确保资产目录权威准确。
- **资产归属部门**：负责核对本部门资产业务描述、非结构化文件密级与业务标签。

### 4.3 管理细则与强制控制红线
1. **自定义元模型受控维护**：
   - 平台内置 7 类核心元模型（`DATABASE`、`SCHEMA`、`TABLE`、`COLUMN`、`REPORT`、`API`、`INDICATOR`），存储于 `catalog_metamodel_type`；
   - 业务需要扩展元模型类型、自定义扩展属性或资产间关系类型时，须经数据治理办公室评审后在「元模型管理」登记维护（涉及 5 张注册表：`catalog_metamodel_type`、`catalog_metamodel_attribute`、`catalog_metamodel_relation`、`catalog_asset_custom_attr_value`、`catalog_asset_relation_instance`），内置核心元模型禁止删除。
2. **元数据采集暂存审批（严禁直写覆盖）**：
   - 无论是手工触发还是 Airflow/OpenMetadata 调度采集的库表结构新增、字段变更或删除差异，均须先写入暂存区 `catalog_metadata_staging`；
   - 经元数据审批人比对变更差异并批准（`approve`）后方可合入正式资产目录；驳回（`reject`）时原线上目录保持不变并完整留痕。
3. **端到端血缘采集与变更影响分析**：
   - 采集任务（Addax/Kafka/填报）、数仓模型（dbt/图形加工）、指标与 BI 驾驶舱须保持血缘链路连续；
   - 上游源表或公共层表结构变更前，**必须强制执行血缘影响分析（`/api/catalog/lineage/impact`）**，识别所有受影响下游模型、API 与大屏并提前通知责任人。
4. **非结构化文件资产纳管**：院所科研文档、图纸说明、归档报表等非结构化文件统一登记至 `catalog_unstructured_asset`，标定所属业务域、部门编码与密级后纳入目录检索与下载审计。

### 4.4 审批流程与办理时限
- **元数据采集发布**：采集写入暂存区 → 系统自动推送待审通知至工作台 → 元数据审批人比对结构漂移与密级完整性（1 工作日）→ 批准发布或驳回退查。
- **自定义元模型变更**：治理团队提出扩展需求 → 数据架构师评审编码与关系规范（2 工作日）→ 登记生效并同步资产表单。

### 4.5 DTS v2.2.5 平台功能与 API 落地映射
- **前端界面**：`/catalog/metadata-management`（`MetadataManagementPage`，含「元模型管理」「采集审批」「非结构化资产」页签）、`/catalog/search`。
- **核心后端接口与表**：
  - `GET/POST/PUT/DELETE /api/catalog/metamodel/{types,attributes,relations}`、`GET/PUT /api/catalog/assets-v2/{assetId}/custom-attributes`（`CatalogMetamodelResource`、`20261202_14`）；
  - `GET /api/catalog/metadata-approvals/pending`、`GET /{id}`、`POST /{id}/{approve,reject}`（`MetadataStagingApprovalResource`、`catalog_metadata_staging`、`20261202_02`）；
  - `GET /api/catalog/lineage/{impact,diff}`、`POST /api/catalog/lineage/sync-addax`（`CatalogLineageResource`）；
  - `GET/POST/PUT/DELETE /api/catalog/unstructured-assets`（`UnstructuredAssetResource`、`catalog_unstructured_asset`、`20261202_19`）。

---

## 5. 第四章：主数据管理办法

### 5.1 总则与管理对象
- **管理范围**：覆盖全所跨系统共享的五大核心主数据——**人员（`mdm_person`）、组织机构（`mdm_organization`）、项目（`mdm_project`）、供应商（`mdm_supplier`）、合同（`mdm_contract`）**，具体数据字典与实例规则详见 [12-data-standard-system-and-mdm-instances.md](12-data-standard-system-and-mdm-instances.md) §6。

### 5.2 岗位职责
- **主数据归口部门**：人事处/组织部（人员与组织机构）、科研项目管理部（项目）、物资采购部（供应商与合同）分别作为各自领域唯一业务权威责任部门。
- **主数据管理员（信息中心）**：负责主数据接口同步监控、编码唯一性对账、部门编码统一迁移演练及消费端游标巡检。
- **系统管理员（`SYSADMIN`）与安全保密员（`AUTHADMIN`）**：联动维护 Keycloak 账号启停、人员密级与部门权限映射。

### 5.3 管理细则与强制控制红线
1. **单一权威源对齐原则**：
   - 人员与组织机构以所内**一体化平台**为唯一权威源，经 `MdmGatewayResource` 接收或拉取同步；
   - 项目以 PLM/科研立项台账及 ERP 项目档案为权威源；供应商与合同以用友 ERP 合格供方/合同台账为核心源、采购受控台账为补充核对源；
   - 禁止下游消费系统私自修改外部权威主数据核心编码（由 `MaintenanceAuthorityGuard` 实施权威归属保护）。
2. **全平台统一 ASCII 稳定部门编码（`dept_code`）**：
   - 全平台用户属性、资产目录归属、ODS/DWD/DWS/ADS 业务表及 BI 大屏数据权限一律统一使用规范 `dept_code` / `resp_dept_code`，严禁以易变中文部门名称作为跨表外键或权限条件；
   - 历史旧组织 ID 向规范 `dept_code` 升级切换必须严格执行“**零写入只读审计（`audit-all`）→ 冲突清零 → 试运行（`migrate --dry-run`）→ 正式迁移（`migrate`）→ 核验完成（`complete`）**”，异常时通过 `rollback` 安全回退。
3. **变更同步与游标一致性控制**：
   - 平台内部与对外共享采用基于单调变更序号（`mdm_change_log.change_seq`）的 State-Pull 游标同步机制；
   - 仅当消费端成功落盘并完成 Keycloak 用户属性/部门组及 `dts-dataservice` 本地只读快照更新后，方可推进消费游标，杜绝丢变更或脏读；
   - 对外共享接口必须附带 `X-Data-As-Of` 快照时间戳供消费方对账。
4. **离职人员与停用部门防误恢红线**：上游主数据标记人员离职/禁用或组织停用时，自动联动禁用 Keycloak 登录账号与生效令牌；历史迁移或同步回退操作严禁将已离职人员或已停用部门误恢复为启用状态。

### 5.4 审批流程与办理时限
- **权威源日常变更同步**：归口部门在权威源系统审批生效 → 自动推送或定时拉取至 DTS → 完整性与冲突校验通过后生效，异常条目进入告警队列并由主数据管理员在 4 小时内协调归口部门核销。
- **本地补充维护或批量迁移**：主数据管理员提交变更/迁移方案与 `dry-run` 预演报告 → 归口部门与安全保密员双签批准（2 工作日）→ 运维窗口执行并留存迁移对账日志（`mdm_migration_row_log`）。

### 5.5 DTS v2.2.5 平台功能与 API 落地映射
- **前端界面**：`/admin/users`（组织与人员主数据视图）、部门编码统一治理工具。
- **核心后端接口与脚本**：
  - `POST /api/mdm/{receive,pull-requests,handshake}`（`MdmGatewayResource`）、`/api/master-data/personnel`（`PersonnelMasterResource`）；
  - `GET /api/admin/dept-code-unification/report`、`POST /api/admin/dept-code-unification/{migrate,rollback,complete}`（`DeptCodeUnificationResource`）+ `bin/dts-dept-code-unify.sh`；
  - 对外只读快照：`GET /openapi/mdm/v1/{depts,users}`（`OpenMdmResource`）；
  - 可选独立主数据模块 `V225-F6`（待用户确认合入正式清单后启用）：`MdmMaintenanceResource`（`/api/internal/mdm/v1/{orgs,persons,mdm-sync}`）、`OpenMdmExportResource`（`/api/internal/open-mdm/v1/{depts,users,changes}`）、`MdmMigrationResource`（`/api/internal/mdm/v1/migration`）+ `bin/dts-mdm-migrate.sh`。

---

## 6. 第五章：指标数据管理办法

### 6.1 总则与管理对象
- **管理范围**：覆盖采购类、供应商类、财务类、项目管理类及后续扩展业务域的全部原子指标、派生指标、复合指标、维度字典、计量单位与指标模板。

### 6.2 岗位职责
- **业务指标责任人（归口业务部门）**：提出指标需求，审定业务含义、统计范围、剔除条件与预警阈值。
- **指标治理工程师**：负责指标唯一编码分配、技术计算公式核验、分子分母列检查、自定义扩展属性配置及模型/看板绑定。
- **指标发布审批人**：负责指标发布预检审核、口径变更影响评审及版本回滚签批。

### 6.3 管理细则与强制控制红线
1. **统一口径与唯一编码**：每项指标必须登记全所唯一 ASCII 指标编码、业务名称、所属主题域、业务口径、技术 SQL 口径、统计周期、计量单位、精度、数据密级与归口责任人，严禁同义重复建设。
2. **分子分母原始留存铁律**：凡比率类（完成率、执行率、按期率、合格率、归零率）与均分类（综合履约均分）派生指标，底层 DWS/ADS 表必须显式留存原始分子列与分母列，**严禁在 BI 层对分部门百分比或均值执行二次算术平均**；跨多部门组合权限查询（`IN ({{deptCodes}})`）时必须基于原始分子分母实时重算。
3. **指标自定义扩展属性管理**：支持通过 `gov_indicator_definition.custom_attributes`（JSONB）按所内管理要求扩展登记“归口处室”“考核权重”“对外报送口径”“刷新频率”等非侵入式扩展字段，扩展键命名须遵循规范并纳入版本快照留存。
4. **血缘追溯与发布版本受控**：
   - 每项发布指标必须关联明确的来源数仓模型（`GovernanceIndicatorDependencyResource`）及下游消费大屏/报表引用（`/indicators/{id}/references`）；
   - 口径修订前必须执行 `publish-preview` 影响预检，系统自动保留完整历史版本并支持 `versions/diff` 逐项对比及异常时 `versions/{version}/rollback` 一键回滚。

### 6.4 审批流程与办理时限
- **指标新建与发布**：业务部门提交《业务指标梳理与口径确认表》→ 指标治理工程师建模绑定并执行 `publish-preview` → 归口业务负责人与数据治理负责人双审（2 工作日）→ 审批发布并推送至 BI 语义层。
- **口径变更与下线**：提出变更/下线申请 → 系统拉取受影响驾驶舱与报表引用列表 → 关联消费方会签确认（2 工作日）→ 发布新修订版本（`publish-revision`）或停用归档。

### 6.5 DTS v2.2.5 平台功能与 API 落地映射
- **前端界面**：`/data-modeling/metrics/atomic`（`MetricsPage`、指标自定义属性面板与版本对比视图）。
- **核心后端接口与表**：
  - `GET /api/governance/indicators`、`GET /indicators/{id}`、`POST /indicators/{id}/{publish-preview,publish,publish-revision}`、`GET /indicators/{id}/versions/diff`、`POST /indicators/{id}/versions/{version}/rollback`、`GET/POST/PUT /indicators/{id}/references`（`GovernanceIndicatorResource`、`gov_indicator_definition`、`20261202_17`）；
  - `POST /api/governance/indicator-templates/import`（`GovernanceIndicatorTemplateImportResource`）、`GovernanceMeasurementUnitResource`、`GovernanceDimensionItemResource`、`IndicatorAnalysisPlanResource`。

---

## 7. 第六章：数据质量管理办法

### 7.1 总则与管理对象
- **管理范围**：覆盖全平台受管 ODS/DWD/DWS/ADS 及共享数据表的六大质量维度——**完整性、唯一性、准确性、一致性、规范性、合规性**，贯穿规则配置、全量稽核、异常派单、受控清洗与复检闭环。

### 7.2 岗位职责
- **数据质量管理员**：负责数据标准联动生成质量规则、周期调度策略维护、质量监控大盘巡检与月度质量报告导出。
- **数据责任人（归口业务部门）**：负责接收质量预警问题单、核查源头业务差错、实施源系统整改或申请受控清洗并触发复检。
- **质量复核人**：负责审批受控数据清洗与 SQL 修复方案、确认问题单关闭条件。

### 7.3 管理细则与强制控制红线
1. **数据标准联动同步质量规则**：
   - 鼓励优先从已发布数据标准一键派生质量规则（`POST /api/governance/quality/rules/from-standard`）；
   - 当关联数据标准升级版本时，系统通过 `GET /standard-drift` 自动检测漂移规则并由质量管理员执行 `POST /sync-standards` 同步更新，确保标准与核查逻辑始终一致。
2. **全量无截断核查红线**：
   - 所有正式质量核查 SQL 严格执行**全量有效数据扫描**，系统已彻底剥离默认 `LIMIT 1000` 截断限制（`GAP-17/39`），确保大表违例记录零漏报；
   - 核查支持 `dry-run` 预演，正式运行记录完整落库并支持下钻查看违例明细行（`/quality/runs/{runId}/failing-rows`）。
3. **质量告警自动派单与闭环处置**：
   - 质量任务执行失败或超出违例阈值时，自动写入结构化告警状态并生成带默认责任人（`assignedTo`）的问题工单，经 State-Pull 机制实时推送至责任人工作台待办及顶栏通知铃铛；
   - 支持责任人转派/改派、逐条记录整改动作（`/issues/{id}/actions`）；唯有复检核查通过后系统方自动记录告警恢复时间戳（`recovered_at`）并允许闭环关闭问题单，严禁未复检强行消警。
4. **受控数据清洗与防破坏护栏**：
   - 对确需在数仓层实施的空值补齐、格式归一、去重或异常值修正，必须使用平台受控清洗引擎（`QualityRuleCleansingService`）或 SQL 修复工具；
   - 严格遵循“**清洗函数选择 → 影响范围与前后对比预览（`preview`）→ 审批确认 → 受控执行（`execute`）→ 自动复检留痕**”五步闭环，严禁绕过预览直接对生产明细表执行批量 UPDATE/DELETE。

### 7.4 审批流程与办理时限
- **常规质量异常处置**：自动触发预警派单 → 责任人 4 工作小时内认领（重要/严重级 2 小时内响应）→ 源头整改或申请受控清洗（一般 3 工作日、高危 1 工作日）→ 复检通过自动消警关闭。
- **受控清洗执行审批**：数据责任人提交清洗预览报告 → 质量管理员与数据归属部门确认影响行数与备份状态 → 批准后受控执行并审计留痕。

### 7.5 DTS v2.2.5 平台功能与 API 落地映射
- **前端界面**：`/governance/rules/catalog`（`RulesPages`）、`/governance/rules/monitors`（`MonitorPages`）、`/governance/quality`、`QualityCleansingModal`、顶栏 `<NotificationBell />`。
- **核心后端接口与表**：
  - `POST /api/governance/quality/rules/from-standard`、`GET /standard-drift`、`POST /sync-standards`（`QualityRuleStandardSyncResource`、`20261202_07`）；
  - `POST /api/governance/quality/runs`、`POST /runs/dry-run`、`GET /runs/{runId}/failing-rows`、`GET /quality/dashboard`、`GET /quality/report/export`（`GovernanceResource`、`gov_rule`、`gov_quality_run`、`20261202_16`）；
  - `GET/POST/PUT /api/governance/issues`、`POST /issues/{id}/actions`、`POST /issues/{id}/close`；
  - `GET /api/governance/quality/cleansing/functions`、`POST /quality/cleansing/{preview,execute}`、`POST /quality/sql-repair/{preview,execute}`（`QualityRuleCleansingService`）。

---

## 8. 第七章：数据安全管理办法

### 8.1 总则与合规依据
- **编制依据**：严格贯彻 **`BMB17.1-2024` / `BMB17.2-2024`（涉密信息系统分级保护技术与管理要求）**、等保三级及商密应用要求，确保涉密数据“定密准确、访问最小化、流转脱敏、操作必审、备份可复”。

### 8.2 三员分立与互斥职责红线
严禁同一自然人兼任两类及以上管理员角色，平台在管理端（`dts-admin-webapp`）与后端鉴权层实施硬隔离：
1. **系统管理员（`SYSADMIN`）**：负责组织账号生命周期、系统运维参数、容器健康巡检与备份升级执行；**严禁**配置数据密级/业务权限、**严禁**查看或篡改审计日志。
2. **安全保密员（`AUTHADMIN`）**：负责 Keycloak 口令/防爆破策略、人员密级、角色与行列/操作权限审批、脱敏规则、IP 白名单、外部应用授权及生命周期销毁审批；**严禁**绕过审批修改底层配置、**严禁**删改审计日志。
3. **安全审计员（`AUDITADMIN`）**：拥有全平台与开放接口六要素审计日志只读检索、核查与导出权限，监督系统管理员与安全保密员合规履职；**严禁**创建用户、修改权限或增删任何审计记录。

### 8.3 管理细则与强制安全控制措施
1. **分级分类与最小权限访问控制**：
   - 数据资产统一按 `SecurityLevelCatalog` 标定四级密级：`PUBLIC`（公开/非密）、`INTERNAL`（内部）、`SECRET`（秘密/一般涉密）、`CONFIDENTIAL`（机密/重要涉密），人员密级不得越级访问高密级数据；
   - 通过 8 类资产操作矩阵（`AssetActionPolicyResource`）与统一单点评估器 **`DatasetRowColumnPolicyEvaluator`**，在资产目录预览、SQL 工作台、自助分析、BI 大屏、指标查询与开放数据服务 **6 大通道强制执行一致的行级部门范围过滤、列级裁剪与动态脱敏**，彻底杜绝通道旁路。
2. **敏感数据抽样扫描与受控批量脱敏**：
   - 安全保密员维护正则/关键字敏感识别规则，定期对受管数据集绑定源库执行抽样扫描；命中样例在 `security_sensitive_finding` 中**一律掩码脱敏留存**，严禁结果表反向泄漏原值；
   - 批量脱敏任务（`BatchMaskingJobService`）强制校验源数据集授权与目标表写权限，记录实际脱敏写入行数并支持结果预览与复核。
3. **Keycloak 身份鉴别强基线与 PKI/USBKey 双因子认证**：
   - 强制启用强口令策略（`length(10)`、大小写/数字/特殊字符组合、`passwordHistory(5)`、`notUsername`）与防暴力破解锁定（`bruteForceProtected=true`、`failureFactor=5`、`waitIncrementSeconds=900`、`maxFailureWaitSeconds=1800`）；策略修改 API 执行数值正则 fail-closed 强校验，锁定账号仅允许安全保密员人工解锁；
   - 涉密终端接入支持普密（RSA/PM）与商密（SM2）USBKey 硬件证书 PKCS#7 签名登录，拔 Key 或证书吊销即拒绝会话。
4. **协议六要素集中安全审计**：
   - 全平台请求、后台调度与 OpenAPI 调用均强制经过防绕过审计拦截器，完整记录 **操作时间、源 IP、目标 IP、操作类型、受影响功能、异常原因** 六要素，支持 CSV 受控导出，审计日志留存周期不少于 180 天（涉密环境按所内保密规定延长）。
5. **定时全量/增量备份与隔离恢复演练**：
   - 平台通过 `SecurityBackupScheduler` 定时调用 `bin/dts-backup` 执行 PostgreSQL 17 全量 + 增量备份及应用数据归档 `app-data.tar.gz`，备份文件权限锁定为目录 `700` / 文件 `600` 并附 SHA-256 校验和；
   - 每周执行 `bin/dts-backup --restore-check` 隔离恢复校验，每季度开展一次完整灾难恢复演练并归档演练记录，备份失败自动触发运维高危告警。

### 8.4 审批流程与办理时限
- **数据定密与权限/脱敏变更**：数据归属部门提交《数据分级分类定密与脱敏审批单》→ 部门主管确认业务必要性（1 工作日）→ 安全保密员（`AUTHADMIN`）核验密级匹配与最小授权（1 工作日）→ 审批生效并由安全审计员例行抽查。
- **锁定账号解锁 / 临时提权**：本人提交书面或工单说明 → 安全保密员核实异常登录源 IP 审计日志无恶意爆破风险后方可执行解锁或限时授权，到期自动回收。

### 8.5 DTS v2.2.5 平台功能与 API 落地映射
- **前端界面**：`/security/data-security`（含权限矩阵、敏感值扫描、批量脱敏、备份与恢复 5 页签）、`/admin/users`（Keycloak 安全策略卡片与解锁）、`/admin/audit`（六要素审计中心）。
- **核心后端接口、表与脚本**：
  - `GET /api/iam/action-policies/matrix`、`POST /requests`、`POST /requests/{id}/decision`（`AssetActionPolicyResource`、`DatasetRowColumnPolicyEvaluator`）；
  - `GET/POST/PUT/DELETE /api/security/sensitive/rules`、`POST /scans`、`GET /findings`、`POST /findings/{id}/{confirm,ignore}`（`SecuritySensitiveResource`、`20261202_05`）；
  - `POST /api/security/masking-jobs/{id}/run`、`POST /preview`（`SecurityMaskingJobResource`）；
  - `GET/POST /api/security/backup/plans`、`POST /plans/{id}/trigger`、`POST /runs/{id}/{verify,restore}`、`POST /drills`（`SecurityBackupRecoveryResource`、`20261202_06`）+ `bin/dts-backup`；
  - `GET/PUT /api/keycloak/realm/security-policy`、`POST /api/keycloak/users/{userId}/unlock`（`KeycloakApiResource`）+ `bin/dts-keycloak-apply-security-policy.sh`；
  - `GET /api/audit-entries`、`GET /api/audit-entries/export`（`AuditEntryResource`、`20261202_01_audit_entry_protocol_elements.xml`）；`SecurityPkiResource`。

---

## 9. 第八章：数据集成与共享管理办法

### 9.1 总则与管理对象
- **管理范围**：覆盖全院所多源数据接入（关系型数据库、用友 OPM HTTP、线下多格式文件、Kafka 消息队列、实时微批、自定义数据填报）、对外开放数据服务（OpenAPI 共享与受控写入）以及跨系统 SSO 与外部待办集成。

### 9.2 岗位职责
- **采集与集成运维员**：负责数据源凭证加密托管、接入计划配置、采集任务健康与断点监控。
- **业务填报发起人与填报员**：负责按表单规范设计任务、在截止期内完成本部门在线/Excel 填报并核对汇总数据。
- **数据服务审批人（安全保密员协同）**：负责外部消费应用注册、Token 签发、IP 白名单、接口授权、QPS 限流、密级上限及受控写入双白名单审批。

### 9.3 管理细则与强制控制红线
1. **多源接入与受管 ODS 落库规范**：
   - 外部源数据库密码与用友 OPM AppSecret 一律经平台加密服务托管（`InfraSettingsCryptoService` / `YonbipOpmCredentialService`），严禁明文出现在配置文件或日志中；
   - 所有 JDBC（PostgreSQL/达梦/Oracle/MySQL/SQL Server）、HTTP/OPM、文件（`.xlsx/.xls/.csv/.json/.jsonl/.log/.txt`）、Kafka（支持断点续传、SSL 与 Upsert）及实时微批（PK 模式有界回看防同水位漏采、无主键大表分页排空）任务，必须统一写入受管 ODS 表并自动注入 `_dts_task_id`、`_dts_batch_id`、`_dts_ingested_at` 等技术追踪列；
   - 自定义数据填报任务一经下发即**固化表单规则快照**（`20261202_11_fill_task_snapshot.xml`），严格实行部门数据隔离，校验失败时严禁覆写已有有效草稿。
2. **OpenAPI 开放共享四级安全管道与受控写入双白名单**：
   - 外部应用调用 `dts-dataservice`（`/openapi/**`）强制经过 **SHA-256 Token 校验 → 来源 IP/CIDR 白名单 → 显式接口 Grant 授权 → 应用级 QPS 限流与 `maxLevel` 密级截断** 四级顺序校验，支持 JSON/XML/CSV 三格式协商；
   - **受控数据写入（`POST /openapi/data/v1/{code}/write`）默认严格关闭**，仅当外部应用级 `allow_write=true`（`20261202_01_app_write_grant.sql`）与平台接口级 `svc_api` 写白名单策略（`20261202_08_data_api_write_policy.xml`）**双双审批开启**时方允许受控写入绑定目标表，并逐笔写入六要素审计日志。
3. **跨系统 SSO 与外部待办聚合规范**：
   - 接入统一单点登录的目标系统须向信息中心登记 OIDC/SAML 客户端回调地址与账号映射规则，透传 `dept_code`、`roles`、`personnel_level` 声明并实现统一登出；
   - 外部业务待办通过 `/api/internal/workbench/external-todos` 受控接入平台工作台聚合展示，业务需求反馈通过 `/api/workbench/requirements` 受理闭环。

### 9.4 审批流程与办理时限
- **新数据源接入**：归口部门填写《数据源盘点表》→ 信息中心审核网络策略与只读权限（1 工作日）→ 加密建连与试采验证。
- **外部应用 OpenAPI 授权**：消费方提交接口清单、源 IP 段、用途、所需密级与读写模式 → 数据归属部门审核共享范围（1 工作日）→ 安全保密员核准 `maxLevel`、限流阈值及写入双白名单（2 工作日）→ 签发有效期受控的 Bearer Token。

### 9.5 DTS v2.2.5 平台功能与 API 落地映射
- **前端界面**：`/foundation/connections`、`/foundation/data-sources/access/new`、`/foundation/data-sources/files`、`/foundation/data-sources/filling`（`DataFillingPage`）、`/services/apis`（`ApiServicesPage`）、`/workbench/todo`。
- **核心后端接口与表**：
  - `FileUploadResource`（`/api/ingestion/files`）、`MqIngestionResource`（`/api/ingestion/mq`）、`RealtimeIngestionResource`（`/api/ingestion/realtime`）、`YonbipOpmCredentialResource`（`/api/infra/data-sources/yonbip-opm`）；
  - `DataFillingResource`（`/api/filling/{forms,tasks,my-tasks,submissions}`、`fill_form` / `fill_task` / `fill_submission`）；
  - `ApiServicesResource`（`/api/services/apis/**`）；`dts-dataservice`：`OpenMdmResource`（`/openapi/mdm/v1/*`）、`OpenDataResource`（`/openapi/data/v1/{code}`、`/{code}/batch`、`/{code}/write`）、`OpenMetadataResource`（`/openapi/metadata/v1/*`）、`OpenDictResource`（`/openapi/dict/v1/*`）；
  - `WorkbenchExternalTodoResource`（`/api/internal/workbench/external-todos`）、`WorkbenchRequirementResource`（`/api/workbench/requirements`）。

---

## 10. 第九章：数据生命周期管理办法

### 10.1 总则与管理对象
- **管理范围**：覆盖平台纳管的所有结构化数据集与非结构化文件资产，实现 **创建 → 存储 → 使用 → 共享 → 归档 → 临时销毁 → 永久销毁** 七阶段全周期闭环审批、容错还原、销毁取证与容量精确计量。

### 10.2 岗位职责
- **数据资产管理员**：负责资产入目录建档、生命周期阶段变更申请发起、定期清理到期冷数据与容量趋势盘点。
- **数据归属部门负责人**：负责审核资产归档、临时下线及永久销毁对在研项目和历史审计的业务影响。
- **安全保密员（`AUTHADMIN`）**：负责涉密资产共享、归档收回及永久销毁的最终安全审批与销毁证明核验。

### 10.3 全阶段管理细则与强制控制红线
1. **阶段 1 — 创建（入湖/建表登记）**：新入湖受管 ODS 表或发布模型须通过创建审批与执行令牌核销（`execution-tokens/consume`），完成数据域、部门编码、初始密级与责任人四要素登记后方进入在用态。
2. **阶段 2 — 存储（分级存放与备份保护）**：按密级实施库表隔离与静态凭证加密，纳入每日增量 + 周期全量备份计划，容量实时纳管计量。
3. **阶段 3 — 使用（授权访问与留痕）**：严格按最小权限与统一行列脱敏策略提供探索查询与看板分析，全量访问记入审计日志与使用频次统计（`CatalogDatasetUsageResource`）。
4. **阶段 4 — 共享（受控开放与真实计量）**：经审批发布为 OpenAPI 或跨部门共享资产后，由 State-Pull 准确关联统计实际共享数据量（修复传统虚报问题），对外共享须带密级上限与时效约束。
5. **阶段 5 — 归档（权限收回与冷备留存）**：超过活跃业务周期但负有法定/科研留存义务的数据，经审批转入归档态；**进入归档态时系统自动收回常规查询与共享消费权限**，仅保留合规查阅通道。
6. **阶段 6 — 临时销毁（逻辑下线、防重复覆写与受控还原）**：
   - 确认不再使用或待到期清理的资产须先发起临时销毁审批，进入冷静保护期；
   - 系统强制拦截对已处于临时销毁态资产的重复临时销毁覆写操作（`GAP-37` 防护）；
   - 保护期内如遇业务回溯需求，经审批人核准可一键执行受控还原恢复至原状态。
7. **阶段 7 — 永久销毁（不可逆物理清理与法定销毁证明）**：
   - 永久销毁为最高风险不可逆操作，必须经过 **资产管理员申请 → 归属业务部门确认 → 安全保密员终审批准** 三级闭环；
   - **外部源库零破坏红线**：平台永久销毁仅物理清除平台受管数仓/衍生数据与目录对象，**严禁对上游外部业务系统源数据库执行 DROP/DELETE**；
   - 执行完成后必须生成状态为 `SUCCEEDED` 的结构化销毁证明（`catalog_destruction_proof`），记录销毁批次、操作人、审批单号、影响行数与时间戳；如遇局部执行异常支持 `retry-destruction` 幂等重试直至闭环。
8. **全周期容量与状态精准统计**：资产治理工作台通过 State-Pull 实时准确统计并展示在用、共享、归档、临时销毁及成功永久销毁（严格匹配 `result_status = 'SUCCEEDED'`）的资产数与真实数据量（`data_volume`）。

### 10.4 审批流程与办理时限
- **归档 / 临时销毁 / 临时还原**：资产管理员发起 `POST /api/catalog/lifecycle/governance/actions` → 归属业务负责人复核（2 工作日）→ 安全保密员批准生效（1 工作日）。
- **永久销毁**：资产管理员提交销毁影响评估与备份核查清单 → 归属业务负责人签字（2 工作日）→ 安全保密员终审（2 工作日）→ 执行物理清理并生成 `SUCCEEDED` 销毁证明 → 安全审计员专项备案。

### 10.5 DTS v2.2.5 平台功能与 API 落地映射
- **前端界面**：`/catalog/assets`（`AssetLifecycleWorkbenchDrawer` 生命周期工作台抽屉与待审任务页）。
- **核心后端接口与表**：
  - `GET/POST /api/catalog/lifecycle/requests`、`POST /requests/{id}/{decide,cancel}`（`CatalogLifecycleRequestResource`、`catalog_lifecycle_request`）；
  - `GET/POST /api/catalog/lifecycle/governance/actions`、`POST /actions/{id}/{approve,reject,retry-destruction}`、`POST /execution-tokens/consume`、`GET /datasets/{datasetId}`（`CatalogLifecycleGovernanceResource`、`CatalogLifecycleControlService`、`catalog_destruction_proof`）；
  - `GET /api/catalog/governance-workbench/{lifecycle-metrics,lifecycle-requests/pending,assets/{datasetId},issues}`（`CatalogGovernanceWorkbenchResource`、`CatalogGovernanceWorkbenchService`）；
  - 全局默认严格门禁配置：`GovernanceProperties.java`（默认禁用审批旁路）。

---

## 11. 附则：监督检查、例外审批与签发记录

1. **例行合规检查**：数据治理办公室会同安全审计员每季度开展一次制度执行抽查，重点核查标准附件审批合规率、元数据暂存按期审批率、质量告警闭环率、敏感脱敏覆盖率、备份隔离恢复成功率及六要素审计完整性。
2. **应急例外审批**：遇重大科研攻关或突发故障确需临时简化某项非保密红线步骤时，须经分管领导及安全保密员书面签批例外单并限定最长 48 小时恢复期，事后 24 小时内补齐审计说明；**三员互斥、涉密不越级、永久销毁不删外部源库三条红线在任何情况下不得例外**。
3. **版本修订与受控签发**：本制度体系经甲方评审签发后正式生效，每年例行复审修订一次并同步上传至 DTS 平台数据标准附件中心受控发布。

### 制度体系评审与受控签发栏（阶段 4 待签）

| 审批环节 | 审核意见 | 签字 / 盖章 | 日期 |
|---|---|---|---|
| 起草方（乙方数据治理专家 / 项目经理） | 已按协议 `2.3.1.1-1` 与 `v2.2.5` 平台实装功能完成编制 | __________________ | `____-__-__` |
| 甲方数据治理办公室 / 信息中心审核 | 待填 | __________________ | `____-__-__` |
| 甲方保密办公室合规审查 | 待填 | __________________ | `____-__-__` |
| 甲方数据治理委员会批准签发 | 待填 | __________________ | `____-__-__` |
