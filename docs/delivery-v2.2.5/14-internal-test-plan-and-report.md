# DTS 数据管理平台 v2.2.5 内部测试计划与阶段一测试报告

- **文档编号**：`DTS-V225-TEST-014`
- **对应协议条款**：`2.4.1-7`（内部测试报告）、`2.3.3.5-1`（性能、容量、可用性与异常测试）、`五-2-2`（验收测试要求）
- **对应跟踪编号**：`PG-081`、`PG-082`、`PG-083`、`PG-084`、`PG-085`、`PG-086` / `T087`、`T076`、`T122`
- **源码与配置基线**：分支 `v2.2.5`，Git HEAD `ab2ab9163`（在 `b226dfb35` 全量功能收口与 `5653d35e3` 16 份正式交付文档基础上，完成 **Batch R6-1 对抗审计 P0/P1 加固** 及 **Batch R6-2 文档/脚本/台账校准**，含 PJM r8 与 Procurement r1 离线 dbt 交付包）
- **编制与刷新日期**：2026-12-03

> [!IMPORTANT]
> **四阶段测试与验证诚实边界声明（严禁跨阶段宣称完成）**
> - **阶段 1（源码级单元/组件/PG 17.6 集成/契约/前端构建与交付清单校验）**：**已在本机基于 `v2.2.5 @ b226dfb35` 全量基线与 `ab2ab9163`（Batch R6-1 对抗审计加固）真实执行并通过**，本文 §3 所列基线精确统计为 `b226dfb35` 实测数据，§3.1 单列 `ab2ab9163`（Batch R6-1）新增对抗回归套件与 Batch R6-2 静态一致性核验结果。
> - **阶段 2（远程鲲鹏 `116.204.25.38` ARM64 正式构建与离线交付包导出）**：**未执行（`NOT_RUN / PENDING`）**，须待目标鲲鹏节点按正式 `imgversion.conf` 在干净工作区完成构建并登记 Image ID / Digest 与 SHA256。
> - **阶段 3（纯部署目录 `116.204.25.38:/data/dts-stack` 容器部署与整栈联调）**：**未执行（`NOT_RUN / PENDING`）**，须经用户确认后由正式交付包完成部署与升级验证。
> - **阶段 4（真实页面验收、500 QPS 实机稳态压测、360 极速/奇安信浏览器真机回归与指定机构安全测评）**：**未执行（`NOT_RUN / PENDING`）**，所有待执行现场项均在 §5 单列并附签字验收表，**严禁在实机取证前填写或编造任何阶段 2–4 结果**。

---

## 1. 测试目标、范围与环境基线

### 1.1 测试目标
1. 验证 `v2.2.5 @ ab2ab9163` 对技术协议 35 项核心平台功能条款、统一门户/工作台及涉密安全合规要求的源码级实现完整性与回归稳定性。
2. 验证后端 6 个服务（`dts-admin`、`dts-mdm`、`dts-dataservice`、`dts-analytics`、`dts-ingestion`、`dts-platform`）、前端 2 个应用（`dts-admin-webapp`、`dts-platform-webapp`）、PostgreSQL 17.6 全量 Liquibase 迁移脚本、离线 dbt 交付包（PJM r8、Procurement r1）、交付清单校验脚本与 HA/LB Compose 叠加配置的质量门禁。
3. 明确阶段 2–4 在鲲鹏 ARM64 实机与甲方现场双环境开展的功能、接口、安全、兼容、高可用与性能稳态压测执行计划及 PASS/FAIL 判定标准。

### 1.2 测试环境划分

| 环境类别 | 主机/目录 | 架构与运行基线 | 承担测试范围 | 当前状态 |
|---|---|---|---|---|
| **阶段 1：本机研发与集成测试环境** | 本地工作区 `/opt/prod/s10/v2.2.5`（分支 `v2.2.5 @ ab2ab9163`） | JDK 21 + Maven + Node 22/pnpm + Docker 隔离 `postgres:17.6` + `dts-dbt:1.10.0` | 单元测试、组件/契约测试、Java 21 `modernizer` 检查、真实 PG 17.6 Liquibase IT、离线 dbt 包 `dbt build` 校验、前端 `tsc`/Vitest/Biome/Chrome 95 legacy 构建、交付清单与 HA 配置检查、对抗审计加固回归与文档链接/CSV 完整性检查 | **已执行并全部 PASS** |
| **阶段 2–3：远程鲲鹏构建与部署验证环境** | `116.204.25.38`（同步目录 `/opt/s10-stack/v2.2.5`，纯部署目录 `/data/dts-stack`） | `linux/arm64`（华为鲲鹏）+ 银河麒麟 V10 / openEuler + `imgversion.conf` 正式镜像 | ARM64 正式构建、离线包导出、`docker compose` 整栈启动、升级回滚、`bin/dts-ha-check.sh --live`、`bin/dts-backup --restore` 隔离恢复、实机压测 | **PENDING（待执行）** |
| **阶段 4：甲方现场测试与正式双环境** | 甲方现场双套环境（纯部署目录 `/data/dts-stack`） | `linux/arm64`（信创服务器）+ 甲方终端（360 极速/奇安信/UOS/麒麟桌面） | 真实页面业务验收、ERP/PLM/QMIS/一体化平台/PKI 真机联调、四类信创库接入实测、第三方指定机构离线/在线安全测评 | **PENDING（待现场）** |

