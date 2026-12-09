# Sprint 113 剩余工作与验收条件

依据 [技术协议原件](../../../docs/req/dts.pdf)（125 条）和 [GAP 对照表](../req/protocol-gap-review-2026120.xlsx)（45 条 GAP 与 144 项 PG/Jira 编号）。二轮起始审计见 [代码与协议复核](review/20261202-v2-gap-review-4f6238c41.md)。

## 未闭合项（三轮复核 `9bb2c8bf4`，2026-12-04 按 `3d38e596a` 更新）

本节是当前未闭合项的权威清单，依据见 [三轮架构与 GAP 复核](review/20261204-v3-architecture-gap-review-9bb2c8bf4.md)。

| 编号 | GAP | 问题 | 处理方向 | 状态 |
|---|---|---|---|---|
| R3-01 | GAP-09 | 新建日志文件采集计划生效返回 422 `TARGET_ASSET_UNRESOLVED`，`FILE_SOURCE_TYPES` 缺 `logfilereader` | `FILE_SOURCE_TYPES` 补齐 `txt/json/log` 及对应读取器类型，新增日志/JSON 新文件目标单测 | 已随 `066c2e8b9` 部署，待接口与页面复测 |
| R3-02 | GAP-21 | 大屏导出重试已打开新窗口，仍提示“请允许弹窗后重试导出” | 去掉 `noopener` 特性参数后判断窗口句柄，再置 `popup.opener = null` | 已随 `066c2e8b9` 部署，现场前端产物已核对，待 Chrome 95 复测 |
| R3-03 | GAP-21 | 现有账号打开报表工厂返回 403。根因：`/bi/report-factory` 不是门户菜单，也未挂到任何菜单宿主，前端守卫对所有账号拒绝 | 在 `menuRouteAccess.ts` 的 `INTERNAL_ROUTE_HOSTS` 中挂到 BI 菜单与数据大屏菜单下，不新增菜单 | 已随 `066c2e8b9` 部署，现场前端产物已核对，待持 BI 或大屏菜单的账号复测 |
| R3-04 | GAP-12 | Python/Shell 在正式部署下返回 `ENGINE_UNAVAILABLE`，交付件无沙箱镜像与容器运行时 | 改由 Airflow 执行：`AirflowScriptExecutionRunner` 触发 `dts_script_sandbox` DAG，调度器以 `dts-dbt` 镜像起一次性隔离容器（无网络、只读根、无 capability、资源限制、`65534` 用户），结果经 XCom 回传；平台不挂 Docker 套接字，不新增镜像或 Compose 变更 | `3691c5f58` 已提交，本机真实 Docker 隔离验证通过；已随 `409761173` 部署 25.38，待实机验证 |
| R3-05 | GAP-10 | 带主键实时微批默认回看 5 秒，晚到超过窗口的记录仍漏采 | 回看窗口已可按计划配置 `lookbackSeconds`；验收口径写明窗口，按现场延迟配置 | 无代码缺口，待确认口径 |
| R3-06 | GAP-02 | 外部待办只有入站接口，缺外推与状态回写 | 随目标系统联调确定接口 | 待联调 |
| R3-07 | GAP-07 / F6 | `dts-mdm` 未进 `imgversion.conf` | 用户 2026-12-04 确认：`dts-mdm` 与 `dts-admin`、`dts-dataservice` 同样处理。`imgversion.conf` 声明 `IMAGE_DTS_MDM=dts-mdm:1.0.0`，纳入父 pom、`builds/dts-build.sh`、`docker-compose-app.yml` / `docker-compose.legacy.yml`、`init.sh`（建库凭据与镜像默认值）和 `bin/dts-upgrade-lite`（首次引入未建库登记风险）；删除叠加编排 `docker-compose.mdm.yml`。`DTS_MDM_BASE_URL` 默认留空，不改变现有主数据链路 | 已随 `409761173` 部署 25.38（`dts_mdm` 库由补丁步骤创建，`dts-mdm` healthy，`DTS_MDM_BASE_URL` 仍空）；待影子迁移演练与切换 |
| R3-08 | GAP-26/27 | `dts-platform` 多副本时约 28 个定时任务类无分布式锁，会重复执行 | 2026-12-04 用户选 A：`dts-platform` 本期单实例。`docker-compose.ha.yml` 去掉 `dts-platform` 副本，`dts-ha-check.sh --config-only` 对其多副本判失败；单实例纵向调优：连接池 `PLATFORM_DB_POOL_SIZE` 50、调度线程 `PLATFORM_SCHEDULING_POOL_SIZE` 4、内存上限 `PLATFORM_MEM_LIMIT` 12g（堆约 9g），`dts-dataservice` 内存上限 `DATASERVICE_MEM_LIMIT` 2g；备份调度以 `last_triggered_at` 条件更新认领计划，防止同一计划重复执行 | 已随 `409761173` 部署 25.38（平台 12g/池 50/调度 4、dataservice 2g 已生效）；单节点交付待甲方 `PG-142` 签认；性能待现场压测 |
| R3-09 | GAP-33 | 清洗原地改写 `ods_*`，可能被下次全量采集覆盖 | 同事务内由 `ods_*` 重建加工层表 `dwd_<名>_cleansed` 并在副本上清洗，贴源表不改写；副本不带默认值，不阻塞采集重建 ODS | `65a35c533` 已提交，本机 PostgreSQL 16 验证 SQL 语义；已随 `409761173` 部署 25.38，待实机验证 |
| R3-10 | GAP-21 | 2.3.2.8-6 要求 EXCEL、PDF、WORD：报表工厂无 Excel 输出，卡片无 Word（分析报表已有 Word） | 报表工厂补 Excel（`.xlsx`：报告页按章节逐行、Markdown 表格展开为单元格，摘要页列运行元数据）；卡片详情、卡片编辑、语义卡片编辑页补“导出 Word”。分析、卡片、语义卡片、报表工厂现均可导出 Excel/CSV、Word、PDF | `c8bd2ce77`、`3d38e596a` 已提交；已随 `409761173` 部署 25.38，待页面验证 |
| R3-11 | GAP-08 | 2.3.2.1-2 文件分组：三轮复核误判为无独立分组 | 更正：数据标准页“标准文件”页签（`StandardDocumentsPanel`）已支持新建标准文件分组、按分类筛选和搜索，无代码缺口 | 待现场确认口径与页面验收 |
| R3-12 | GAP-11 | 2.3.2.2-4 填报导入不支持旧版 `.xls` | `DataFillingService` 按 OLE2 魔数、`.xls` 扩展名或 `application/vnd.ms-excel` 识别并经 `WorkbookFactory` 解析；上传控件接受 `.xlsx,.xls,.csv` | `3d38e596a` 已提交；已随 `409761173` 部署 25.38，待页面验证 |

