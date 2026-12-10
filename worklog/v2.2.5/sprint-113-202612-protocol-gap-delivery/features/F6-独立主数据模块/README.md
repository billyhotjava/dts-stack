# F6 通用主数据管理子系统（V225-F6）

2026-12-07 按通用子系统重新规划。在 `dts-platform-webapp` 提供业务主数据工作台，在既有 `dts-mdm` 承载对象、规则、记录和发布。项目档案退出默认对象、交付预置和必验案例。组织机构、部门、人员及其维护审批统一归 `dts-admin`，平台提供只读目录和稳定编码引用。

- **稳定标识**：`V225-F6`（承接 `v2.2.4/sprint-112/F1` `DTS-MASTER-DATA-MODULE` S1–S5）
- **归属**：[Sprint 113](../../README.md)
- **分支**：`v2.2.5`
- **设计与验收依据**：[通用主数据管理子系统设计](assets/master-data-management-design.md) 涵盖 `MDM-01` 至 `MDM-07`、范围与非目标、关键设计决策 `D-MDM-01`–`D-MDM-16`、状态机、错误语义、非功能预算、代码差距台账 `G-01`–`G-11`、业界对标差距 `G-12`–`G-31` 及联合验收。
- **状态**：**IN_PROGRESS**。S8/S9 的通用定义、记录流转和域授权已通过本机验证。S14 的子菜单、对象独立页面、审批接口和待办同步已通过本机验证，现场联合验收待完成。S10–S13 待实施，S15 在线自动取号已完成设计评审。

## 完整目标与范围

在现有「数据治理 → 主数据管理」支持**定义对象、治理来源、维护记录、审核发布、订阅分发和追溯对账**。业务域管理员可配置对象、字段、关系、业务键和质量规则。维护人员可在线更正、批量导入、处理重复或冲突。审核、发布和运维人员可追踪审批、有效版本、历史、来源及下游消费结果。

- 数据域和业务对象由管理员配置。已发布的定义决定表单字段、业务键、引用关系、校验规则和最低密级。新增业务对象走同一套配置、审批、记录维护和分发流程。
- 现有平台主数据入口承载业务对象和记录，逐步接入来源批次、质量与归并、审核发布和订阅对账。数据域、ERP 来源、组织机构和人员目录沿用已有查询入口。
- `dts-platform` 提供同源入口与可信用户上下文。`dts-mdm` 保存业务主数据的定义、记录、审批及发布版本，负责执行业务规则。`dts-ingestion` 和 `dts-dataservice` 分别复用已有接入和对外共享能力。
- `dts-admin` 管理组织、部门、人员和相关审批。S4/S5 保存既有迁移工具、消费兼容和历史证据，目录数据来源切换另行跟踪。此口径取代 [ADR](assets/m1-m7-architecture-decisions.md) M-2 中组织人员由 `dts-admin` 迁出的结论，写路由切换未经确认不启用。

## 已有基础与在途工作（S1–S7）