---

## 2. 完整内部测试计划与测试设计矩阵

### 2.1 功能测试计划（覆盖 35 项平台条款 + 门户 + 安全治理）

| 测试域 | 覆盖协议能力与核心对象 | 核心测试场景与判定要点 | 阶段 1 覆盖方式 | 阶段 3–4 实机覆盖重点 |
|---|---|---|---|---|
| **F-01 统一门户与工作台** | 个人工作台、需求反馈、`NotificationBell`、待办中心、新报表发布通知（`GAP-02`） | 需求提单与受理追踪；延迟/重发布报表通过 `published_at`/`publish_seq` 准确触发 `NEW_REPORT` 通知；外部/审批/质量/填报待办统一聚合 | `ReportNotificationPublishSeqTest`、`NotificationAndQualityAlertConvergenceTest`、前端 Vitest | 真实用户登录门户端验证首页加载、通知已读同步与待办直达跳转 |
| **F-02 数仓规划与多层级主题域** | 业务分类、数据域（含采购域 `PROCUREMENT`）、多层级主题域树（`GAP-30`）、数据集市 | 树形主题域增删改移动、编码唯一性校验、父子防环约束、已挂载子域或模型阻断删除 | `SubjectDomainHierarchyTest`、`SubjectDomainHierarchy.test.tsx`、`planningProjectionService.test.ts` | 门户端树形交互、跨层移动与建设计划联动验证 |
| **F-03 数据标准与附件审批** | 术语/数据元/码表/计量单位、Excel/CSV 原生批量导入（`GAP-35`）、制度附件受控替换审批（`GAP-08`） | `.xlsx/.xls/.csv` 模板下载与安全预检导入；并发替换附件经部分唯一索引 `uk_std_att_pending_replace` + 悲观锁防止双 `ACTIVE`；审批前隔离不可见 | `DataStandardAttachmentApprovalIsolationTest`、`MetadataStandardImportModal.test.tsx` | 多用户并发替换审批、驳回留痕与标准-质量同步验证 |
| **F-04 多源数据采集与实时入湖** | JDBC/信创库、REST API、Kafka（含 TLS/SSL）、5 类离线文件（Excel/CSV/JSON+JSONB/XML/Log）、PK 回看 Upsert 与无主键 `ctid` 排空（`GAP-10/31`） | JSON/Log 直采落表与异常行定位；API 分页快照与主键 Upsert；Kafka 断点续传与 SSL 鉴权；PK 有界回看 `DO_UPDATE` 防同水位低主键漏采；PG 无主键 `ctid` 排空与非 PG 快速失败守卫 | `dts-ingestion` 全量回归套件、`ApiBusinessKeyUpsertTest`、`KafkaIngestionServiceUnitTest`、`RealtimeIngestionRunnerTest`、`ConnectorCapabilityServiceTest` | 真实外部数据库、Kafka Broker、OPM 接口与大文件上传采集验证 |
| **F-05 自定义数据填报** | 表单模板版本快照、部门任务派发、在线录入与 Excel/RFC-4180 CSV 导入校验、审核汇总入 ODS（`GAP-11`） | DATE/BOOLEAN/枚举/必填逐行校验；校验失败严格阻断且**不覆写**已保存草稿；按责任部门隔离；升级库自动补齐 `dataFilling` 菜单可见性 | `DataFillingServiceTest`、`DataFillingValidationTest`、`PortalMenuDataFillingUpgradeContractTest` | 跨部门派发、导入报错定位、审核通过落 ODS 端到端验证 |
| **F-06 图形化建模、脚本沙箱与 dbt 上线** | 12 类加工组件、多目标编排、跨库目标围栏指引（`GAP-32`）、Python/SQL/Shell 沙箱执行、跨页批量发布（`T031`）、质量门禁、离线 dbt 包导入 | 非法跨目标库表返回 `MODEL_SOURCE_OUTSIDE_EXECUTION_TARGET` + `SuggestedIngestionAction` 引导回流接入；`python3 -I -S` 受限沙箱真实执行与超时取消；PJM r8（243/243）与 Procurement r1（58/58）离线包导入契约零失配 | `ModelSpecSourceValidationAdapterTest`、`ScriptStudioSandboxRunnerTest`、`PjmR8DeliveryPackageContractTest`、`ProcurementDeliveryPackageContractTest`、`ModelWorkbenchCatalogList.test.tsx` | ARM64 容器内 Python 沙箱执行、Airflow DAG 调度与 `dbt build` 实测 |
| **F-07 资产目录、元模型与生命周期** | 海量目录检索无 5,000 条截断（`GAP-36`）、元模型自定义实体/属性/关系（`GAP-13`）、非结构化文件资产（`GAP-34B`）、创建/归档/回收站/永久销毁审批与真实数据量（`GAP-14/37`） | 参数化 SQL 下推与有界 K 路归并防族饥饿；创建/导入强制审批令牌或 `PENDING_APPROVAL` 暂存；归档自动撤权停任务；`RESTORED` 态保留归档按钮且防重复 `TRASH` 覆写原始恢复快照；非结构化资产密级清关 | `CatalogUnifiedAssetDirectoryScaleTest`、`CatalogLifecycleGap14And37Test`、`CatalogDatasetCreateApprovalGateTest`、`UnstructuredAssetServiceTest` | 真实数据集全生命周期流转、非结构化文件上传预览下载与越权拦截 |
| **F-08 数据质量、告警清洗与血缘** | 全量 SQL 质量核查无 `LIMIT 1000` 截断（`GAP-17/39`）、问题工单自动派发与转派（`GAP-18/40`）、规则驱动受控清洗（`GAP-33`）、告警自动恢复（`GAP-22`） | JSqlParser `LIMIT` 守卫保障大表违规行数精确计数；工单自动指派规则责任人并校验字段白名单；规则清洗预览校验和 + `ods_*` 来源守卫 + 加工层 `dwd_*_cleansed` 输出（贴源表不改写）+ `GovDataEditLog` 事务落库；复检通过回写 `recovered_at` | `QualityDatasetStatementExecutorTest`、`IssueTicketServiceAutomaticAuditTest`、`QualityRuleStandardSyncServiceTest`、`ProcurementGovernanceAssetsContractTest` | 真实大表质量巡检、违规触发告警、清洗执行与复检自动恢复验证 |
| **F-09 指标中心、BI 大屏与报表工厂** | 指标自定义扩展属性、多页大屏模板（`0059`）、6 类交互、36 套离线 GeoJSON 地图（`GAP-42`）、自适应缩放、卡片/大屏 PDF 与报告工厂 Word/Excel/PDF 导出（`GAP-21`） | 离线地图零外链同源加载；服务端部门权限 `IN ({{deptCodes}})` 与分子分母加权实时重算；采购域三主题大屏契约校验 | `dts-analytics` 586 单测 + `ScreenDeptBindingMigrationPostgresIT` 17/17、`geoJsonCache.test.ts` | 360 极速/奇安信浏览器渲染采购域三主题大屏、导出 `.docx`/`.pdf`/`.xlsx` |
| **F-10 独立主数据模块与运维监控** | `dts-mdm` 独立数据库与 State-Pull 切换（`V225-F6`）、部门编码统一迁移（`V225-F5`）、组件健康监控与自定义告警（`GAP-22`） | `dts-mdm` 18/18 单测与隔离性验证；`dts-admin` `/management/metrics/**` 内部令牌只读认证；自定义告警按规则环形窗口自动恢复 | `dts-mdm` 18/18、`AdminMetricsSecurityTest`、`OpsSystemMonitorAndAlertGap22Test` | `dts-mdm` 影子迁移对账与 `/ops/overview` 实时指标核查 |