> **2026-12-04 复核小结（`3d38e596a`）**：R3-04/09/10/12 已提交，待 25.38 构建部署；R3-01/02/03 已随 `066c2e8b9` 部署，待复测；R3-05、R3-11 无代码缺口，待确认验收口径；R3-06 待目标系统接口规范；R3-07 `dts-mdm` 已纳入正式构建与部署配置；R3-08 已定单实例（决策 A）并完成配置与备份认领修复。各 Story 已补齐协议原文、GAP 问题、验收口径与代码状态，条款覆盖总表见 [F1 README](features/F1-协议差距快速补齐与交付/README.md) 第 0 节。

> **2026-12-04 部署小结（`409761173`）**：25.38 重启后恢复原状，再以补丁 `20261204-v225-r308-mdm-409761173` 升级 8 个应用镜像（含首次上线的 `dts-mdm`），`check` 通过；R3-04/07/08/09/10/12 与 32 个审计码补登记均已部署，待页面与实机复测。记录见 [25.38 部署](review/20261204-2538-r308-mdm-deploy-409761173.md)。

## 最新复核

25.38 的图形编排自 `d9b617551` 批次开始现场验证。现有测试账号已通过现场混合编排的编译和预演，实际采集调度、脚本执行、双目标落库和真实浏览器操作仍待现场验收。[ARM64 部署与认证验证记录](review/20261203-2538-graph-orchestration-deploy-d9b617551.md)

| GAP | 本机补齐的行为 | 现场验收 |
|---|---|---|
| GAP-09（PG-007） | 有内容的日志全部解析失败时，手动落地和采集任务均在写入 ODS 前停止。预览和落地拒绝均能看到异常行诊断。 | 合成 NGINX 日志的 API 拒绝和 Chrome 95 预览均通过。Chrome 95 新表计划在生效环节返回 422，执行详情和真实源定时任务待验。 |
| GAP-13（PG-032） | 新增资产关系时执行关系定义的基数约束，收窄定义前检查已存在的关系。并发提交通过同一关系定义行串行检查。 | 在元数据管理页面配置基数并验证资产关联保存。 |
| GAP-21（PG-057/058） | 报表工厂按大屏版本统计所有页面的组件。PDF 和大屏服务端渲染使用内置中文字体，导出携带文件封签。设计器导出重试保留选中的页面。 | 中文多页报表和封签已通过 HTTPS 实测。Chrome 95 第二页导出和重试通过，编辑器弹窗提示有误；报表工厂页面在现有账号下显示 403。 |
| GAP-22（PG-059） | 平台 API 5xx 按当前实例的请求增量计算。启停规则保留统计窗口和其他配置，无请求时保留已有告警状态。 | 单实例一分钟规则触发、确认和自动恢复已通过 HTTPS 和 Chrome 95 验收。实际网关场景的异步超时和 HA 多副本聚合待专项验收。 |

