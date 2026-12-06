# F6 独立主数据模块（V225-F6）

> 独立后端 `dts-mdm` 已纳入正式交付（R3-07），25.38 已验证构建、建库和容器健康。组织与人员由 `dts-admin` 提供，影子迁移、对账和数据源切换待实施。平台端「主数据管理」首期覆盖 [S6 组织与人员查询](stories/S6-平台主数据查询/README.md)，本轮承接 [S7 业务数据域与 ERP 来源](stories/S7-业务数据域与ERP来源/README.md)。

- **稳定标识**：`V225-F6`（承接 `v2.2.4/sprint-112/F1` `DTS-MASTER-DATA-MODULE` S1–S5）
- **归属**：[Sprint 113](../../README.md)
- **分支**：`v2.2.5`
- **架构原则**：纯状态拉取解耦（State-Pull）、最小依赖（仅依赖 `dts-common` 与自有 `dts_mdm` 库）、零破坏兼容（消费方默认平滑回退旧路径）、严守 `imgversion.conf` 与正式构建红线。

## 平台端范围

获准读取目录的用户从平台端「数据治理 → 主数据管理」查阅组织机构和人员目录。该入口沿用现有数据治理菜单分组。首期读取 `dts-admin` 的组织机构和权威人员快照，按平台授权展示业务字段。组织人员的维护、院方同步和调部门审批由现有管理端流程负责。独立后端的数据源切换由 S4/S5 在现场影子迁移和对账后实施。

数据域页签展示 DTS 资产目录中实际登记并对当前用户可见的数据域，可进入现有资产目录查看域内资产。ERP 来源页签展示接入服务中可见的用友 ERP 配置。项目、财务和 ERP 主数据对象的记录级查询依赖权威来源、业务键、可见字段和授权口径确认，按 [S7 验收约束](stories/S7-业务数据域与ERP来源/README.md) 管理。

## 交付资产总览

| Story | 承接内容 | 本轮代码/文档交付 | 状态（阶段 1：源码与测试） |
|---|---|---|---|
| **S1 边界与数据模型定稿** | M-1～M-7 架构决定、读写方清单、人员与账号分离模型、切换与回退方案 | [M-1～M-7 架构决策与切换方案](assets/m1-m7-architecture-decisions.md) | **完成** |
| **S2 主数据服务骨架与交付** | 独立 Spring Boot 3.4.5 / Java 21 模块 `source/dts-mdm/`、Liquibase 建库、自有库健康检查、服务令牌认证、正式镜像与 Compose | [source/dts-mdm/pom.xml](../../../../../source/dts-mdm/pom.xml)、[0001_mdm_initial_schema.sql](../../../../../source/dts-mdm/src/main/resources/config/liquibase/changelog/0001_mdm_initial_schema.sql)、[25.38 构建部署记录](../../review/20261204-2538-r308-mdm-deploy-409761173.md) | **本机集成测试通过，正式配置已合入并上线验证** |
| **S3 组织与人员维护迁入** | 组织与人员 CRUD、全局大小写不敏感唯一 `dept_code`、`LOCAL` `DTS-` 前缀、`person_code` 与 `account` 分离、院方 MDM 批量同步与维护权守卫、`mdm_person_import_detail`、`mdm_change_log` 单调序号 | [MdmOrganizationService.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/service/MdmOrganizationService.java)、[MdmPersonService.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/service/MdmPersonService.java)、[MdmInstitutionalSyncService.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/service/MdmInstitutionalSyncService.java)、[MaintenanceAuthorityGuard.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/domain/MaintenanceAuthorityGuard.java) | **核心域服务与内部 API 完成（现有页面转调待后续联调切换）** |
| **S4 消费方切换** | Open-MDM v1 字节级契约导出（`/api/internal/open-mdm/v1/depts\|users\|changes`）；`dts-dataservice` 新增可选 `dts.mdm.base-url` 开关（默认空值 100% 保持原 `dts-admin` 路径） | [OpenMdmExportResource.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/web/OpenMdmExportResource.java)、[AdminOpenMdmClient.java](../../../../../source/dts-dataservice/src/main/java/com/yuzhi/dts/dataservice/mdm/AdminOpenMdmClient.java)、[MdmClientProperties.java](../../../../../source/dts-dataservice/src/main/java/com/yuzhi/dts/dataservice/config/MdmClientProperties.java) | **`dts-dataservice` 切换能力与契约测试完成；其余业务消费方切换见 M-6 过渡路线** |
| **S5 存量搬迁与升级验收** | 存量搬迁（含 `dryRun` 与全局编码冲突阻断）、字段级对账、按行安全回退（自动跳过业务已修改行）、CLI 包装脚本 | [MdmStockMigrationService.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/service/MdmStockMigrationService.java)、[MdmMigrationResource.java](../../../../../source/dts-mdm/src/main/java/com/yuzhi/dts/mdm/web/MdmMigrationResource.java)、[bin/dts-mdm-migrate.sh](../../../../../bin/dts-mdm-migrate.sh) | **搬迁引擎、CLI 与本机 PostgreSQL 17.6 演练通过；现场影子迁移、对账与切换待实施** |
| [**S6 平台主数据查询**](stories/S6-平台主数据查询/README.md) | 平台端导航入口、组织机构和人员只读查询 | 3 个 Task，覆盖目录接口与权限、页面路由与导航、回归及验收 | **本机验证通过，25.38 已运行首期页面，完整现场验收待执行** |
| [**S7 业务数据域与 ERP 来源**](stories/S7-业务数据域与ERP来源/README.md) | 数据域浏览、域内资产入口和 ERP 来源查看 | 沿用现有目录可见性、来源选择接口和资产目录 | **本机实现及兼容验证通过，正式制品和现场验收待执行** |

## 四阶段验证状态（按 `AGENTS.md` 分阶段汇报）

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

S6 完成平台端查询及页面验收。S4/S5 在 25.38 完成影子迁移、对账及经确认的切换/回退演练，联动 `F1/S12/T02` 完成真实一体化平台及第三方对账（`GAP-07`）。 [Sprint 113 剩余工作](../../remaining-work.md)