### 2.2 接口测试计划（OpenAPI 与内部 State-Pull 协议）

| 接口类别 | 目标服务与典型端点 | 测试内容与断言要求 | 阶段 1 覆盖 | 阶段 3–4 覆盖 |
|---|---|---|---|---|
| **开放数据查询接口** | `dts-dataservice`：`POST/GET /openapi/data/v1/{code}` | JSON / XML / CSV 三格式输出、分页参数、字段映射、动态脱敏、密级上限 `maxLevel`、Token + IP 白名单 + 限流（429） | `dts-dataservice` 96/96 PASS | 真实外部应用令牌调用与压测 |
| **开放元数据与字典接口** | `dts-dataservice`：元数据目录查询、参考代码字典查询 | 按授权数据集与字典范围返回结构化元信息，未授权返回 403 并记六要素审计 | `dts-dataservice` 96/96 PASS | 联调外部系统拉取元数据/码表 |
| **开放受控写入接口（`GAP-19`）** | `dts-dataservice` → `dts-platform` `SvcApiQueryService` | 默认关闭（`allow_write=false`）；双白名单（应用写授权 + 可写列白名单）；单次 ≤200 行；INSERT 拒绝超调用方 `maxLevel` 密级行；UPDATE 在 `WHERE` 强制注入 `data_level` 与行过滤谓词 | `dts-dataservice` + `dts-platform` 写入门禁单测 PASS | 低密级应用尝试越权写入/篡改高密级行拦截实测 |
| **MDM 主数据开放接口** | `dts-dataservice`：`/openapi/mdm/v1/ping`、`/users`、`/depts` | 本地只读快照返回 `X-Data-As-Of`；上游 `dts-admin`/`dts-mdm` 宕机时仍保持 200 降级可用 | `dts-dataservice` 96/96 + `dts-mdm` 18/18 PASS | 停机注入 `ABN-04` 验证快照降级可用 |
| **内部 State-Pull 协议** | `dts-platform` ⇄ `dts-analytics`（行列脱敏策略）、`dts-admin`（`/management/metrics/**`、审计接收）、`dts-mdm`（增量拉取） | 内部服务令牌鉴权（缺失/伪造令牌 401/403）；JSON 契约反序列化与 fail-closed 降级；零跨库直连写 | `PlatformSourceReadPolicyClientTest`、`AdminMetricsSecurityTest`、`DatasetRowColumnPolicyEvaluatorTest` | 整栈容器网络内服务间调用链抓包与日志复核 |

