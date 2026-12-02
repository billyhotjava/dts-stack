# Sprint 113 剩余工作与验收条件（2026-12-02 晚刷新至 `c6fcc9eab`）

当前源码对账基线为 **`origin/v2.2.5 @ c6fcc9eab`**（叠加本轮新产出的采购域离线 dbt 模型交付包 `procurement-dbt-model-20261202-r1-integrated.zip` 及契约测试），依据 [技术协议原件](../../../docs/req/dts.pdf)（125 条）与 [protocol-gap-review-20261202.xlsx](../req/protocol-gap-review-20261202.xlsx)（45 条「真实GAP清单」与 144 项 PG/Jira 编号）。二轮起始审计实证见 [二轮代码与协议复核（`4f6238c41`）](review/20261202-v2-gap-review-4f6238c41.md)。

> **四阶段诚实状态声明（严格区分本机与远程/现场）**
> - **阶段 1（源码、本机单元/契约/离线包验证）**：Wave R2-0～R2-2 与 Round 3 全部工程缺口（`01d6180f1` → `c6fcc9eab`）及采购域离线模型包 `procurement-dbt-model-20261202-r1-integrated.zip` 已完成并在本机验证通过。
> - **阶段 2（远程鲲鹏 `116.204.25.38` ARM64 正式构建与交付包）**：**未执行 / PENDING**。此前仅基于旧提交 `f5e0ddae3` 产过 `dts-patch-20261202-v225-r2`；`4f6238c41`～`c6fcc9eab` 及本轮采购域离线包尚未在 ARM64 正式构建。**注：2026-12-02 晚间旧鲲鹏 `116.204.25.38` SSH 连通性临时不可达，远程构建暂挂，待主机恢复后第一时间同步 `origin/v2.2.5` 按 `imgversion.conf` 正式出包。**
> - **阶段 3（纯部署目录 `116.204.25.38:/data/dts-stack` 容器部署）**：**未执行 / PENDING**（须待阶段 2 正式出包且经用户确认后执行升级部署及存量 Keycloak `S10` realm 安全基线加固）。
> - **阶段 4（真实页面验收、外部系统联调、甲方口径确认、14 份正式文档定稿与第三方安全测评）**：**未执行 / PENDING**。

---

## 1. 阶段 1 已完成并本机验证的提交台账（`4f6238c41` → `c6fcc9eab` + 采购域 r1）