本轮本机验证通过 54 项平台测试、36 项采集测试、18 项 Analytics 测试、38 项 Vitest 测试及 8 项前端源码契约。元模型并发约束在本地 PostgreSQL 17.6 验证，仓库 35 项交付契约和 Chrome 95 目标构建通过。

25.38 已正式部署 `190af3ddd`。坏日志中文诊断、中文报表 PDF、大屏 PNG/PDF 封签及 API 5xx 告警闭环均通过现场复测。[最终部署与复测记录](review/20261204-2538-site-retest-190af3ddd.md)

Chrome 95 已完成本轮告警、日志预览、大屏导出和第二页重试操作，并记录离线计划生效、弹窗提示及页面访问权限现场结果。[Chrome 95 页面验收](review/20261204-2538-chrome95-ui-retest.md)

`7421d6df9` 批次验证了元模型定义维护和多页报表等基础能力，留下了本次处理的四项现场问题。[前次部署与实测记录](review/20261203-2538-gap-deploy-7421d6df9.md)

## F7 PostgreSQL 计算结果同步到达梦

新增产品 Feature `V225-F7` 已登记为 `DRAFT`，共 3 个 Story、10 个 Task。先准备达梦真实环境与代表性结果表，跑通一张表从 PG 到达梦暂存，再交付按批次对账、事务发布和恢复。随后在正式 ARM64 交付物上取得达梦实库验收证据。 [F7 计划和任务](features/F7-PostgreSQL结果同步达梦/README.md)

## F8 模型变更联动与独立试算

由 `v2.2.4` Sprint 109 `F3/S18` 迁入并评审完善的 Feature `V225-F8` 已登记为 `DRAFT`，共 3 个 Story、9 个 Task。以“大模块（`modeling_warehouse_plan`）为唯一构建单位、版本号仅作记录、三态快照隔离、临时 Schema 隔离编译与 `EXPLAIN`、构建失败自动阻断日常调度、Airflow 动态拉包与互斥排队、正式离线包与轻量 `.sql` 双通道导入”收口 `S10DC-441` 根因，并通过只读 State-Pull 状态契约与 `V225-F7` 解耦。先在 `S1/T01` 确认 6 项决策并完成只读存量盘点，再进入开发与四阶段验证。 [F8 计划和任务](features/F8-模型变更联动与独立试算/README.md)

## F9 OpenMetadata 与 DTS 分工落地

`V225-F9` 处于 `IN_PROGRESS`，共 5 个 Story、19 个 Task。D1–D8 和现场只读基线已归档。DTS 已接入元数据定时同步、结构采集状态以及授权资产的字段探查结果。25.38 待配置令牌及准备隔离样本，完成分页同步、审批、OM 端探查数据保护和数仓负载验证。字段血缘待同一次 dbt 构建产物进行对比，确认有收益后再开发导入。正式 ARM64 构建、容器部署与真实页面验收待执行。 [F9 计划和任务](features/F9-OpenMetadata与DTS分工落地/README.md)

## 历史批次 `8e2337879`

此批次在 `116.204.25.38` 构建并部署过 7 个 ARM64 镜像。详见 [构建与运行态记录](review/20261203-2538-arm64-build-deploy-8e2337879.md)。

> **四阶段状态（截至 `066c2e8b9`）**
> - **阶段 1（G2）**：主体完成，存在上表 R3-01～R3-09 未闭合项。
> - **阶段 2（G3）**：`066c2e8b9` 已按同一 SHA 构建全部 7 个 ARM64 应用镜像（批次 `20261204014530`）并产出全量镜像补丁包 `dts-patch-20261204-v225-full-066c2e8b9.tar.gz`（SHA-256 `624de67f1e99ad43780984fc5b4565d5c55bf8fc003c76757df900fe83254c04`），见 [同一提交全量部署记录](review/20261204-2538-full-deploy-066c2e8b9.md)。整套安装介质与双套光盘未制作。
> - **阶段 3**：7 个应用容器均运行 `066c2e8b9` 镜像，`upgrade.sh check` 通过。本次脚本生成的回滚备份含新镜像而非旧镜像，正式回滚来源改为 legacy-dist 历史归档（见部署记录）。存量 Keycloak `S10` realm `--apply` 加固待确认。
> - **阶段 4（G4）**：GAP-09/21/22 已做部分现场与 Chrome 95 页面验收，其余未执行。