### 2.3 安全测试计划（重点覆盖 `GAP-14/15/16/19/23/34B/38/40`）

| 安全项 | 对应 GAP / 合规 | 关键测试点与预期结果 | 阶段 1 验证状态 |
|---|---|---|---|
| **Keycloak 口令复杂度与防爆破校验** | `GAP-23` / `PG-061~062` | `KeycloakAdminRestClient` 严格正则校验 `length(>=10)`/大小写/数字/特殊字符/`passwordHistory(>=5)`/`notUsername` 与 `bruteForceProtected`/`failureFactor`/`waitIncrementSeconds`/`maxFailureWaitSeconds`；空回读一律 fail-closed（`readbackVerified=false`），禁止回退本地请求伪造合规 | `KeycloakRealmSecurityPolicyTest` PASS（`dts-admin` 536/536） |
| **跨 6 通道统一行列权限与脱敏** | `GAP-38` / `PG-038` | `DatasetRowColumnPolicyEvaluator` 统一计算行谓词、部门/密级守卫与 `maskingStrategies`，SQL IDE / BI / 大屏 / OpenAPI / 预览 / 导出 6 通道一致拦截与脱敏；`dts-analytics` 侧 `PlatformPermissionClient` / `QueryExecutionFacade` / `ScreenComplianceService` / `AnalysisPolicyPlanner` 全量消费策略 | `DatasetRowColumnPolicyEvaluatorTest`、`PlatformSourceReadPolicyClientTest`、`AnalysisPolicyPlannerTest` PASS |
| **资产全生命周期防绕过** | `GAP-14` / `PG-032~033` | 严禁无审批令牌直建受管数据集（自动落入 `PENDING_APPROVAL`）；收紧维护者审批旁路；归档同步回收访问授权并暂停调度任务；回收站防重复入站覆写快照 | `CatalogLifecycleGap14And37Test`、`CatalogDatasetCreateApprovalGateTest`、`DatasetDataAccessStrictMaintainerGateTest` PASS |
| **敏感值采样扫描、批量脱敏与隔离恢复** | `GAP-15/16` / `PG-039~043` | 采样扫描样例默认掩码留存不泄原值；批量脱敏严格校验目标表写权限与绑定一致性；`bin/dts-backup --restore-check` / `--restore --target-dir` 仅操作隔离库/目标目录，默认 dry-run，绝不覆写 `/data/dts-stack` | `SensitiveScanServiceTest`、`BatchMaskingJobAuthorizationAndIntegrityTest`、`SecurityBackupRealExecutionTest` PASS |
| **受控写入与非结构化文件密级清关** | `GAP-19`、`GAP-34B` | 写入接口拒绝超密级数据写入与越权更新高密级行；非结构化资产校验 50 MB 上限、扩展名白名单、SHA-256 及用户 `DataLevel` 清关 | `UnstructuredAssetServiceTest`、写入门禁测试 PASS |
| **全链路六要素审计与质量工单授权** | `GAP-22`、`GAP-40` / `PG-060` | 覆盖 `401/403/404/405/503/500` 异常请求，完整记录操作时间、源 IP、目标 IP、操作类型、受影响功能、异常原因及耗时；质量工单仅允许已认证处理人按白名单字段更新 | `AuditLoggingFilterTest`、`IssueTicketServiceAutomaticAuditTest`、`GovernanceResourceQualityAuditTest` PASS |

### 2.4 兼容性测试计划（浏览器与 6 类数据库方言）

| 兼容维度 | 目标矩阵 | 测试要点与验证方式 | 当前阶段状态 |
|---|---|---|---|
| **前端浏览器构建基线** | Chrome 95+、360 极速浏览器（内核 78+，含 86/95 极速模式）、奇安信可信浏览器 | 源码严禁 `.at()`、`Object.hasOwn()`、原生 CSS 嵌套、`:has()`、`@container` 及外部 CDN；`vite.config.ts` 默认开启 `@vitejs/plugin-legacy`（`chrome95` 目标）+ `unwrapCssLayers()` / `legacyCssFallbacks()`；离线 36 套 GeoJSON 地图本地加载 | **阶段 1**：`dts-admin-webapp` 与 `dts-platform-webapp` Chrome 95 legacy 构建均 PASS；**阶段 4**：360 极速/奇安信真机回归 `PENDING` |
| **6 类数据库方言兼容（`GAP-24`）** | PostgreSQL 17.6、达梦 DM8、人大金仓 KingbaseES、openGauss / GaussDB、Oracle、SQL Server（另兼容 MySQL） | `dts-ingestion` 驱动识别与水位线增量（含 Kingbase/openGauss 专项测试）；`dts-analytics` `SqlDialectHelper` 按引擎输出 `LIMIT N` / `FETCH FIRST N ROWS ONLY`（Oracle）/ `SELECT TOP (N) * FROM (...)`（SQL Server）；商用驱动统一由 `services/jdbc/` 挂载 | **阶段 1**：多库方言单测与 PG 17.6 真实库 IT 全部 PASS；**阶段 3–4**：甲方四类信创库实机连接测试 `PENDING` |
| **信创 CPU / OS 与容器引擎** | 华为鲲鹏 ARM64（`linux/arm64`）、银河麒麟 V10 / openEuler 22.03、兼容老版本 Docker 18.09 约束 | 容器配置声明 `seccomp=unconfined` 与 `nproc=65535`，脚本零 `docker exec -e` 调用 | **阶段 1**：静态脚本与 Compose 契约校验 PASS；**阶段 2–4**：实机安装回归 `PENDING` |

