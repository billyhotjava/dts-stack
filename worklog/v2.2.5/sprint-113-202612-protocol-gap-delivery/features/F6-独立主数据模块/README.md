# F6 企业级主数据管理系统（V225-F6）

> 2026-12-06 用户明确 F6 的产品范围为完整主数据管理系统。以既有 `dts-mdm` 完善后端，在 `dts-platform-webapp` 提供完整的业务主数据工作台。当前 `dts-mdm` 已纳入正式交付，S6/S7 提供组织人员和目录、来源查询，新增业务管理能力由 S8–S13 承接。

- **稳定标识**：`V225-F6`（承接 `v2.2.4/sprint-112/F1` `DTS-MASTER-DATA-MODULE` S1–S5）
- **归属**：[Sprint 113](../../README.md)
- **分支**：`v2.2.5`
- **设计与验收依据**：[企业级主数据管理系统设计](assets/master-data-management-design.md)，涵盖 `MDM-01` 至 `MDM-07`、服务分工、模型、生命周期、权限及联合验收。
- **状态**：S8 建立项目档案定义，S9 在实施项目和其他业务域的通用记录维护、审核与发布。S10–S13 承接来源接入、归并、分发及现场验收。

## 完整目标与范围

在现有「数据治理 → 主数据管理」支持**定义对象、治理来源、维护记录、审核发布、订阅分发和追溯对账**。业务域管理员可配置对象、字段、关系、业务键和质量规则。维护人员可在线更正、批量导入、处理重复或冲突。审核、发布和运维人员可追踪审批、有效版本、历史、来源及下游消费结果。

- **前台**由 `dts-platform-webapp` 承载。组织机构、人员目录、数据域和 ERP 来源继续作为查询入口。业务对象、主数据台账、来源与批次、质量与匹配、审核发布、订阅与运行集中在主数据工作台。
- **后端**在 `dts-mdm` 建立业务主数据对象与版本、记录和来源映射、审批发布、变更日志及订阅。`dts-platform` 提供同源入口与可信用户上下文，`dts-ingestion` 和 `dts-dataservice` 分别复用已有接入和对外共享能力。
- **组织与人员**的管理入口、账号和现有审批归 `dts-admin`，平台只读查询。S4/S5 延续原有影子迁移、对账、单一写入方切换方案和 v1 对外兼容。
- **跨域实施**覆盖项目、财务及选定 ERP 对象。建议以项目档案跑通首条链路。对象范围、权威源、业务键、归口和权限逐项确认，供应商、物料、合同等已有口径作为业务候选。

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

## 完整系统实施计划（S8–S13）

| Story | 用户可验收的结果 | Task 数量 | 状态 |
|---|---|---:|---|
| [S8 定义并发布首个主数据对象](stories/S8-定义并发布首个主数据对象/README.md) | 管理员能够配置项目档案字段、业务键、关联与版本，完成审核和发布。 | 4 | **IN_PROGRESS**，代码和本机验证完成，待正式构建和现场验收 |
| [S9 维护并审核生效主数据](stories/S9-维护并审核生效主数据/README.md) | 项目以及按域配置的业务对象支持记录新增、修订、审核、发布和历史追溯，正式查询读取当前有效版本。 | 4 | **IN_PROGRESS** |
| [S10 接入来源并处置质量问题](stories/S10-接入来源并处置质量问题/README.md) | 来源数据形成可追溯批次，完成映射、校验、问题修正和重放，合格记录进入同一变更流程。 | 4 | **DRAFT** |
| [S11 识别并归并重复主数据](stories/S11-识别并归并重复主数据/README.md) | 治理人员核对重复候选和字段冲突，经审批归并并可追溯订正。 | 3 | **DRAFT** |
| [S12 分发主数据与订阅对账](stories/S12-分发主数据与订阅对账/README.md) | 消费方按对象与授权范围读取正式快照和增量。运行方可检查回执、对账并重放。 | 4 | **DRAFT** |
| [S13 跨业务域上线与运行验收](stories/S13-跨业务域上线与运行验收/README.md) | 真实财务、项目和 ERP 对象按同一机制落地，完成权限、兼容、容量、发布和恢复验证。 | 4 | **DRAFT** |

首个可交付切片为 S8、S9 和 S12 的最小只读分发，验收一类业务对象从定义、维护、审核到授权消费的闭环。随后完成批量治理、重复处置、增量重放与对账，并通过 S13 接入约定业务域。新增范围共 6 个 Story、23 个 Task。

## 完成标准

- 项目、财务及选定 ERP 对象按实际来源接入，分别核验记录维护、质量处置、审核发布、消费对账和历史追溯。受限数据的验证覆盖界面、接口与导出三条路径。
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
4. **阶段 4：真实页面与业务验收（待执行）**
   - 用户截图已核实 S6 的组织机构页。人员、授权和目录一致性仍按 S6 用例走查。
   - S4/S5 按证书登录、现有调部门审批、大屏、资产、采集及对外查询一致性、真实一体化平台对账走查。

## 补充：S3/S4 可选 State-Pull 消费与写路由收口（`4f6238c41` 已落地）

- **`dts-admin`（`S4/T01`）**：`MdmChangePullSyncService`（修复 `@Autowired` 注入、对象 `payload` 契约与整批成功后再推进游标，并新增受控 `@Scheduled` 入口）；新增 `MdmAuthorityWriteClient`（`dts.mdm.write-routing-enabled=false` 默认关闭，零侵入钩子接入 `OrganizationService` / `AdminUserService` / `MdmGatewayService`）。
- **`dts-mdm`（`S3`）**：`mdm_change_log` 新增 `created_xid xid8` + `pg_snapshot_xmin` 并发乱序提交保护并通过 PG 17.6 并发集成测试；新增 `PUT /api/internal/mdm/v1/persons/department`。
- **`dts-platform`（`S4/T02`）**：`MdmDirectoryPullClient` 已有独立服务查询和单测，业务目录直连待接入。S6 复用当前目录来源。

## 剩余工作与验收

S4/S5 跟踪组织人员影子迁移、对账及经确认的切换和回退演练，联动 `F1/S12/T02` 完成真实一体化平台及第三方对账（`GAP-07`）。S8–S13 按完整系统的设计、实现和分阶段验收单独记录结果。[Sprint 113 剩余工作](../../remaining-work.md)