| 批次 / 提交 SHA | 覆盖 GAP / Task | 核心工程落地与本机验证结果（阶段 1） |
|---|---|---|
| **`01d6180f1`**（文档基线） | 45 条 GAP / 144 项 PG | 对齐 `protocol-gap-review-20261202.xlsx`，归档 `review/20261202-v2-gap-review-4f6238c41.md`，刷新 F1–F6 与 52 份 Task 方案及 `protocol-gap-task-matrix.csv`。 |
| **`5f8ee964d`**（Wave R2-0 P0 + Batch A P1） | `GAP-14`、`GAP-23`、`GAP-37`、`GAP-17/39`、`GAP-40`、`GAP-08`、`GAP-02`、`T031`、`GAP-45`、`T059` | 创建审批消费/维护者分级放行/归档收回/State-Pull `data_volume`；Keycloak 数值正则与防爆破全项校验（fail-closed）；防重复临时销毁覆写；剥离标准质量 SQL `LIMIT 1000`；问题单自动派单 `assignedTo` 与被指派人处理；标准附件部分唯一索引与悲观锁；`bi_report_link` `published_at`/`publish_seq`；F2 跨页批量发布按需补拉摘要；`benchmark-dts-api.sh` `mixed_core` 500 QPS 5 分钟门禁；修正交付手册构建机为 `116.204.25.38`。 |
| **`0e0df46c8`**（Batch B Wave R2-1 P1） | `GAP-11`、`GAP-36`、`GAP-22`、`GAP-42` | 填报校验失败禁覆写草稿/`DATE`+`BOOLEAN` 校验/CSV 导入/存量 `portal_menu` 幂等升级；资产目录 SQL 下推与分页突破 5,000 上限；监控探测端口与内部令牌、按规则 ID 告警恢复与时间窗口、三处审计过滤器防绕过；内置 36 套离线 GeoJSON 地图（3.27 MB）消除公网依赖。 |
| **`96d1e7b9a`**（Batch C Wave R2-2 P1） | `GAP-10/31`、`GAP-35`、`GAP-33`、`GAP-13` | 实时采集 PK 模式有界回看 + Upsert 防同水位低主键漏采、无主键 >10,000 行 PG 分页排空与非 PG 显式报错、多源同步策略能力矩阵；原生 `.xlsx/.xls/.csv` 数据标准直接导入与模板下载；State-Pull `QualityRuleCleansingService` 规则匹配清洗/预览/受控执行；自定义元模型 5 表（`20261202_14`）、API 与前端「元模型管理」页签。 |
| **`8924551d0`**（Batch D Wave R2-2 P1） | `GAP-15`、`GAP-16`、`GAP-38`、`GAP-21`、`GAP-43`、`GAP-12` | 绑定源库采样与显式状态、脱敏目标表写鉴权与实写行数；JDBC 增量无时间列表降级全量与删行跟踪、`bin/dts-backup` 补 `app-data.tar.gz` 与 `--restore` 隔离恢复；单一 `DatasetRowColumnPolicyEvaluator` 统一收口 6 通道行列权限与脱敏；自建分析/卡片/报告工厂 PDF 导出与大屏服务端 PDF 渲染；大屏多页模板 3 列持久化 + `infra_screen_image_asset` 素材库；沙箱脚本执行器与多目标/`SCRIPT`/`QUERY`/`BULK_LOAD` 轻编排层。 |
| **`4cfd63680`**（Round 3 Batch 1 P0 & 核心 P1 接线） | `GAP-38`、`GAP-19`、`GAP-09`、`GAP-34A`、`GAP-31`、`GAP-33`、`GAP-40`、`GAP-18`、`GAP-17/39`、`GAP-12`、`F3 PJM r8` | `dts-analytics` 全查询链路消费 `/policy`；开放元数据/字典/受控写入接线；直采结构化文件、JSONB 入湖、API 分页全量快照与 Kafka 入湖闭环；`QualityCleansingModal`、告警恢复时间戳（`20261202_16`）、`ModelTransformPipelineOrchestrationService` 与画布/脚本页接线；PJM r8 重打包与 `PjmR8DeliveryPackageContractTest`。 |
| **`c6fcc9eab`**（Round 3 Batch 2 P1/P2 & `GAP-24` 方言） | `GAP-16`、`GAP-15`、`GAP-02`、`GAP-08`、`GAP-14`、`GAP-22`、`GAP-21`、`GAP-20`、`GAP-44`、`GAP-43`、`GAP-41`、`GAP-24`、`T035` | `SqlDialectHelper`/`JdbcDetailsResolver`/`AnalysisSqlCompiler`/`SemanticQueryService`/`AddaxJdbcConfigNormalizer`/`AirflowDagService`/`JdbcMetadataService`/`DbtTargetConnectionFactory` 信创与多库方言及驱动推断；指标自定义扩展属性（`20261202_17`）及前后端；公开屏多比例适配（`PublicScreenPage`/`ScaleAdapter`）；大屏可见性/联动高亮/画布快照/多页模板画廊；备份恢复与敏感检测前端收口。 |
| **本轮补充（待随下一次提交合入）** | `GAP-01/05/06`（`F1/S12/T01`） | 基于 `c6fcc9eab` 源码与隔离 `postgres:17.6` + `dts-dbt:1.10.0` 构建 `worklog/v2.2.4/s10/datagovernance/06-delivery/packages/procurement/procurement-dbt-model-20261202-r1-integrated.zip`（12 模型、3 外部 ODS 源、46 项 dbt 测试全通过、二次全量构建业务数据零漂移），附 `.sha256` 与构建证据 JSON，注册至 `delivery-manifest.json`（`verify-delivery-manifest.sh` `missing=0 mismatches=0`），并新增 `ProcurementDeliveryPackageContractTest` 零契约误差通过。 |