### 2.5 可靠性与高可用测试计划

| 可靠性维度 | 验证入口与配置 | 测试要点 | 当前状态 |
|---|---|---|---|
| **无状态多副本 HA 与 Traefik LB** | `docker-compose.ha.yml` + `bin/dts-ha-check.sh` | 校验 4 个无状态服务（`dts-dataservice`、`dts-analytics`、`dts-platform-webapp`、`dts-admin-webapp`）无 `container_name`/固定宿主机端口冲突、副本数 `>=2`、Traefik 主动健康检查路径与超时配置正确，`dts-platform` 保持单实例（R3-08 决策 A） | **阶段 1**：`./bin/dts-ha-check.sh --config-only` **4/4 PASS**；**阶段 3**：`--live` 实机故障摘除演练 `PENDING` |
| **PG 17 全量/增量备份与隔离恢复** | `bin/dts-backup`、`services/dts-pg/conf/pg17-incremental-backup.conf` | 全量（逻辑 dump + 物理 basebackup + `app-config.tar.gz` + `app-data.tar.gz` + `SHA256SUMS`）、增量链、`--restore-check latest` 隔离校验及 `--restore <TS> --target-dir <DIR>` 独立目录演练 | **阶段 1**：`SecurityBackupRealExecutionTest` 与脚本契约 PASS；**阶段 3**：鲲鹏实机完整演练 `PENDING` |
| **异常注入与幂等恢复（`PG-085`）** | 对应 `07-performance-benchmark-plan-and-scripts.md` §4 `ABN-01`～`ABN-06` | 畸形文件拦截、越权/限流 403/429、上游宕机 MDM 快照降级 200、采集/脚本中断取消后幂等重跑、增量链断裂安全回退全量 | **阶段 1**：核心逻辑单测覆盖；**阶段 3**：整栈故障注入取证 `PENDING` |

### 2.6 性能测试计划（`PG-081`～`PG-083` / `GAP-45`）

完整方案与脚本参数详见 [07-performance-benchmark-plan-and-scripts.md](07-performance-benchmark-plan-and-scripts.md) 与 [benchmark-dts-api.sh](scripts/benchmark-dts-api.sh)（零第三方重依赖，仅需 `bash` + `python3` 标准库，离线可执行）：

| 协议指标 | 目标阈值（PASS 门禁） | 压测命令 / 工具 | 当前执行状态 |
|---|---|---|---|
| **在线与并发容量（`PG-081`）** | 用户数无硬上限；在线用户 `>= 1000`；并发用户 `>= 200`（持续 `>= 15 min`，错误率 `< 0.5%`，无 OOM/连接池枯竭） | 离线 JMeter 5.6+ 复用 `benchmark-dts-api.sh` 端点与断言 + `docker stats`/`pg_stat_activity` 采样 | `NOT_RUN / PENDING`（待鲲鹏正式包部署后实测） |
| **查询响应时延（`PG-082`）** | 单表查询 P95 `<= 3000 ms`；复杂多表关联/聚合查询 P95 `<= 6000 ms`（≥10 万/≥50 万行样本） | `benchmark-dts-api.sh --scenario bi --concurrency 50 --requests 2000` | `NOT_RUN / PENDING` |
| **核心接口混合吞吐（`PG-083`）** | `mixed_core`（OpenAPI 数据查询 JSON/XML/CSV + 元数据 + 字典 + BI 核心 KPI 查询）5 分钟稳态（`--duration-sec 300`）吞吐 `>= 500 QPS` 且错误率 `< 1%` | `benchmark-dts-api.sh --scenario mixed_core --concurrency 64 --duration-sec 300 --warmup-sec 30` | `NOT_RUN / PENDING` |

---

## 3. 阶段一内部测试实测结果汇总（`b226dfb35` 全量基线 + `ab2ab9163` Round 6 对抗加固）

> 本节表格中序号 1～10 的精确计数为 `v2.2.5 @ b226dfb35` 在本机研发与隔离 PG 17.6 环境中**真实运行产出**的全量基线汇总结果；序号 11～12 忠实登记随后合入的 **Batch R6-1（`ab2ab9163`）** 对抗审计 P0/P1 代码加固新增回归测试集与 **Batch R6-2** 文档/台账一致性自动化校验结果（严禁凭空推算未实跑的新增总用例数）。

