# Sprint-112：独立主数据模块

**时间盒**：待定（目录月份按计划 2026-12 暂定）。**状态**：DRAFT，时间盒未开始，交付目标尚未评估。
**类型**：Architecture + Implementation
**目标**：组织、人员及其来源和维护权由一个独立的主数据模块统一维护。dts-admin 只负责账号、角色、审批和 Keycloak 同步；platform、analytics、ingestion 和 dataservice 从主数据模块读取组织与人员，现有页面入口、对外接口格式和授权结果不变。
**产品/版本目标**：承接 2026-11-25 用户提出的“后续 DTS 增加单独的主数据模块”，以 [Sprint110/F10 全平台统一部门编码](../sprint-110-202611-open-mdm-api/features/F10-全平台统一部门编码/README.md) 为前提。

编号说明：Sprint111 已于 2026-11-18 并入 Sprint110/F6，为避免混淆，本期使用 Sprint112。

## 背景

现在 dts-admin 同时承担三件事：主数据接收与维护（MDM 推送、补拉、人员导入、组织同步、本地维护），身份与授权（账号、角色、审批、Keycloak 属性和组），以及对外分发的数据源（`/api/internal/open-mdm/v1` 供 dataservice 拉取）。人员数据实际存放在账号快照 `admin_keycloak_user`，`person_profile` 自 `4d53821ba`（2026-04-18）起不再写入。部门值在 admin、Keycloak、登录会话、dataservice 快照中各有一份。

本期把第一件事和第三件的数据源从 admin 拆出，形成主数据模块，并把人员与登录账号分开。F10 先统一部门编码、收拢读取口径，本期在此基础上搬迁归属，不重复做编码迁移。

## 范围与容量

人员与可用时间：负责人、开发、测试和现场配合人员 **待确认**。
估算依据：尚无本类拆分的历史吞吐；S1 设计完成后按 Task 估算，再定时间盒。
容量分配：设计（S1）、服务骨架与交付（S2）、组织人员迁入（S3）、消费方切换（S4）、存量搬迁和升级验收（S5），每个 Story 含测试设计、集成与回归，不把 QA 当作编码后的尾项。
候选范围：容量不足时，S1、S2 和 S3 的组织部分先做；人员与账号分离（S3/T02）和消费方切换（S4）可整体顺延到下一期，保留稳定标识。

| Feature（EPIC） | 稳定标识 | 完整能力/重构目标 | 本期 Story | 负责人 | 依赖 | 状态 |
|---|---|---|---|---|---|---|
| [F1 独立主数据模块](features/F1-独立主数据模块/README.md) | `DTS-MASTER-DATA-MODULE` | 组织与人员主数据独立成模块，admin 只留身份与授权，所有消费方改从主数据模块读取 | S1–S5 | 待确认 | Sprint110/F10；用户对 ADR 草案的确认 | DRAFT |

| 本期 Story | 可验证结果 | Task 数 | 依赖 | 状态 |
|---|---|---:|---|---|
| [F1/S1 边界与数据模型定稿](features/F1-独立主数据模块/stories/S1-边界与数据模型定稿/README.md) | 数据归属、人员与账号模型、接口和切换顺序有用户确认的结论 | 4 | F10/S1/T01 清单 | DRAFT |
| [F1/S2 主数据服务骨架与交付](features/F1-独立主数据模块/stories/S2-主数据服务骨架与交付/README.md) | 新服务独立运行、独立库，进入正式构建、交付包和升级入口 | 2 | S1/T03 | DRAFT |
| [F1/S3 组织与人员维护迁入](features/F1-独立主数据模块/stories/S3-组织与人员维护迁入/README.md) | MDM 推送和本地维护写入主数据模块，人员与账号分开，原页面入口不变 | 3 | S1、S2，F10 兼容阶段 | DRAFT |
| [F1/S4 消费方切换](features/F1-独立主数据模块/stories/S4-消费方切换/README.md) | admin、platform、analytics、ingestion、dataservice 改从主数据模块读取，结果与切换前一致 | 3 | S3，F10/S2 | DRAFT |
| [F1/S5 存量搬迁与升级验收](features/F1-独立主数据模块/stories/S5-存量搬迁与升级验收/README.md) | 现有数据搬入新库并可回退，84.99 演练与正式验收证据齐全 | 2 | S1–S4，F10 `DEPT_CODE_UNIFIED=COMPLETE` | DRAFT |

本期统计：1 Feature、5 Story、14 Task；Task 状态 14 DRAFT。

## 设计依据