| Story | 承接内容 | 本轮代码/文档交付 | 状态（阶段 1：源码与测试） |
|---|---|---|---|
| **S1 边界与数据模型定稿** | M-1～M-7 架构决定、读写方清单、人员与账号分离模型、切换与回退方案 | [M-1～M-7 架构决策与切换方案](assets/m1-m7-architecture-decisions.md) | **完成** |
| **S2 主数据服务骨架与交付** | 独立 Spring Boot 3.4.5 / Java 21 模块 `source/dts-mdm/`、Liquibase 建库、自有库健康检查、服务令牌认证、正式镜像与 Compose | [source/dts-mdm/pom.xml](../../../../../source/dts-mdm/pom.xml)、[0001_mdm_initial_schema.sql](../../../../../source/dts-mdm/src/main/resources/config/liquibase/changelog/0001_mdm_initial_schema.sql)、[25.38 构建部署记录](../../review/20261204-2538-r308-mdm-deploy-409761173.md) | **本机集成测试通过，正式配置已合入并上线验证** |
| **S3 组织与人员维护迁入** | 组织与人员 CRUD、全局大小写不敏感唯一 `dept_code`、`LOCAL` `DTS-` 前缀、`person_code` 与 `account` 分离、院方 MDM 批量同步与维护权守卫、`mdm_person_import_detail`、`mdm_change_log` 单调序号 | [MdmOrganizationService.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/service/MdmOrganizationService.java)、[MdmPersonService.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/service/MdmPersonService.java)、[MdmInstitutionalSyncService.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/service/MdmInstitutionalSyncService.java)、[MaintenanceAuthorityGuard.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/domain/MaintenanceAuthorityGuard.java) | **核心域服务与内部 API 完成（现有页面转调待后续联调切换）** |
| **S4 消费方切换** | Open-MDM v1 字节级契约导出（`/api/internal/open-mdm/v1/depts\|users\|changes`）；`dts-dataservice` 新增可选 `dts.mdm.base-url` 开关（默认空值 100% 保持原 `dts-admin` 路径） | [OpenMdmExportResource.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/web/OpenMdmExportResource.java)、[AdminOpenMdmClient.java](../../../../../source/dts-dataservice/src/main/java/com/yuzhi/dts/dataservice/mdm/AdminOpenMdmClient.java)、[MdmClientProperties.java](../../../../../source/dts-dataservice/src/main/java/com/yuzhi/dts/dataservice/config/MdmClientProperties.java) | **`dts-dataservice` 切换能力与契约测试完成；其余业务消费方切换见 M-6 过渡路线** |
| **S5 存量搬迁与升级验收** | 存量搬迁（含 `dryRun` 与全局编码冲突阻断）、字段级对账、按行安全回退（自动跳过业务已修改行）、CLI 包装脚本 | [MdmStockMigrationService.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/service/MdmStockMigrationService.java)、[MdmMigrationResource.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/web/MdmMigrationResource.java)、[bin/dts-mdm-migrate.sh](../../../../../bin/dts-mdm-migrate.sh) | **搬迁引擎、CLI 与本机 PostgreSQL 17.6 演练通过；现场影子迁移、对账与切换待实施** |
| [**S6 平台主数据查询**](stories/S6-平台主数据查询/README.md) | 平台端导航入口、组织机构和人员只读查询 | 3 个 Task，覆盖目录接口与权限、页面路由与导航、回归及验收 | **本机验证通过，25.38 已运行首期页面，完整现场验收待执行** |
| [**S7 业务数据域与 ERP 来源**](stories/S7-业务数据域与ERP来源/README.md) | 数据域浏览、域内资产入口和 ERP 来源查看 | 沿用现有目录可见性、来源选择接口和资产目录 | **本机实现及兼容验证通过，正式制品和现场验收待执行** |

## 通用子系统 Stories（S8–S13）