| 序号 | 被测模块 / 校验项 | 执行内容与测试套件范围 | 精确结果统计 | 判定结论 |
|---|---|---|---|---|
| 1 | **`dts-admin`**（后端管理服务） | 全量单元测试 + `modernizer` Java 21 静态规范检查 + 真实 PostgreSQL 17.6 Liquibase `20261202_03/04` 集成测试 | **536 / 536 PASS**（`b226dfb35` 基线）；`modernizer` **0 违规**；PG 17.6 Liquibase `20261202_03/04` IT **PASS** | **PASS** |
| 2 | **`dts-mdm`**（独立主数据模块） | 全量单元测试（模型约束、增量变更拉取、本地编码规则、服务令牌鉴权与隔离性） | **18 / 18 PASS** | **PASS** |
| 3 | **`dts-dataservice`**（开放数据服务） | 全量单元测试（OpenAPI JSON/XML/CSV、元数据/字典、受控写入开关、Token/IP/限流过滤与 MDM 快照降级） | **96 / 96 PASS** | **PASS** |
| 4 | **`dts-analytics`**（BI 分析与大屏服务） | 全量单元测试（含多库方言 `SqlDialectHelper`、跨通道 `maskingStrategies`、MBQL/权限/发布契约）+ 真实 PG 17.6 Liquibase `0001..0059`（`ScreenDeptBindingMigrationPostgresIT`） | **586 / 586 单元测试 PASS**（`b226dfb35` 基线）；PG 17.6 Liquibase `0001..0059`（`ScreenDeptBindingMigrationPostgresIT`）**17 / 17 PASS** | **PASS** |
| 5 | **`dts-ingestion`**（多源采集服务） | 全量回归套件（JSON/Log 直采落表、JSONB 半结构化、Kafka/API Upsert + SSL/TLS、PK 有界回看防漏采、无主键 `ctid` 排空、Kingbase/openGauss 水位线增量、Airflow 多 Reader 驱动挂载与能力矩阵） | **全量回归套件 PASS（0 失败 / 0 错误）** | **PASS** |
| 6 | **`dts-platform`**（核心数据治理与建模服务） | Batch A–D 及 R3/R4/R5 全量单元与集成测试套件 + `modernizer` 检查 + 真实 PG 17.6 Liquibase `20261202_01..19` IT + 离线 dbt 交付包契约测试（PJM r8 + Procurement r1） | **Batch A–D & R3/R4/R5 全量套件 PASS**；`modernizer` **0 违规**；PG 17.6 Liquibase `20261202_01..19` IT **PASS**；PJM r8 **243 / 243 `dbt build`** 契约 **PASS**；Procurement r1 **58 / 58 `dbt build`** 契约 **PASS** | **PASS** |
| 7 | **`dts-admin-webapp`**（三员管理端前端） | TypeScript 类型检查 + Vitest 单元测试 + Biome 静态检查 + Chrome 95 legacy 生产构建 | `tsc` **0 错误**；Vitest **88 / 88 PASS**；Biome **0 错误**；Chrome 95 legacy 构建 **PASS** | **PASS** |
| 8 | **`dts-platform-webapp`**（统一门户端前端） | TypeScript 类型检查 + Vitest 与源码契约测试套件（含 23 项在线帮助主题、采购域、建模工作台、离线地图缓存等）+ Chrome 95 legacy 生产构建 | `tsc` **0 错误**；Vitest 与契约套件 **PASS**；Chrome 95 legacy 构建 **PASS**（**36 套离线 GeoJSON 地图** 随包打包） | **PASS** |
| 9 | **交付清单完整性校验** | `./bin/verify-delivery-manifest.sh` 逐文件 SHA256 核验 | **`checked=383 missing=0 mismatches=0`** | **PASS** |
| 10 | **高可用与 LB 叠加配置校验** | `./bin/dts-ha-check.sh --config-only`（合并校验 `docker-compose-app.yml` + `docker-compose.ha.yml` + `imgversion.conf`） | **4 / 4 无状态 HA 服务 PASS**（`dts-platform` 按 R3-08 决策 A 保持单实例；`dts-dataservice`、`dts-analytics`、`dts-platform-webapp`、`dts-admin-webapp`） | **PASS** |
| 11 | **Round 6 对抗审计加固（Batch R6-1，`ab2ab9163`）** | 覆盖 86 个文件的 P0/P1 对抗加固及新增回归套件：`AdminKeycloakSecurityPolicyAccessTest`、`FieldValuesComplianceTest`、`ScreenComplianceServiceTest`、`ScreenWarmupServiceTest`、`CardResourceExportTest`、`DirectStructuredFileExecutionTest`、`ApiSnapshotConfigTest`、`IngestionTaskResourceTest`、`SvcApiControlledWriteTest`、`MaskingFunctionsAndCatalogMaskingServiceTest`、`DatasetSqlBuilderDialectTest`、`QualityAlertAndIssueHardeningTest`、`ModelPipelineSourcePolicyTest`、`ModelTransformPipelineOrchestrationTest` 及前端 `ModelTransformPipelineEditor` / `ConnectionProfileFormModal` / `KafkaMqAccessModal` 单元测试 | **Batch R6-1 针对性加固与回归测试套件已于提交 `ab2ab9163` 前本机验证通过** | **PASS** |
| 12 | **Round 6 文档、脚本规范与台账校准（Batch R6-2）** | 16 份交付文档与 Sprint 113 工作日志相对链接全量巡检、`protocol-gap-task-matrix.csv` 结构与 45 GAP 覆盖校验、`07` 压测四场景对齐与 `03`/`13` 事实纠偏 | **0 断链；CSV 144 数据行 × 16 列完整覆盖 45 GAP** | **PASS** |