---

## 1. G2（阶段 1）提交与交付文档台账（`01d6180f1` → `ab2ab9163` + R6-2；后续提交见“最新复核”）

| 批次 / 提交 SHA | 覆盖 GAP / Task | 核心工程落地与本机验证结果（阶段 1 — PASS） |
|---|---|---|
| **`01d6180f1`**（二轮文档基线） | 45 条 GAP / 144 项 PG | 对齐 `protocol-gap-review-20261202.xlsx`，归档 `review/20261202-v2-gap-review-4f6238c41.md`，刷新 F1–F6 与 52 份 Task 方案及 `protocol-gap-task-matrix.csv`。 |
| **`5f8ee964d`**（Wave R2-0 P0 + Batch A P1） | `GAP-14`、`GAP-23`、`GAP-37`、`GAP-17/39`、`GAP-40`、`GAP-08`、`GAP-02`、`T031`、`GAP-45`、`T059` | 创建审批消费/维护者分级放行/归档收回/State-Pull `data_volume`；Keycloak 数值正则与防爆破全项校验（fail-closed）；防重复临时销毁覆写；剥离标准质量 SQL `LIMIT 1000`；问题单自动派单 `assignedTo` 与被指派人处理；标准附件部分唯一索引与悲观锁；`bi_report_link` `published_at`/`publish_seq`；F2 跨页批量发布按需补拉摘要；`benchmark-dts-api.sh` `mixed_core` 500 QPS 5 分钟门禁；修正交付手册构建机为 `116.204.25.38`。 |
| **`0e0df46c8`**（Batch B Wave R2-1 P1） | `GAP-11`、`GAP-36`、`GAP-22`、`GAP-42` | 填报校验失败禁覆写草稿/`DATE`+`BOOLEAN` 校验/CSV 导入/存量 `portal_menu` 幂等升级；资产目录 SQL 下推与分页突破 5,000 上限；监控探测端口与内部令牌、按规则 ID 告警恢复与时间窗口、三处审计过滤器防绕过；内置 36 套离线 GeoJSON 地图（3.27 MB）消除公网依赖。 |
| **`96d1e7b9a`**（Batch C Wave R2-2 P1） | `GAP-10/31`、`GAP-35`、`GAP-33`、`GAP-13` | 实时采集 PK 模式有界回看 + Upsert 防同水位低主键漏采、无主键 >10,000 行 PG 分页排空与非 PG 显式报错、多源同步策略能力矩阵；原生 `.xlsx/.xls/.csv` 数据标准直接导入与模板下载；State-Pull `QualityRuleCleansingService` 规则匹配清洗/预览/受控执行；自定义元模型 5 表（`20261202_14`）、API 与前端「元模型管理」页签。 |
| **`8924551d0`**（Batch D Wave R2-2 P1） | `GAP-15`、`GAP-16`、`GAP-38`、`GAP-21`、`GAP-43`、`GAP-12` | 绑定源库采样与显式状态、脱敏目标表写鉴权与实写行数；JDBC 增量无时间列表降级全量与删行跟踪、`bin/dts-backup` 补 `app-data.tar.gz` 与 `--restore` 隔离恢复；单一 `DatasetRowColumnPolicyEvaluator` 统一收口 6 通道行列权限与脱敏；自建分析/卡片/报告工厂 PDF 导出与大屏服务端 PDF 渲染；大屏多页模板 3 列持久化 + `infra_screen_image_asset` 素材库；沙箱脚本执行器与多目标/`SCRIPT`/`QUERY`/`BULK_LOAD` 轻编排层。 |
| **`4cfd63680`**（Round 3 Batch 1 P0 & 核心 P1 接线） | `GAP-38`、`GAP-19`、`GAP-09`、`GAP-34A`、`GAP-31`、`GAP-33`、`GAP-40`、`GAP-18`、`GAP-17/39`、`GAP-12`、`F3 PJM r8` | `dts-analytics` 全查询链路消费 `/policy`；开放元数据/字典/受控写入接线；直采结构化文件、JSONB 入湖、API 分页全量快照与 Kafka 入湖闭环；`QualityCleansingModal`、告警恢复时间戳（`20261202_16`）、`ModelTransformPipelineOrchestrationService` 与画布/脚本页接线；PJM r8 重打包与 `PjmR8DeliveryPackageContractTest`。 |
| **`c6fcc9eab`**（Round 3 Batch 2 P1/P2 & `GAP-24` 方言） | `GAP-16`、`GAP-15`、`GAP-02`、`GAP-08`、`GAP-14`、`GAP-22`、`GAP-21`、`GAP-20`、`GAP-44`、`GAP-43`、`GAP-41`、`GAP-24`、`T035` | `SqlDialectHelper`/`JdbcDetailsResolver`/`AnalysisSqlCompiler`/`SemanticQueryService`/`AddaxJdbcConfigNormalizer`/`AirflowDagService`/`JdbcMetadataService`/`DbtTargetConnectionFactory` 信创与多库方言及驱动推断；指标自定义扩展属性（`20261202_17`）及前后端；公开屏多比例适配（`PublicScreenPage`/`ScaleAdapter`）；大屏可见性/联动高亮/画布快照/多页模板画廊；备份恢复与敏感检测前端收口。 |
| **`d413da9a8`**（Batch R4-1 剩余代码与采购域离线包） | `GAP-30`、`GAP-32`、`GAP-34B`、`GAP-18`、`GAP-31`、`GAP-21`、`GAP-01/05/06` | 主题域多层级父子与业务对象建模（`20261202_18`、`SubjectDomainHierarchyTest` 及前端树编辑器）；非结构化业务文件资产库（`20261202_19`、`UnstructuredAssetService`、`UnstructuredAssetPanel`）；跨库融合护栏 `ModelExecutionTargetSourceFence`；质量预警转派通知（`PlatformNotificationQueryService`）；API 业务键 Upsert 与 Kafka Upsert/SSL 增强；卡片/语义卡片直接 PDF 导出；构建并入库 `procurement-dbt-model-20261202-r1-integrated.zip`（12 模型/3 外部 ODS 源/46 测试/零漂移）及 `ProcurementDeliveryPackageContractTest`。 |
| **`b226dfb35`**（Batch R5-1 最终代码/HA-LB/MDM/帮助/采购质量） | `GAP-32`、`GAP-35`、`GAP-26/27`、`GAP-04`、`GAP-01/05/06`、`T067`（`PG-077`） | 多源融合引导接入（`SuggestedIngestionActionButton`、`ModelSpecSourceValidationAdapter`、`useAccessPlanWizard`）；元数据标准 Excel 直接导入弹窗（`MetadataStandardImportModal`）；无状态多节点 HA/LB 编排与核验（`docker-compose.ha.yml` + `bin/dts-ha-check.sh`）；独立 `dts-mdm` 容器化与离线构建（`builds/dts-mdm/Dockerfile{,.offline}` + `docker-compose.mdm.yml` + 正式发布配置草案）；在线帮助中心全量更新至 v2.2.5（`HelpCenterPage`/`helpTopics.ts`）；外部系统连接器注册表增强（`ConnectorRegistryService`）；新增 16 条采购域数据质量规则（`procurement-quality-rules.json`）及 `ProcurementGovernanceAssetsContractTest`；`bin/verify-delivery-manifest.sh` **`checked=383 missing=0 mismatches=0`**。 |
| **`5653d35e3`**（Batch R5-2 全套 16 份正式交付文档与台账同步） | `PG-068/069/076/084/086/089～097/099` 及 144 项矩阵 | 将全部协议正式文档独立成册为 `docs/delivery-v2.2.5/01..16`（补齐 `09` 项目交付清单、`10` 总体实施方案、`11` 九类数据治理制度、`12` 数据标准体系与主数据实例、`13` 需求规格说明书、`14` 内部测试计划与报告、`15` 三员操作及系统维护手册、`16` 部署问题知识库），并全量同步总索引、验收签收台账、Sprint 113 文档及 144 行 `protocol-gap-task-matrix.csv`。 |
| **`ab2ab9163`**（Batch R6-1 对抗审计 P0/P1 代码加固） | `GAP-04/09/10/12/15/17/18/19/21/22/23/24/30/31/32/33/34B/36/38/39/40` | 覆盖 86 文件（+7,815/-640 行）对抗审计深度加固：① `dts-admin` Keycloak 安全策略接口访问控制（`SecurityConfiguration`、`AdminKeycloakSecurityPolicyAccessTest`）；② `dts-analytics` 全链路 RLS/列脱敏/字段值/大屏合规与预热缓存/报表导出/多库方言加固（`QueryExecutionFacade`、`ScreenComplianceService`、`FieldValuesService`、`ScreenWarmupService`、`CardResource`、`ReportFactoryService`、`SqlDialectHelper`）；③ `dts-ingestion` 直采文件、API 快照配置与采集任务校验加固；④ `dts-platform` 受控写入（`SvcApiQueryService`）、脱敏函数与多方言 SQL、资产标签/非结构化资产、质量规则清洗与告警工单、连接器与数据源选择、图形化加工多源策略与编排（`ModelPipelineSourcePolicy`、`ModelTransformPipeline`）及运维告警加固；⑤ `dts-platform-webapp` 图形管道编辑器、主题域树、连接配置与 Kafka MQ 弹窗单测补强。 |
| **Batch R6-2**（对抗审计文档、压测规范与台账一致性校准） | `PG-030/068/069/077/081～086/093` 及全仓交付索引 | ① `07` 压测手册完整对齐 `scripts/benchmark-dts-api.sh` 全部 4 类场景（含 `mixed_core --duration-sec 300 --warmup-sec 30`、分离令牌与严格 `<1%` 错误率门禁）；② `03` 部署手册修正不存在的 `docker-compose.yml` 为 `-f docker-compose-app.yml` 并对齐 `bin/dts-backup` `.env`（`PG_DB_*`/`DTS_BACKUP_ENV_FILE`）前置约束；③ `13` SRS 修正 4 项事实偏差（在线帮助 24→23 主题、14→16 份正式交付文档、补全直连 `12`/`14`/`16` 交叉链接、`QualityCleansingModal` 实际挂载页 `/governance/rules/runs/:runId` `RunPages.tsx`）；④ 刷新 Sprint 113 `README.md`、`remaining-work.md`、交付总索引、`14`/`16`/`08`/`09` 与 144 行 CSV，全量 0 断链与 CSV 结构校验通过。 |