| Story | 用户可验收的结果 | 依赖 | 状态 |
|---|---|---|---|
| [S8 配置并发布通用主数据对象](stories/S8-定义并发布首个主数据对象/README.md) | 管理员从空配置登记业务对象，定义字段、标识、关系和校验，经独立审核发布。退出项目档案测试预置。 | S2、S6/S7 | **IN_PROGRESS** |
| [S9 维护、审核并生效业务记录](stories/S9-维护并审核生效主数据/README.md) | 维护员按已发布定义录入或修订，审核员独立处理，发布后可查询当前版本和历史。 | S8 | **IN_PROGRESS** |
| [S10 接入来源并处置质量问题](stories/S10-接入来源并处置质量问题/README.md) | 接入人员配置来源和映射，维护员修正问题行并提交审核，批次可对账和重跑。 | S8、S9 | **DRAFT** |
| [S11 识别并归并重复主数据](stories/S11-识别并归并重复主数据/README.md) | 治理人员核对重复候选、字段冲突及引用影响，经审核归并并可追溯订正。 | S9、S10 | **DRAFT** |
| [S12 分发主数据与订阅对账](stories/S12-分发主数据与订阅对账/README.md) | 授权消费方读取正式快照和增量，运维人员查看回执、对账和重放。 | S8、S9、S21/T01，归并事件依赖 S11 | **IN_PROGRESS（完整快照本机通过）** |
| [S13 跨业务域上线与运行验收](stories/S13-跨业务域上线与运行验收/README.md) | 两个授权业务域配置不同对象，受测对象的维护、来源治理、分发、权限和恢复均有证据。 | S8–S12 | **DRAFT** |
| [S14 主数据子菜单、对象独立页面与审批接口](stories/S14-主数据子菜单与审批接口/README.md) | 主数据按五个子菜单组织，对象新建和编辑使用独立页面；提交审核生成审批单，默认平台审批，预留外部审批系统拉取与回写接口。 | S8、S9 | **IN_PROGRESS** |
| [S15 按编码规则生成主数据编码](stories/S15-按编码规则生成主数据编码/README.md) | 在线新增按对象规则生成业务键并支持并发与重放（`G-12`）。 | S8、S9 | **READY（在线取号）** |
| [S16 引用代码集与其他主数据对象](stories/S16-引用代码集与其他主数据对象/README.md) | 字段可引用其他对象的已生效记录，或绑定平台代码集（`G-13`、`G-14`）。 | S8、S9，目标授权与 S21 策略衔接 | **DRAFT** |
| [S17 按字段检索与导出主数据](stories/S17-按字段检索与导出主数据/README.md) | 按可检索字段组合筛选，按权限导出并审计（`G-15`、`G-16`）。 | S9、S21/T01 | **DRAFT** |
| [S18 维护层级与明细结构的对象](stories/S18-维护层级与明细结构的对象/README.md) | 树形层级对象和一层明细子表（`G-17`、`G-18`）。 | S16、S21 字段规则，级联依赖 S19 | **DRAFT** |
| [S19 多级审批与批量变更申请](stories/S19-多级审批与批量变更申请/README.md) | 按域和对象配置多级审批，整单申请、整单发布（`G-19`、`G-20`）。 | S14 | **DRAFT** |
| [S20 主数据质量体检与运营看板](stories/S20-主数据质量体检与运营看板/README.md) | 复用平台质量规则体检已生效记录，提供运营看板（`G-22`、`G-23`）。 | S10、S21 字段规则，分发指标依赖 S12/T03 | **DRAFT** |
| [S21 字段级访问控制与脱敏](stories/S21-字段级访问控制与脱敏/README.md) | 敏感字段按角色隐藏或脱敏，页面、导出、分发一致（`G-21`）。 | T01 先于 S12/S17 首期；与消费和导出联验 | **DRAFT** |

S8/S9 已完成本机实现，后续按 S12 的最小授权快照验证两个数据域中结构不同的对象，再开展批量接入、归并、增量和现场验收。对象、权威数据源和业务角色由现场责任方确认。S8–S13 共 24 个 Task，S14 共 4 个 Task，其中审批待办同步工作台由 S14/T03 单独跟踪。S15–S21 共 28 个 Task，见下文跨期计划。

### 本期执行计划（2026-12-07 用户确认 `D-MDM-01`、`D-MDM-05`、`D-MDM-10` 后）

估算单位为人日，团队尚无本 Feature 的历史吞吐，下列数字是按任务内容给出的假设，开工前由负责人确认。只汇总 Task，不与 Story 重复计入。