---

## 2. 阶段 2–4 剩余工作清单（全部为未执行 / PENDING）

### 2.1 阶段 2 & 3：鲲鹏 `116.204.25.38` 正式构建、出包与容器部署（**未执行 / PENDING**）

| 序号 | 事项 | 当前状态 | 阻塞 / 前置条件与退出标准 |
|---|---|---|---|
| 1 | **旧鲲鹏 `116.204.25.38` 连通性恢复与源码同步** | **BLOCKED（2026-12-02 晚 SSH 临时不可达）** | 主机恢复后确认 `/opt/s10-stack/v2.2.5` 处于 `v2.2.5` 分支且工作区干净，执行 `git fetch origin && git merge --ff-only origin/v2.2.5` 并核对 `HEAD` 与本机已推送 SHA 一致。 |
| 2 | **ARM64 正式镜像构建与离线交付包导出** | **PENDING（未执行）** | 严格按仓库根目录已提交的 `imgversion.conf`（不改标签、不临时重打 tag）通过仓库正式入口构建全部 `IMAGE_DTS_*` 与自有运行时镜像，逐项记录源码 SHA、镜像 ID/digest、构建清单与校验和；如需产出 ARM64 版采购域/PJM 模型包则按正式构建口径同步核验。 |
| 3 | **纯部署目录 `/data/dts-stack` 升级部署与 Keycloak 基线加固** | **PENDING（须经用户确认）** | 仅通过正式交付包升级 `/data/dts-stack`；执行 `bin/dts-keycloak-apply-security-policy.sh` 完成存量 `S10` realm 口令/防爆破加固；执行 `upgrade.sh check` 与健康检查。 |
| 4 | **F5 部门编码统一升级演练 & F6 独立主数据正式配置确认** | **PENDING（须经用户确认）** | 在 `116.204.25.38` 备份副本演练 `bin/dts-dept-code-unify.sh audit-all/migrate/rollback/complete`；F6 独立镜像与 Compose 正式配置及生产切换需先经用户书面确认合入 `imgversion.conf` 与部署配置。 |

### 2.2 阶段 4：真实页面验收与 F1–F6 实机闭环（**未执行 / PENDING**）

| 归属 | 对应 GAP / Feature | 本机阶段 1 状态 | 阶段 4 现场验收退出条件 |
|---|---|---|---|
| **四项转待验 GAP** | `GAP-09`（数据接入）、`GAP-18`（质量预警）、`GAP-19`（开放服务）、`GAP-20`（大屏交互） | 阶段 1 源码、接线与单测均已收口 | 在 `116.204.25.38` 正式环境分别用真实数据库/REST/Kafka/离线文件、手动与定时质量违规恢复样本、第三方消费方三格式与受控写零写入、Chrome 95 正式发布多页大屏逐项验收取证。 |
| **二轮与三轮全部 P0/P1 修复** | `GAP-02/08/10/11/12/13/14/15/16/17/21/22/23/31/33/35/36/37/38/39/40/41/42/43/44` | 阶段 1 全部完成并本机测试通过 | 随新正式包部署至 `/data/dts-stack` 后，在 Chrome 95 / 360 / 奇安信浏览器逐项实机回归（含跨通道行列脱敏、填报存量库升级、离线地图、PDF 真图导出、`bin/dts-backup --restore` 隔离恢复、沙箱脚本执行等）。 |
| **F2 模型工作台** | `V225-F2`（含 `T031`、`T035`） | 阶段 1 已完成跨页批量发布摘要补拉与相关修复 | Chrome 95 实机验收跨页/跨部门混合批量发布、失败保留、重试与删除预检闭环。 |
| **F3 大屏数据权限 PJM** | `V225-F3`（关联 `GAP-29`） | PJM r8 ZIP 已重打包并通过 `PjmR8DeliveryPackageContractTest` | 与 F5 权威部门目录对账，在目标环境用真实目标屏验收 TC11、TC12、TC17、TC22。 |
| **F4 数据集成与用友 ERP** | `V225-F4`（`GAP-10/31/04`） | 阶段 1 断点防漏采与策略矩阵已收口 | 用甲方真实用友 ERP 账套完成 OPM 联调、大批量/重启对账与 ODS 核验。 |
| **F5 部门编码 & F6 独立主数据** | `V225-F5`、`V225-F6`（`GAP-07`） | 阶段 1 单测与 PG 17.6 IT 均已通过 | 完成 `25.38` 升级演练、真实 Keycloak/Chrome 95/PKI 联调（TC16/18/23）及真实一体化平台人员组织对账与主数据消费切换回退演练。 |