---

## 2. 正式交付与现场验收剩余事项（G3 & G4）

### 2.1 G3（阶段 2）：远程鲲鹏 `116.204.25.38` ARM64 正式构建与出包

| 序号 | 事项 | 当前状态 | 阻塞 / 前置条件与退出标准 |
|---|---|---|---|
| 1 | **旧鲲鹏 `116.204.25.38` 连通性与源码同步** | `d9b617551` 已同步、构建并部署 | 后续构建时确认 `/opt/s10-stack/v2.2.5` 分支与干净工作区，快速前移到已推送的交付 SHA 并核对。 |
| 2 | **ARM64 正式镜像构建、离线 dbt 包核验与双套光盘介质导出** | **PENDING（已有服务子集补丁，整套正式包未产出）** | 严格按仓库根目录已提交的 `imgversion.conf`（含 F6 `dts-mdm:1.0.0`）通过仓库正式入口构建全部 `IMAGE_DTS_*` 与自有运行时镜像；逐项核对源码 SHA、镜像 ID/Digest、构建清单与 SHA-256；复核 7 套离线 dbt 包（含 `pjm` r8、`procurement` r1）在 ARM64 环境一致性。产出含源码与补丁的两套正式安装介质（`PG-106`）。 |

### 2.2 G4（阶段 3）：纯部署目录 `/data/dts-stack` 容器部署与升级演练（**补丁已部署；整套正式包升级未执行，须经用户确认**）