---

## 4. 关键高危缺陷修复与阶段一回归闭环摘要（`PG-086`）

| 缺陷/差距编号 | 问题摘要 | 修复提交与关键落点 | 阶段 1 回归验证结论 |
|---|---|---|---|
| `GAP-14 / GAP-37` | 资产创建绕过审批、归档未撤权停任务、重复入回收站覆写原恢复快照、恢复后缺归档入口 | `5f8ee964d`（`CatalogLifecycleControlService`、`CatalogDatasetResource`、`AssetLifecycleWorkbenchDrawer.tsx`） | 阶段 1 单测与前端契约 **PASS**；阶段 3–4 实机待复核 |
| `GAP-23` | Keycloak 口令策略仅做子串检查、空回读错误回退本地请求报假合规；管理端安全策略接口越权加固 | `5f8ee964d`、`ab2ab9163`（`KeycloakAdminRestClient` 严格正则 + fail-closed、`SecurityConfiguration`、`AdminKeycloakSecurityPolicyAccessTest`、`dts-keycloak-apply-security-policy.sh`） | `KeycloakRealmSecurityPolicyTest`、`AdminKeycloakSecurityPolicyAccessTest` **PASS**；阶段 3 实机待复核 |
| `GAP-38` | 行列过滤与列脱敏在 BI/大屏/SQL/导出/字段值/预热缓存通道存在口径割裂与绕过风险 | `8924551d0`、`4cfd63680`、`ab2ab9163`（`DatasetRowColumnPolicyEvaluator` + `dts-analytics` `QueryExecutionFacade`/`ScreenComplianceService`/`FieldValuesService`/`ScreenWarmupService`/`CardResource` 全链路强制收口） | 跨模块单测与对抗合规测试 **PASS**；阶段 3–4 实机多角色待复核 |
| `GAP-19` | 开放受控写入未执行行级 `data_level` 守卫与 UPDATE 谓词防越权 | `4cfd63680`、`ab2ab9163`（`SvcApiQueryService` 行级密级校验、WHERE 守卫与批量写入边界加固） | `SvcApiControlledWriteTest` 等单测 **PASS**；阶段 3 实机待复核 |
| `GAP-17/39 / GAP-40` | 质量规则默认 `LIMIT 1000` 截断违规总数、工单未自动派发与字段越权更新 | `5f8ee964d`、`4cfd63680`、`ab2ab9163`（`QualityDatasetStatementExecutor` JSqlParser 守卫、`IssueTicketService` 白名单与告警恢复加固） | 单测与 `QualityAlertAndIssueHardeningTest` **PASS**；阶段 3 大表实测待复核 |
| `GAP-08 / GAP-11` | 标准附件并发替换双 `ACTIVE` 竞态；填报导入报错覆写原草稿；存量库升级缺 `dataFilling` 菜单与序列冲突 | `5f8ee964d`、`0e0df46c8`（`20261202_12` 部分唯一索引、`20261202_03/04` 幂等迁移与序列同步） | PG 17.6 Liquibase IT 与单测 **PASS**；阶段 3 升级实测待复核 |
| `GAP-09 / GAP-10/31` | PK 同水位低主键漏采；无主键表单水位超万行卡死；直采文件与 API/Kafka 配置边界收口 | `96d1e7b9a`、`d413da9a8`、`ab2ab9163`（`RealtimeIngestionRunner` 有界回看 Upsert + PG `ctid` 排空 + `IngestionTaskService`/`ApiSnapshotConfig` + 前端 `KafkaMqAccessModal`/`ConnectionProfileFormModal`） | `dts-ingestion` 回归套件与对抗单测 **PASS**；阶段 3 实机压测待复核 |
| `GAP-12 / GAP-32` | 图形化加工多源策略校验与编排前后端边界收口 | `8924551d0`、`4cfd63680`、`ab2ab9163`（`ModelPipelineSourcePolicy`、`ModelTransformPipeline`、`ModelTransformPipelineEditor.tsx`） | `ModelPipelineSourcePolicyTest`、`ModelTransformPipelineOrchestrationTest` 与前端单测 **PASS**；阶段 4 实机待复核 |
| `GAP-24 / GAP-42` | `dts-analytics` / `dts-platform` 查询 Oracle/SQL Server 报 `LIMIT` 语法错；离线内网地图白屏 | `0e0df46c8`、`c6fcc9eab`、`ab2ab9163`（`SqlDialectHelper` / `DatasetSqlBuilder` 多方言加固、内置 36 套离线 GeoJSON） | 单测与离线构建 **PASS**；阶段 4 离线实机待复核 |

---

## 5. 阶段 2–4 待执行现场测试项清单与验收签字表

> [!WARNING]
> 以下所有测试项当前均为 **`NOT_RUN / PENDING`**。严禁以阶段 1 通过替代阶段 2–4 实机验收，须在目标鲲鹏服务器及甲方现场按序执行并归档原始日志、截图与签字扫描件。