### 2.3 F1/S12 现场成果、甲方口径确认、外部联调、文档与安全测评（**未执行 / PENDING**）

| 归属 | 协议及 GAP 追踪 | 还需取得的外部确认、实机联调与交付签收证据 |
|---|---|---|
| **F1/S12/T01（采购域与指定驾驶舱）** | `GAP-01、05、06、28、29`（`PG-100~103、105、140`） | 采购域 01/02/03/05 资产及离线 dbt 模型包 `procurement-dbt-model-20261202-r1-integrated.zip` 已产出并入 `delivery-manifest.json`；**尚待**：甲方定版采购域本期范围、接入甲方真实源完成 ODS/指标/驾驶舱三方对账，并取得指定驾驶舱清单签收。 |
| **F1/S12/T02（外部系统真机联调）** | `GAP-02、04、07`（`PG-107~112、136~139`） | **尚待甲方提供环境并真机联调签字**：用友 ERP 真实账套、PLM 接口、QMIS 接入方案与联调、一体化平台人员组织拉取、目标系统真实 SSO/外部待办、PKI/USBKey 及第三方 OpenAPI 联调。 |
| **F1/S12/T03（甲方书面口径确认）** | `GAP-24`（信创库与四库实测）、`GAP-25~27`（BI 标准/集群/负载均衡 △）、`GAP-30/32/34`（剩余平台口径） | 工程侧已完成 `GAP-24` 多库方言与驱动推断、`GAP-31` 策略矩阵、`GAP-34A` JSONB 接线、`GAP-41` 指标扩展属性、`GAP-44` 公开屏缩放；**尚待甲方书面确认**：信创运行库目标型号版本并开展达梦/Oracle/MySQL/SQL Server 四库实测，书面确认 BI 标准、集群/负载均衡（△）及剩余平台口径（主题域层级 `GAP-30`、跨库融合口径 `GAP-32`、非结构化完整范围 `GAP-34`），涉范围变更按 `PG-142` 留存签字单。 |
| **F1/S12/T04（压测、14 份正式文档、介质与外部安全测评）** | `GAP-03、23、45`（`PG-063~099、106、113~119、132~135、141~144`） | ① **实机压测**：部署新正式包至 `116.204.25.38` 后实测 1,000 在线 / 200 并发 / 单表 ≤3s / 复杂 ≤6s / `mixed_core` ≥500 QPS 5 分钟稳态并归档原始日志；② **14 份正式交付文档定稿**：基于 [docs/delivery-v2.2.5/README.md](../../../docs/delivery-v2.2.5/README.md) 底稿刷新最终正式包 SHA/镜像 ID 与实机截图，导出可编辑 Office + 盖章 PDF，交付纸质 1 套 + 不可擦写光盘 2 套并签收；③ **外部安全测评**：配合甲方指定测评机构完成离线/在线安全与密评测评并归档正式报告。 |

---

## 3. Gate 状态总览（截至 `c6fcc9eab` + 采购域 r1）