| 序号 | 事项 | 当前状态 | 前置条件与退出标准 |
|---|---|---|---|
| 1 | **正式交付包升级部署与 Keycloak `S10` realm 基线加固** | **PENDING（须经用户确认）** | 仅通过阶段 2 正式交付包升级 `116.204.25.38:/data/dts-stack`（及现场测试/正式双环境 `PG-067`）；执行 `bin/dts-keycloak-apply-security-policy.sh` 完成存量 `S10` realm 口令/防爆破加固；执行 `bin/dts-upgrade` / `upgrade.sh check`、Liquibase `20261202_01`～`20261202_19` 迁移核验与回滚演练（`PG-070/132/135`）。 |
| 2 | **F5 部门编码升级演练与 F6 组织人员真源切换** | **PENDING（须经用户确认）** | 在备份副本演练 `bin/dts-dept-code-unify.sh audit-all/migrate/rollback/complete`。F6/S4–S5 按 [部署手册 §5.2](../../../docs/delivery-v2.2.5/03-deployment-ops-backup-and-migration.md#52-独立主数据模块部署与-state-pull-平滑切换dts-mdm--v225-f6) 使用 `bin/dts-mdm-migrate.sh` 演练影子迁移与对账，生产切换前须经用户确认。 |

### 2.3 G4（阶段 4）：真机页面验收、真机/真库/外部系统联调、实机压测、甲方确认与第三方测评签收（**部分页面已验收，其余待执行**）

| 归属 | 对应 GAP / PG | 阶段 4 现场验收与外部签收退出条件 |
|---|---|---|
| **真实浏览器与全模块页面验收** | `GAP-02/08～23/30～44`、`F2`～`F6`、`PG-071/072/077/078` | 在 `116.204.25.38` 及指定信创 CPU/OS、Chrome 95 / 360 极速（78+）/ 奇安信浏览器逐项实机回归（覆盖 45 条 GAP、F2 跨页批量发布、F3 PJM 目标屏 TC11/12/17/22、F5/F6 权限与目录核对、`bin/dts-backup --restore` 隔离恢复演练等），补齐实机截图。 |
| **平台主数据查询首期验收** | [F6/S6](features/F6-独立主数据模块/stories/S6-平台主数据查询/README.md) | 通过「数据治理 → 主数据管理」验证组织机构和人员目录查询，核对真实目录、权限正反用例和读取故障表现，回归管理端入口。现场使用现有目录源即可验收。 |
| **平台数据域与 ERP 来源验收** | [F6/S7](features/F6-独立主数据模块/stories/S7-业务数据域与ERP来源/README.md) | 核对实际可见的数据域、资产目录筛选和权限。ERP 来源先核对现场空态，实际来源在登记连接之后联调。 |
| **通用主数据管理子系统验收** | [F6/S8–S13](features/F6-独立主数据模块/README.md) | S8 关闭设计差距 `G-01`–`G-07` 与 `G-10` 防回归、退出测试对象并验证配置化定义，S9 按定义完成记录审批与生效（含 `G-11`），S12 联合验证最小授权快照。执行顺序与估算见 [F6 本期执行计划](features/F6-独立主数据模块/README.md)。S14 待办同步（`S14/T03`）已通过本机验证，四服务协同部署和现场验收（`S14/T04`）待完成。S10–S13 继续接入来源、质量处置、归并、增量分发、对账与恢复。`G-12`–`G-23` 由 S15–S21 承接，首个实现切片为 S15 在线取号。S12/S17 启用真实数据前须联验 S21 最小字段权限。另由 S10/S11 承接 `G-24`，S14/T03 承接 `G-25`，`G-26`–`G-30` 为候选，`G-31` 为非目标。使用两个授权域的不同对象和现场角色验收。目录迁移和 v1 兼容按 S4/S5 单独跟踪。 |
| **真机性能压测与异常故障演练** | `GAP-45`（`PG-081～085`、`PG-134`） | 基于 ARM64 正式包运行 `docs/delivery-v2.2.5/scripts/benchmark-dts-api.sh`，实测并归档 1,000 在线 / 200 并发 / 单表 ≤3s / 复杂 ≤6s / `mixed_core` 5 分钟 ≥500 QPS 稳态原始日志与异常故障演练记录，填回 [14-internal-test-plan-and-report.md](../../../docs/delivery-v2.2.5/14-internal-test-plan-and-report.md)。 |
| **外部业务系统与信创四库真机联调** | `GAP-02/04/07/24`（`PG-066, 073～074, 107～112, 136`） | 待甲方提供真实环境完成：用友 ERP 账套（OPM）、PLM、QMIS、线下业务数据、一体化平台人员组织主数据、第三方 OpenAPI 消费、多系统 SSO、PKI/CA USBKey 真机登录，以及达梦/Oracle/MySQL/SQL Server 四库接入分析实测并签字。 |
| **采购/项目/财务等业务域真实源对账** | `GAP-01/05/06/28/29`（`PG-100～105, 140`） | 接入甲方真实业务源完成采购域 3 主题（计划执行/供应商履约/合同签订进度，12 模型 + 16 质量规则 + 3 大屏）及 PJM/财务等既有域 ODS→指标→驾驶舱三方对账，取得指定驾驶舱清单与治理成果签收。 |
| **甲方书面口径确认（`PG-142`）** | `GAP-24/25/26/27/30/31/32/34`、`PG-073/075/079/080/109/142` | 取得甲方书面确认：目标信创运行库型号版本（`PG-073`）、BI 行业技术标准口径（`PG-075`）、多节点 HA/LB（`PG-079/080` △；若启用则于多节点执行 `bin/dts-ha-check.sh --live` 实测）、QMIS 阶段口径（`PG-109`）及剩余平台业务边界，涉范围调整统一签署 `PG-142` 书面确认单。 |
| **16 份正式文档定稿、现场履约与第三方安全测评** | `GAP-03/23`（`PG-063～065, 067～070, 076, 084, 086～099, 106, 113～119, 141～144`） | ① 刷新 16 份正式文档（`docs/delivery-v2.2.5/01..16`）最终 ARM64 SHA/镜像 ID 与实机截图，导出兼容 Office + 盖章 PDF，交付纸质 1 套 + 不可擦写光盘 2 套并评审签收；② 配合甲方指定测评机构完成离线/在线安全及密评测评并归档正式报告（`PG-064/065`）；③ 由项目经理补齐涉密资质、驻场团队与专家、保密交底、现场培训签到、T0 里程碑、质保承诺与客户总验收签字归档。 |

---

## 3. Gate 状态总览（截至 `9bb2c8bf4`）

| Gate | 当前状态 | 准确说明与退出条件 |
|---|---|---|
| **G0 需求及可运行基线** | **STAGE1_DONE（远程待重建部署）** | 全部 P0/P1 安全、RLS/脱敏与生命周期门禁已在 `5f8ee964d`～`ab2ab9163` 源码收口并通过本机验证；待整套正式包升级部署与存量 Realm 加固闭环。 |
| **G1 设计与验收计划** | **STAGE1_DONE（待甲方书面定版外部口径）** | 45 条 GAP 源码实证、52 份 Task 方案及 16 份正式交付文档底稿均已定稿并通过 Batch R6-2 事实校准与 0 断链核验；尚待甲方在阶段 4 书面确认目标信创运行库（`GAP-24`）、BI/集群（`GAP-25～27` △）、QMIS 与采购域真实源范围，并提供外部系统联调环境。 |
| **G2 源码、阶段一测试与文档正文底稿** | **主体完成，存在未闭合项** | 45 条 GAP 主体源码、7 套离线 dbt 包（`checked=383 missing=0 mismatches=0`）、16 份文档底稿与 144 项矩阵已完成；R3-01～R3-09 未闭合。 |
| **G3 ARM64 正式构建与出包** | **同一 SHA 全量镜像已构建部署，安装介质未制作** | `066c2e8b9` 全部 7 个应用镜像已在 25.38 构建并部署（[同一提交全量部署记录](review/20261204-2538-full-deploy-066c2e8b9.md)）。最终交付仍须按冻结 SHA 制作整套安装介质与双套光盘。 |
| **G4 容器部署、现场联调与业务终验签收** | **部分页面已验收，其余未执行** | 待 G3 整套正式包产出并经用户确认后升级部署，再完成 Chrome 95 / 360 / 奇安信全量验收、外部系统与四库联调、真实源对账、500 QPS 实机压测、甲方书面口径（`PG-142`）、文档与介质签收及安全测评。 |

---

## 4. 历史记录：2026-12-02 一轮修复与旧基线远程构建存档（`f47a5f25e` → `4f6238c41`）

- **一轮 18 项代码缺陷（`f47a5f25e`–`f5e0ddae3`）**：修复 `dts-platform` `application.yml` 重复键、`MdmChangePullSyncService`/`MdmDirectoryPullClient` 构造注入歧义、`PortalMenuImplementationOrderSeedContractTest`；收口填报任务快照/部门隔离、附件默认隐藏与元数据暂存审批、脚本提交后执行、脱敏数据集绑定、备份非空制品校验、质量告警状态与通知权限、开放写入绑定源、监控指标、F2 批量 `PARTIAL`/删除预检、F1/S9 大屏条件触发/定时器、F5 `dryRun` 只读事务与严格模式、F6 JSON `payload` 与 `xid8` 并发保护、PJM r8 初版重打包与 `verify-delivery-manifest.sh` 缺件阻断。
- **一轮 4 组功能补齐（`4f6238c41`）**：落地 `JdbcBackupSnapshotExecutor` 与校验/演练 API/UI（GAP-16）、`PUT /api/keycloak/realm/security-policy` 与 `bin/dts-keycloak-apply-security-policy.sh`（GAP-23）、标准附件 `includePending`/`withdraw` 与工作台 SSO/外部待办/需求反馈（GAP-08/02）、默认关闭的 `MdmAuthorityWriteClient` 与跨服务只读 `audit-summary`/`audit-all`（F6/F5）。
- **一轮旧基线远程构建与部署存档**：`f5e0ddae3` 已在 `116.204.25.38` 完成 7 个 ARM64 应用镜像构建与 `dts-patch-20261202-v225-r2` 补丁升级，`upgrade.sh check` 检查通过；此后 `4f6238c41` 至 `ab2ab9163`（含 Batch R5-2、R6-1、R6-2）的全部增量修复均尚未在 `25.38` 重建部署。