- 需求：2026-11-25 用户要求单独建主数据模块；同日用户确认部门编码全局唯一，不论多少分支机构或集团。
- 沿用 Sprint110 [ADR-1～ADR-11](../sprint-110-202611-open-mdm-api/README.md#架构决策记录-adr)：不跨服务读写数据库（ADR-2），字段换算跟着数据所有者走（ADR-3），启动只依赖 `dts-pg`（ADR-8）。
- 本期架构决定为草案，见 [F1 架构决定草案](features/F1-独立主数据模块/README.md#架构决定草案待用户确认)，在 S1 中定稿。

## Context Ledger

| # | 事实/假设/未决项 | 证据位置和版本 | 影响 |
|---|---|---|---|
| 1 | MDM 接收在 admin：`/api/mdm` 的补拉、接收和握手，`MdmGatewayService` 715 行；组织维护 `OrganizationService` 820 行、`OrganizationSyncService` 144 行；人员导入 `PersonnelImportService` 610 行，入口 `/api/master-data/personnel` | [`MdmGatewayResource.java:21`](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/MdmGatewayResource.java#L21)、[`PersonnelMasterResource.java:30`](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/PersonnelMasterResource.java#L30)，`9b34e1922` | S1/T01、S3 |
| 2 | 人员数据存放在账号快照 `admin_keycloak_user`，院方才有的字段取 `person_import_record` 最近一次成功记录；`person_profile` 不再写入 | [`OpenMdmExportService.java:40`](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/openmdm/OpenMdmExportService.java#L40) | S1/T02、S3/T02 |
| 3 | 对外导出跳过缺码组织，人员部门直接取账号快照的值，部门编码按小写全局去重 | [`OpenMdmExportService.java:114`](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/openmdm/OpenMdmExportService.java#L114)、[`:204`](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/openmdm/OpenMdmExportService.java#L204)、[`:309`](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/openmdm/OpenMdmExportService.java#L309) | S4/T03 |
| 4 | dataservice 分两次拉取部门和人员快照 | [`AdminOpenMdmClient.java:22`](../../../source/dts-dataservice/src/main/java/com/yuzhi/dts/dataservice/mdm/AdminOpenMdmClient.java#L22)、[`MdmSnapshotSyncService.java:80`](../../../source/dts-dataservice/src/main/java/com/yuzhi/dts/dataservice/mdm/MdmSnapshotSyncService.java#L80) | S4/T03 |
| 5 | platform 经 `AdminDirectoryClient`、`AdminUserDirectoryClient` 读 admin 目录：`/api/platform/directory/users`、`users/resolve`、`roles`、`users/auth-snapshot` 及建模用 `departments` | [`AdminDirectoryClient.java`](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/directory/AdminDirectoryClient.java)、[`ScreenAuthDirectoryResource.java:67`](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/web/rest/platform/ScreenAuthDirectoryResource.java#L67) | S4/T02 |
| 6 | 口令登录和 `/pki-session` 的会话部门取自 Keycloak 属性；platform 另有 19 个类直接从登录凭证读 `dept_code` | [`KeycloakAuthResource.java:1166`](../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/web/rest/KeycloakAuthResource.java#L1166)，[F10/S2/T02](../sprint-110-202611-open-mdm-api/features/F10-全平台统一部门编码/stories/S2-目录鉴权与业务写入校验/T02-校验下游写入与部门选择.md) | 依赖 F10/S2 |
| 7 | MDM 推送对已有用户整体替换 Keycloak 属性；状态缺失或未知按启用处理 | [`KeycloakUserProvisioningService.java:102`](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/personnel/KeycloakUserProvisioningService.java#L102)、[`PersonnelImportService.java:518`](../../../source/dts-admin/src/main/java/com/yuzhi/dts/admin/service/personnel/PersonnelImportService.java#L518) | 依赖 F10/S1/T03 |
| 8 | 既有决定 D-F3-01：组织、人员和角色范围主数据以 dts-admin 为准，其他服务只消费。本期提议把组织和人员的归属移到主数据模块 | Sprint107/F3 决定记录 | **需用户确认** |
| 9 | 部门编码全局唯一（2026-11-25 用户确认） | 本对话；已记入 F10 README | 全部 |
| 10 | 假设：本期不新增消息中间件，沿用带版本号的拉取接口加本地快照 | Sprint110 ADR-2、ADR-8 | S1/T03 评估 |

## 对 F10 的前置要求

以下内容在 F10 落地可避免本期返工，是否纳入 F10 由用户决定，未纳入时本期 S4 需补做。

| 要求 | F10 落点 | 本期受影响处 |
|---|---|---|
| 会话部门以目录为准，Keycloak 属性只作兼容镜像 | F10/S2/T01 | S4/T01、S4/T02 |
| platform 19 处直接读取 `dept_code` 收拢到一个统一方法 | F10/S2/T02 | S4/T02 |
| 部门归属判定和维护权规则集中到 admin 内一个组件，审批、导入、Keycloak 同步都调用它 | F10/S1/T03 | S3 直接搬迁该组件 |
| 迁移后 dataservice 用全量重新同步刷新快照，不直接改快照表 | F10/S3/T02 | S4/T03 |
| 存量部门编码完成统一并写入 `DEPT_CODE_UNIFIED=COMPLETE` | F10/S4/T02 | S5 搬迁前提 |

## 执行与测试安排

- 关键路径：F10/S1/T01 清单 → S1 定稿 → S2 骨架 → S3 迁入 → S4 切换 → S5 搬迁与演练。S5 必须在 F10 严格切换完成后执行，避免把旧组织 ID 搬进新库。
- 可并行：S1 设计可与 F10 实现并行；S2 骨架在 S1/T03 定下服务边界后即可开始；测试设计随 S1 开展。
- 首次集成：S2 完成后，先让 dataservice 从新服务拉一份只读导出，与 admin 导出逐条比对（S4/T03 的薄切片）。
- 验证分工：本机完成开发和开发期测试；84.99 负责 ARM64 正式构建与整栈功能测试；25.38 只接收正式交付包。真实页面和业务验收由测试人员与业务方完成，负责人待确认。

## Gate Registry

| Gate | 范围 | 项目 | 状态 | 证据 | 缺口/Task |
|---|---|---|---|---|---|
| G0 | F1 | 需求、领域、交付基线 | PENDING | 待 F10/S1/T01 清单和用户对 ADR 草案的确认 | F1/S1/T01 |
| G1 | F1 | 设计、计划和测试策略 | PENDING | 待验证 | F1/S1/T02–T04 |
| G2 | F1 | 实现及开发验证 | PENDING | 待验证 | F1/S2–S4 |
| G3 | F1 | 正式交付、升级与回退 | PENDING | 待验证 | F1/S2/T02、F1/S5 |
| G4 | F1 | QA/业务验收及运维 | PENDING | 待验证 | F1/S5/T02 |

## Review 与回顾

尚未开始。