### 5.1 阶段 2–4 待执行测试登记表

| 阶段 | 测试项编号 | 待执行测试内容 | 目标环境与执行依据 | 必备原始证据 | 当前状态 | 实测日期 / 执行人 |
|---|---|---|---|---|---|---|
| **阶段 2** | `S2-01` | `116.204.25.38`（`/opt/s10-stack/v2.2.5`）ARM64 全量正式镜像构建与离线包导出 | `git merge --ff-only origin/v2.2.5` 核对 `HEAD` + `imgversion.conf` 正式入口构建 | 构建日志、镜像 Image ID/Digest 清单、交付包 SHA256SUMS | `NOT_RUN / PENDING` | 待填 |
| **阶段 3** | `S3-01` | 纯部署目录 `/data/dts-stack` 正式安装/升级与全量 Liquibase 启动校验 | 经用户确认后执行 `dts-upgrade-lite` / `docker compose up -d` | 全容器 `healthy` 状态截图、各服务 Liquibase 启动日志 | `NOT_RUN / PENDING` | 待填 |
| **阶段 3** | `S3-02` | 无状态 5 服务多副本 HA/LB 实机与单副本故障切换测试 | `docker-compose.ha.yml` + `./bin/dts-ha-check.sh --live` | Traefik `/api/http/services` 摘除与恢复日志 | `NOT_RUN / PENDING` | 待填 |
| **阶段 3** | `S3-03` | PG 17 全量/增量备份及 `--restore-check` / `--restore --target-dir` 隔离恢复演练 | `bin/dts-backup` 完整演练手册 | 备份 manifest、SHA256 核验与隔离恢复日志 | `NOT_RUN / PENDING` | 待填 |
| **阶段 3** | `S3-04` | `dts-keycloak-apply-security-policy.sh` 存量 Realm 加固与 `dts-dept-code-unify.sh` 联调 | `--dry-run` → `--apply`、`audit-all` | 脚本执行原始输出与管理端安全策略卡片回读截图 | `NOT_RUN / PENDING` | 待填 |
| **阶段 4** | `S4-01` | 性能基准压测（1000 在线 / 200 并发 / 单表 `<=3s` / 复杂 `<=6s` / `mixed_core` 5 分钟稳态 `>=500 QPS`） | `benchmark-dts-api.sh` + 离线 JMeter 5.6+ | JSON 原始压测报告、JMeter 聚合报表、`docker stats` 曲线 | `NOT_RUN / PENDING` | 待填 |
| **阶段 4** | `S4-02` | 异常与故障注入矩阵（`ABN-01`～`ABN-06`） | `07-performance-benchmark-plan-and-scripts.md` §4 | 报错截图、审计六要素截图、对账 SQL 输出 | `NOT_RUN / PENDING` | 待填 |
| **阶段 4** | `S4-03` | 终端浏览器真机验收（Chrome 95 / 360 极速 78+ / 奇安信可信浏览器 / 信创桌面 OS） | 登录、治理、填报、建模、离线地图大屏、Word/PDF/Excel 导出 | 浏览器版本与各模块实机操作截图/录屏 | `NOT_RUN / PENDING` | 待填 |
| **阶段 4** | `S4-04` | 外部业务系统（ERP/OPM、PLM、QMIS、一体化平台、PKI/USBKey）与信创四库真机联调 | `02-interface-and-integration-spec.md`、`06-xinchuang-db-and-cluster-decision.md` | 联调记录单、数据对账表与实机截图 | `NOT_RUN / PENDING` | 待填 |
| **阶段 4** | `S4-05` | 第三方指定机构离线/在线安全测评、密评与整改复测（`PG-064/065`） | 甲方指定测评机构按批准方案实施 | 指定机构盖章版测评报告与复测通过证明 | `NOT_RUN / PENDING` | 待填 |

### 5.2 阶段验收与终验签字确认表

| 签署阶段 | 参与方角色 | 审查意见 / 结论 | 签字人 | 日期 |
|---|---|---|---|---|
| **阶段 1 内部源码与单测门禁** | 研发负责人 | 源码 `v2.2.5 @ ab2ab9163`（含 `b226dfb35` 全量基线、Batch R6-1 对抗加固与 Batch R6-2 文档校准）阶段 1 校验通过（详见 §3） | ________________ | ____-__-__ |
| **阶段 1 内部源码与单测门禁** | 测试负责人（QA） | 核对阶段 1 测试日志与零跳过红线，同意转入阶段 2 鲲鹏正式构建 | ________________ | ____-__-__ |
| **阶段 2–3 鲲鹏正式包与整栈回归** | 运维与发布负责人 | 核对 ARM64 镜像 ID/Digest、升级迁移、HA 与备份恢复实测证据 | ________________ | ____-__-__ |
| **阶段 4 现场功能/性能/兼容验收** | 承建方项目经理 | 汇总全部实机功能、500 QPS 压测与浏览器回归原始证据提交终验 | ________________ | ____-__-__ |
| **阶段 4 最终用户验收签收** | 甲方项目负责人 | （待阶段 2–4 实机与第三方安全测评全部完成后签署） | ________________ | ____-__-__ |