| Gate | 当前状态 | 准确说明与退出条件 |
|---|---|---|
| **G0 需求及可运行基线** | **STAGE1_DONE（远程待重建）** | 二轮两项 P0（`GAP-14`、`GAP-23`）及三轮 P0 接线已在 `5f8ee964d` / `4cfd63680` / `c6fcc9eab` 全部源码收口并通过本机测试；待 `116.204.25.38` 恢复后随正式包升级与存量 Realm 加固闭环。 |
| **G1 设计与验收计划** | **IN_PROGRESS（待甲方书面定版剩余口径）** | 45 条 GAP 源码实证与 52 份 Task 方案已完成对齐；尚待甲方书面确认目标信创运行库（`GAP-24`）、BI/集群（`GAP-25~27` △）、剩余平台口径（`GAP-30/32/34`）与采购域范围，并提供外部系统联调环境。 |
| **G2 源码与开发验证** | **PASS（阶段 1 已收口）** | `01d6180f1` → `c6fcc9eab` 全部 Wave R2-0～R2-2 与 Round 3 源码整改及采购域离线模型包 `procurement-dbt-model-20261202-r1-integrated.zip` 均已完成本机编译、单元/契约/集成测试与 `verify-delivery-manifest.sh` 校验。 |
| **G3 ARM64 正式产物** | **PENDING（未执行；`116.204.25.38` SSH 临时不可达）** | 此前仅旧提交 `f5e0ddae3` 在 `25.38` 产过 `dts-patch-20261202-v225-r2`；待 `116.204.25.38` 恢复后，在 `/opt/s10-stack/v2.2.5` 干净工作区按 `imgversion.conf` 重新产出与最新已推送 SHA 一致的 ARM64 镜像与正式交付包。 |
| **G4 部署和业务验收** | **PENDING（未执行）** | 待阶段 2 正式出包并经用户确认后升级部署至 `116.204.25.38:/data/dts-stack`，逐项完成真实 Chrome 95 / 360 / 奇安信验收、外部系统联调、采购域真实源对账、500 QPS 实机压测、14 份正式文档与双套介质签收，以及外部指定机构安全测评。 |

---

## 4. 历史记录：2026-12-02 一轮修复与旧基线远程构建存档（`f47a5f25e` → `4f6238c41`）

- **一轮 18 项代码缺陷（`f47a5f25e`–`f5e0ddae3`）**：修复 `dts-platform` `application.yml` 重复键、`MdmChangePullSyncService`/`MdmDirectoryPullClient` 构造注入歧义、`PortalMenuImplementationOrderSeedContractTest`；收口填报任务快照/部门隔离、附件默认隐藏与元数据暂存审批、脚本提交后执行、脱敏数据集绑定、备份非空制品校验、质量告警状态与通知权限、开放写入绑定源、监控指标、F2 批量 `PARTIAL`/删除预检、F1/S9 大屏条件触发/定时器、F5 `dryRun` 只读事务与严格模式、F6 JSON `payload` 与 `xid8` 并发保护、PJM r8 初版重打包与 `verify-delivery-manifest.sh` 缺件阻断。
- **一轮 4 组功能补齐（`4f6238c41`）**：落地 `JdbcBackupSnapshotExecutor` 与校验/演练 API/UI（GAP-16）、`PUT /api/keycloak/realm/security-policy` 与 `bin/dts-keycloak-apply-security-policy.sh`（GAP-23）、标准附件 `includePending`/`withdraw` 与工作台 SSO/外部待办/需求反馈（GAP-08/02）、默认关闭的 `MdmAuthorityWriteClient` 与跨服务只读 `audit-summary`/`audit-all`（F6/F5）。
- **一轮旧基线远程构建与部署存档**：`f5e0ddae3` 已在 `116.204.25.38` 完成 7 个 ARM64 应用镜像构建与 `dts-patch-20261202-v225-r2` 补丁升级，`upgrade.sh check` 检查通过；此后 `4f6238c41` 至 `c6fcc9eab` 的全部增量修复均尚未在 `25.38` 重建部署。