| 顺序 | Task | 产出 | 估算 | 前置 | 状态 |
|---|---|---|---|---|---|
| 1 | [`S8/T01`](stories/S8-定义并发布首个主数据对象/T01-确认首批对象与动作授权映射.md) | 首批对象与动作映射现场确认 | 2 | 无（与 2–3 并行） | IN_PROGRESS |
| 2 | [`S8/T02`](stories/S8-定义并发布首个主数据对象/T02-实现定义元模型与声明式规则.md) | 定义契约、声明式规则、去对象编码分支 | 4 | 无 | DONE |
| 3 | [`S8/T05`](stories/S8-定义并发布首个主数据对象/T05-统一域绑定动作授权并退出项目专用入口.md) | 域 ID 授权、动作拆分、项目入口退出 | 4 | 建议映射（已有） | DONE |
| 4 | [`S9/T02`](stories/S9-维护并审核生效主数据/T02-按定义执行记录校验与访问范围.md) | 记录侧校验、授权与 404 语义 | 2 | 2、3 | DONE |
| 5 | [`S8/T03`](stories/S8-定义并发布首个主数据对象/T03-通用对象定义与规则配置页面.md)、[`S9/T03`](stories/S9-维护并审核生效主数据/T03-按定义渲染记录台账与表单.md) | 定义与记录页面通用化 | 3 + 2 | 2 的契约（可用夹具先行） | DONE |
| 6 | [`S8/T04`](stories/S8-定义并发布首个主数据对象/T04-验证通用定义升级与防回归.md)、[`S9/T04`](stories/S9-维护并审核生效主数据/T04-两域对象记录流转联合验证.md) | 本机测试证据 | 3 + 2 | 2–5 | IN_PROGRESS |
| 7 | [`S12/T02`](stories/S12-分发主数据与订阅对账/README.md#t02-本机验证) | 两域对象授权快照，与 S9 联合核对 | 4 | S12/T01、S21/T01 | DONE（本机） |
| 8 | [`S14/T01`](stories/S14-主数据子菜单与审批接口/T01-审批单与外部审批接口.md)、[`S14/T02`](stories/S14-主数据子菜单与审批接口/T02-主数据子菜单与对象独立页面.md) | 审批单与外部接口、子菜单与对象独立页面 | 3 + 4 | 2–5 | DONE（本机） |
| 9 | [`S14/T03`](stories/S14-主数据子菜单与审批接口/T03-审批待办同步工作台.md) | 审批待办同步工作台 | 2 | 8 | DONE（本机） |
| 10 | [`S14/T04`](stories/S14-主数据子菜单与审批接口/T04-子菜单与审批联合验收.md) | 正式构建、四服务协同部署与页面验收 | 1.5 | 8，部署需用户确认 | TODO |

S8/S9 表列源码和本机测试工作量约 22 人日（估算，合并计入并行任务）。S14 共 10.5 人日，S12 和正式构建、部署及真实页面验收分别跟踪。部署前需用户确认。


### 业界对标补齐（2026-12-08 规划，跨期候选范围）

[共享设计 §9.1](assets/master-data-management-design.md)登记 `G-12`–`G-31`。S15–S21 承接 `G-12`–`G-23`，共 7 个 Story、28 个 Task，估算约 54.5 人日，未计入 Sprint 113 本期容量。`G-24` 由 S10/S11 承接，`G-25` 由 S14/T03 承接，`G-26`–`G-30` 为候选，`G-31` 为非目标。

| 顺序 | Story | 理由 | 估算 |
|---|---|---|---|
| 1 | S15 在线取号 | 先打通首份草稿前生成完整业务键、版本兼容和并发幂等。 | S15 6 |
| 2 | S21/T01、S12、S17、S16 | 字段策略先于首个真实快照、检索和导出，引用执行目标授权与存量兼容校验。 | S16 8.5、S17 7、S21 共 5.5，S12 见本期计划 |
| 3 | S10、S11 | 多来源汇聚、来源编码对照和归并。 | 见 S10、S11 |
| 4 | S18、S19、S20、S21 后续任务 | 按现场对象确认层级、明细和审批，完成质量运营、分发指标和高级字段策略。 | S18 10、S19 10.5、S20 7，S21 已计入上一行 |

## 完成标准

- 新装从空业务对象配置起步，运行时代码无业务对象预置或按对象编码的分支（`G-10` 契约防回归）。交付文档提供可选 JSON 定义文件，管理员显式导入后走统一审批。两个不同授权域配置不同结构的对象，验证维护、质量、审批发布、对账和追溯，覆盖页面、接口和授权导出。
- 对象版本和业务数据版本均可追溯。重复导入、并发审批或发布、跨域访问、断线重放、归并撤销及备份恢复有可复现的预期结果和测试证据。
- 既有组织、人员接口和管理端流程通过回归。正式制品使用同一目标提交和 `imgversion.conf`，分别记录本机测试、ARM64 构建、服务部署、Chrome 95 页面和业务验收结果。

## 已实施基础的四阶段验证记录

1. **阶段 1：源码与本机测试**
   - `TESTCONTAINERS_RYUK_DISABLED=true mvn -f source/dts-mdm/pom.xml -B test verify`：
     - 单元测试（Surefire）：**11 / 11 通过**（`DependencyIsolationTest` 2、`MaintenanceAuthorityGuardTest` 5、`ServiceTokenAuthFilterTest` 3、`OpenMdmExportContractTest` 1，与共享契约夹具 `source/dts-common/src/test/resources/contracts/open-mdm/v1/depts.json` & `users.json` 字节级一致）。
     - 真实 PostgreSQL 17.6 集成测试（Failsafe `MdmServicePostgresIT`）：**4 / 4 通过**（Liquibase 建库、自有库 `/management/health`、服务令牌鉴权、组织/人员 CRUD 与全局 `deptCode` 大小写不敏感唯一性、`personCode` 与可空 `account` 分离、院方 MDM 同步与维护权保护、单调 `change_seq` 分页增量拉取、Open-MDM v1 导出无 `identityCard` 泄露、存量导入/对账/按行回退跳过业务已修改行）。
   - `mvn -f source/dts-dataservice/pom.xml -B test`：
     - 单元测试（Surefire）：**90 / 90 通过**（85 原有用例 + 5 新增 `AdminOpenMdmClientTest`，验证默认回退 `dts-admin`、配置 `dts.mdm.base-url` 切换 `dts-mdm`、令牌回退以及 `dts-mdm` 不可达时保留本地快照不崩盘）。
   - `bash -n bin/dts-mdm-migrate.sh`：语法检查通过，已设可执行权限。
   - S6 的平台接口、PostgreSQL、菜单权限和审计回归共 141 项通过。前端兼容构建、组件和源码检查及本机 Chromium 95 烟测通过。[S6 本机验证](stories/S6-平台主数据查询/T03-验证平台查询与现有管理流程.md)
2. **阶段 2：正式构建 / 交付包**
   - 25.38 已按 `409761173` 构建 ARM64 `dts-mdm:1.0.0`，并打入 2026-12-04 补丁包。[构建记录](../../review/20261204-2538-r308-mdm-deploy-409761173.md)
   - S6 的正式构建清单和制品验收记录待核对。
3. **阶段 3：容器部署**
   - 25.38 已通过 2026-12-04 补丁创建 `dts_mdm` 库并启动容器。`DTS_MDM_BASE_URL` 保持留空。[部署记录](../../review/20261204-2538-r308-mdm-deploy-409761173.md)
   - 25.38 已运行 S6 的 `dts-admin`、`dts-platform` 和 `dts-platform-webapp`，容器镜像修订均为 `83c86a724`。S4/S5 现场影子迁移和切换按正式流程安排。
   - 2026-12-07 在 `c9d73f664` 配置平台与 MDM 连接，项目管理域对象只读接口返回 200。当时项目档案仅有系统预置登记，无定义版本和记录。该条目退出通用范围，清理交由 S8 跟踪。[现场核验记录](../../review/20261207-2538-mdm-connection-c9d73f664.md)
4. **阶段 4：真实页面与业务验收（待执行）**
   - 用户截图已核实 S6 的组织机构页。人员、授权和目录一致性仍按 S6 用例走查。
   - S4/S5 按证书登录、现有调部门审批、大屏、资产、采集及对外查询一致性、真实一体化平台对账走查。

## 补充：S3/S4 可选 State-Pull 消费与写路由收口（`4f6238c41` 已落地）

- **`dts-admin`（`S4/T01`）**：`MdmChangePullSyncService`（修复 `@Autowired` 注入、对象 `payload` 契约与整批成功后再推进游标，并新增受控 `@Scheduled` 入口）；新增 `MdmAuthorityWriteClient`（`dts.mdm.write-routing-enabled=false` 默认关闭，零侵入钩子接入 `OrganizationService` / `AdminUserService` / `MdmGatewayService`）。
- **`dts-mdm`（`S3`）**：`mdm_change_log` 新增 `created_xid xid8` + `pg_snapshot_xmin` 并发乱序提交保护并通过 PG 17.6 并发集成测试；新增 `PUT /api/internal/mdm/v1/persons/department`。
- **`dts-platform`（`S4/T02`）**：`MdmDirectoryPullClient` 已有独立服务查询和单测，业务目录直连待接入。S6 复用当前目录来源。

## 剩余工作与验收

S4/S5 跟踪组织人员影子迁移、对账及经确认的切换和回退演练，联动 `F1/S12/T02` 完成真实一体化平台及第三方对账（`GAP-07`）。S8–S13 按完整系统的设计、实现和分阶段验收单独记录结果。[Sprint 113 剩余工作](../../remaining-work.md)
