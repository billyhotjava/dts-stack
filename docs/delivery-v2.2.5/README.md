# DTS 数据管理平台 v2.2.5 正式交付文档与验收资产总索引

- **版本基线**：`v2.2.5`（对应 Sprint 113 `V225-F1`～`V225-F6` 协议差距补齐与核心能力收口；当前远端代码基线 **`origin/v2.2.5 @ ab2ab9163`**（在 `b226dfb35` 与 `5653d35e3` 16 份正式交付文档基础上完成 **Batch R6-1 对抗审计 P0/P1 代码加固**，叠加 **Batch R6-2 文档与台账校准**），以及 **7 套离线 dbt 模型交付包** + 16 条采购域质量规则 + 3 套采购域驾驶舱大屏，`bin/verify-delivery-manifest.sh` 校验 `checked=383 missing=0 mismatches=0`）
- **编制与刷新日期**：2026-12-03（初版底稿 `e4ef1953a` → `c6fcc9eab` → `b226dfb35` + `5653d35e3` → 同步刷新至 **`ab2ab9163`（Batch R6-1）+ Batch R6-2**）
- **适用范围**：对齐技术协议 [docs/req/dts.pdf](../req/dts.pdf) 原文对照 **125 条**、2026-12-02 复核版真实基线 GAP **45 条**（`GAP-01`～`GAP-45`，含原 1–29 号与二轮新增 30–45 号）及逐项跟踪 PG/Jira **144 项**（`PG-001`～`PG-144` / `S10DC-247`～`S10DC-390`），将全部协议正式交付文档（`2.4.1-1..12`、`2.3.1.1-1..2`、`2.3.1.3-2`、`2.3.3.1-4`、`2.3.3.3-1`、`2.3.3.5-1`、`2.4.1-表一-2`）独立成册并逐项追溯。
- **物理交付规格（协议 `2.4.1` / `2.4.2`）**：终版评审通过后须导出 **纸质版 1 套（加盖单位鲜章）+ 不可擦写光盘 2 套**（含兼容甲方 Office 版本的 `.docx`/`.xlsx`/`.pptx` 可编辑版与盖章扫描 `.pdf` 版，另附 2 套含源码与补丁的正式软件安装介质）。

> **诚实交付边界声明（严禁混淆四阶段状态）**
> - **阶段 1（源码、本机测试、离线治理包与 16 份正式文档底稿 — G2）**：**100% DONE（PASS）**。截至 `origin/v2.2.5 @ ab2ab9163`（连续完成 `01d6180f1`、`5f8ee964d`、`0e0df46c8`、`96d1e7b9a`、`8924551d0`、`4cfd63680`、`c6fcc9eab`、`d413da9a8`、`b226dfb35`、`5653d35e3` 以及 **Batch R6-1 `ab2ab9163`** 对抗审计 P0/P1 加固，涵盖 `dts-admin`/`dts-analytics`/`dts-ingestion`/`dts-platform`/`dts-platform-webapp` 共 86 个文件的 RLS/脱敏/受控写入/采集连接器/图形编排/质量治理与前端契约补强）及 **Batch R6-2** 文档与台账校准，所有本机可完成的工程、打包、自动化验证与文档正文均已就绪并通过本机验证。
> - **阶段 2（远程鲲鹏 `116.204.25.38` ARM64 正式构建与出包 — G3）**：**未执行 / PENDING**（此前仅旧提交 `f5e0ddae3` 产过 `dts-patch-20261202-v225-r2`；`4f6238c41`～`ab2ab9163` 及 Batch R6-2 尚未在 ARM64 正式构建出包；待 `116.204.25.38` SSH 恢复后按仓库正式 `imgversion.conf` 构建全量镜像与双套光盘介质）。
> - **阶段 3（纯部署目录 `116.204.25.38:/data/dts-stack` 容器部署 — G4 前置）**：**未执行 / PENDING**（须待阶段 2 正式出包并经用户确认后执行升级部署与存量 Keycloak `S10` realm 安全加固）。
> - **阶段 4（真实页面验收、实机压测、外部系统真机联调、甲方口径确认、正式文档评审签收与指定机构安全测评 — G4）**：**未执行 / PENDING**。凡涉及鲲鹏实机 500 QPS 压测、外部业务系统与信创四库真机联调、甲方书面口径确认（`PG-142`）、指定机构离线/在线安全测评出证、现场培训及客户终验签收的事项，均单列于 [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md)，**未在实机取得原始日志或盖章扫描件前，严禁宣称客户已验收或测评已通过**。

---

## 1. 全套 16 份正式交付文档总览与协议条款映射

| 序号 | 交付文档（精确文件名） | 对应协议条款 | 对应 PG 编号 | 核心交付内容 | 阶段 1 状态（`ab2ab9163` + R6-2） | 阶段 2–4 外部待闭环动作（PENDING） |
|---|---|---|---|---|---|---|
| 01 | [01-system-architecture-and-design.md](01-system-architecture-and-design.md) | `2.4.1-6`、`2.3.3.2-4`（衔接 `2.4.1-1/2/3/5`） | `PG-094, PG-133`（衔接 `PG-089～091, 093`） | 《数据管理平台设计方案》：总体架构、B/S Java 技术栈、概要/详细/数据库设计与 State-Pull 解耦架构 | **阶段 1 工程底稿已就绪** | 随 ARM64 正式包刷新最终 SHA/镜像 ID 并由甲方评审签字 |
| 02 | [02-interface-and-integration-spec.md](02-interface-and-integration-spec.md) | `2.4.1-8`、`2.3.1.2-1/4`、`2.3.2.7-2`、`2.3.2.10-2`、`2.1.1-2` | `PG-095, PG-046～049, PG-066, PG-107～112, PG-136` | 《集成接口说明》：开放数据/元数据/字典/受控写（JSON/XML/CSV）、MDM、SSO、PKI/USBKey 及 ERP/PLM/QMIS/一体化平台联调清单 | **阶段 1 工程底稿已就绪** | 待甲方提供真实账套/测试环境/USBKey 完成真机联调签字 |
| 03 | [03-deployment-ops-backup-and-migration.md](03-deployment-ops-backup-and-migration.md) | `2.4.1-9`、`2.3.3.1-2/3/5`、`2.3.3.3-3/5`、`2.3.2.5-3` | `PG-068, PG-070, PG-041～043, PG-132, PG-134, PG-135` | 《数据管理平台安装部署手册》：离线安装、升级回滚、PG 17 增量备份与 `--restore` 隔离恢复、数据迁移与双环境发布流程（构建机统一为 `116.204.25.38`） | **阶段 1 工程底稿已就绪** | 待 `116.204.25.38` 产出 ARM64 正式包后执行离线安装、回滚与恢复实操取证 |
| 04 | [04-user-and-training-manual.md](04-user-and-training-manual.md) | `2.4.1-10`、`2.4.1-12`、`2.3.3.3-2`、`四-5-1` | `PG-076, PG-077, PG-097, PG-116` | 《用户使用手册》与《培训计划和培训材料》：12 大功能域操作指南（对齐 `b226dfb35` 在线帮助中心）、用户/三员培训大纲与课程材料 | **阶段 1 工程底稿已就绪** | 补齐实机截图、导出 Office/PDF 定稿并归档现场培训签到与考核记录 |
| 05 | [05-security-and-compliance-matrix.md](05-security-and-compliance-matrix.md) | `2.3.2.10-1/2`、`2.3.2.5-1/2`、`2.3.3.1-1/5`、`2.3.3.2-1/2` | `PG-038～040, PG-061～067, PG-070～072` | 安全设计、等保/密评/商密控制项源码映射矩阵（含 `GAP-23` Keycloak 策略、`GAP-38` 6 通道行列脱敏、信创 OS 与 360/奇安信兼容清单） | **阶段 1 工程底稿已就绪** | 待对齐批准安全方案并由指定机构开展离线/在线安全测评出证 |
| 06 | [06-xinchuang-db-and-cluster-decision.md](06-xinchuang-db-and-cluster-decision.md) | `2.3.3.2-3`、`2.3.3.3-1`、`2.3.3.3-6/7`、`四-1-1` | `PG-073, PG-074, PG-075, PG-079, PG-080, PG-142` | 信创运行库适配评估、四库接入清单、`2.3.3.3-1` BI 技术标准口径、`GAP-26/27` 多节点 HA/LB（△）方案及 `PG-142` 书面决策单 | **阶段 1 工程底稿与 HA/方言资产已就绪** | 须甲方书面锁定信创运行库版本、BI 标准与集群（△）范围（走 `PG-142`）并实机验证 |
| 07 | [07-performance-benchmark-plan-and-scripts.md](07-performance-benchmark-plan-and-scripts.md) | `2.3.3.4-1/2/3`、`2.3.3.5-2` | `PG-081, PG-082, PG-083, PG-085` | 性能压测方案、异常/故障测试矩阵与 `scripts/benchmark-dts-api.sh`（在线 ≥1000 / 并发 ≥200 / 单表 ≤3s / 复杂 ≤6s / `mixed_core` 5 分钟 ≥500 QPS 门禁） | **阶段 1 方案与脚本已就绪** | 待部署 ARM64 正式包后于 `116.204.25.38` 实机压测并归档原始日志 |
| 08 | [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md) | `2.3.2.10-1`、`2.3.3.1-1/5`、`2.3.3.2-1/2`、`2.3.3.5-3`、`2.3.3.6-1/2`、`2.4.2-1`、`四/五/七` | `PG-064～065, 067, 070～072, 086～088, 106, 113～119, 132, 134～135, 141～144` | 四阶段验收门禁、外部资质/测评/双套介质/驻场/培训/质保履约与 `PG-142` 书面变更签收台账 | **阶段 1 责任台账已就绪** | 项目经理与甲方现场逐项补齐扫描件、测评结论、签字单与原件编号 |
| 09 | [09-project-delivery-manifest.md](09-project-delivery-manifest.md) | `2.4.1-1`、`2.4.1-交付形式`、`2.4.2-1` | `PG-089, PG-106` | 《本项目交付清单》：全套文档清单（16 份）、软件产品与容器镜像清单、7 套离线 dbt 治理模型包及双套安装介质校验索引 | **阶段 1 正式底稿已就绪** | 待阶段 2 刷新 ARM64 最终镜像 ID/Digest、离线包 SHA-256 及双套光盘签收 |
| 10 | [10-overall-implementation-plan.md](10-overall-implementation-plan.md) | `2.4.1-2`、`2.3.1.3-2` | `PG-090, PG-140, PG-141` | 《本项目总体实施方案》：覆盖需求调研、制度与标准制定、指标梳理与实现、数仓设计、平台建设、驾驶舱、接口集成、培训与能力转移 | **阶段 1 正式底稿已就绪** | 随现场 T0 里程碑与甲方评审意见定稿签字 |
| 11 | [11-data-governance-policy-system.md](11-data-governance-policy-system.md) | `2.4.1-3`、`2.3.1.1-1` | `PG-091` | 《数据管理制度及流程体系文件》：完整覆盖协议九类制度与流程（标准、模型、元数据、主数据、指标、质量、安全、集成与共享、生命周期） | **阶段 1 正式底稿已就绪** | 经甲方数据治理组织评审定稿发布并留存执行记录 |
| 12 | [12-data-standard-system-and-mdm-instances.md](12-data-standard-system-and-mdm-instances.md) | `2.4.1-4`、`2.3.1.1-2`、`2.4.1-表一-1/2/3` | `PG-092, PG-098, PG-099, PG-100～103` | 《数据标准体系文件》与《主数据实例文档》：主数据/元数据/参考数据/指标/模型开发规范（含采购/供应商标准）及 ≥3 个主数据实例（人员、组织部门、供应商/项目） | **阶段 1 正式底稿已就绪** | 经甲方评审定稿并结合真实业务数据完成平台模型化展示验收 |
| 13 | [13-platform-requirements-specification.md](13-platform-requirements-specification.md) | `2.4.1-5`、`2.1.1-1～3`、`2.3.2.1～2.3.2.10` | `PG-093`（全量追溯 `PG-001～PG-144`） | 《数据管理平台需求规格说明书》：125 条协议原文、45 条 GAP 与 144 项可验收需求规格、业务规则、接口与验收矩阵 | **阶段 1 正式底稿已就绪** | 随最终正式包完成甲方需求规格评审签字 |
| 14 | [14-internal-test-plan-and-report.md](14-internal-test-plan-and-report.md) | `2.4.1-7`、`2.3.3.5-1`、`2.3.3.5-2/3` | `PG-084, PG-085, PG-086` | 《数据管理平台内部测试计划与报告》：阶段 1 单元/PG 17.6 集成/契约/Chrome 95 构建实证与阶段 2–4 功能/性能/接口/异常/故障测试计划与报告框架 | **阶段 1 测试计划与阶段 1 实证已就绪** | 待阶段 2–4 补齐 ARM64 整栈、500 QPS 压测与异常故障实测日志后签发终版 |
| 15 | [15-three-admins-ops-and-security-manual.md](15-three-admins-ops-and-security-manual.md) | `2.4.1-11`、`2.3.2.10-1`、`2.3.3.3-3` | `PG-096, PG-061～062, PG-134` | 《数据管理平台三员操作及系统维护手册》：系统管理员/安全保密管理员/安全审计员职责边界、三员分立操作、Keycloak 口令防爆破、审计六要素与日常维护排障 | **阶段 1 正式底稿已就绪** | 补齐实机截图与现场三员实操校验后评审定稿 |
| 16 | [16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md) | `2.3.3.1-4`、`2.3.3.5-3` | `PG-069, PG-086` | 《部署问题及解决方案知识库》：覆盖离线安装、ARM64 镜像、Keycloak 安全基线、存量库 Liquibase 升级、浏览器兼容与高危 BUG 回归闭环记录 | **阶段 1 正式底稿已就绪** | 随阶段 2–4 现场部署与试运行持续追加实机问题并定稿归档 |

---

## 2. 协议 2.4.1 十二类技术文件 + 两类专项交付文档逐项核对表（均独立成册，定稿评审均为 PENDING）

| 协议编号 | 协议要求交付物名称 | 对应 PG | 主交付文档（`docs/delivery-v2.2.5/`） | 配套代码/数据/资产基线 |
|---|---|---|---|---|
| `2.4.1-1` | 本项目交付清单（含文档清单与软件产品清单） | `PG-089` | [09-project-delivery-manifest.md](09-project-delivery-manifest.md) + [README.md](README.md) | `worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json` + `bin/verify-delivery-manifest.sh` |
| `2.4.1-2` / `2.3.1.3-2` | 本项目实施方案（总体实施规划） | `PG-090` | [10-overall-implementation-plan.md](10-overall-implementation-plan.md) | `docs/implementation/dts-architecture-2025-11-16.md` + `01-system-architecture-and-design.md` |
| `2.4.1-3` / `2.3.1.1-1` | 数据管理制度（含流程）体系文件（九类完整制度） | `PG-091` | [11-data-governance-policy-system.md](11-data-governance-policy-system.md) | `docs/implementation/governance/dg.md` + `worklog/v2.2.4/s10/datagovernance/01-planning/governance-operating-plan.json` |
| `2.4.1-4` / `2.3.1.1-2` | 数据标准体系文件（含主数据/元数据/指标/模型规范） | `PG-092` | [12-data-standard-system-and-mdm-instances.md](12-data-standard-system-and-mdm-instances.md) | `worklog/v2.2.4/s10/datagovernance/01-planning/procurement/*.json` + 既有 5 域标准资产 |
| `2.4.1-5` | 数据管理平台需求规格说明书 | `PG-093` | [13-platform-requirements-specification.md](13-platform-requirements-specification.md) | `worklog/v2.2.5/sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/assets/protocol-gap-task-matrix.csv` |
| `2.4.1-6` | 数据管理平台设计方案（概要/详细/数据库） | `PG-094` | [01-system-architecture-and-design.md](01-system-architecture-and-design.md) | `source/dts-platform/src/main/resources/config/liquibase/master.xml`（含 `20261202_01`～`20261202_19`） |
| `2.4.1-7` / `2.3.3.5-1` | 数据管理平台内部测试计划与测试报告 | `PG-084` | [14-internal-test-plan-and-report.md](14-internal-test-plan-and-report.md) | [07-performance-benchmark-plan-and-scripts.md](07-performance-benchmark-plan-and-scripts.md) + [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md) |
| `2.4.1-8` | 集成接口说明 | `PG-095` | [02-interface-and-integration-spec.md](02-interface-and-integration-spec.md) | `docs/intergration/mdm/DTS主数据接口接入指南.md` + `docs/intergration/pki/pki-auth.md` |
| `2.4.1-9` | 数据管理平台安装部署手册 | `PG-068` | [03-deployment-ops-backup-and-migration.md](03-deployment-ops-backup-and-migration.md) | `docker-compose-app.yml` + `docker-compose.ha.yml` + `docker-compose.mdm.yml` + `docs/release/v2.2.3/offline-upgrade-guide-kylin-kunpeng.md` |
| `2.4.1-10` | 数据管理平台用户使用手册 | `PG-076` | [04-user-and-training-manual.md](04-user-and-training-manual.md) | `source/dts-platform-webapp/src/features/help-center/helpTopics.ts` + `docs/user-guide/` |
| `2.4.1-11` | 数据管理平台三员操作及系统维护手册 | `PG-096` | [15-three-admins-ops-and-security-manual.md](15-three-admins-ops-and-security-manual.md) | [05-security-and-compliance-matrix.md](05-security-and-compliance-matrix.md) + `bin/dts-keycloak-apply-security-policy.sh` |
| `2.4.1-12` | 培训计划和培训材料 | `PG-097` | [04-user-and-training-manual.md](04-user-and-training-manual.md) §4 | [15-three-admins-ops-and-security-manual.md](15-three-admins-ops-and-security-manual.md)（三员实操培训章节） |
| `2.3.3.1-4` | 部署问题及解决方案知识库（含重要 BUG 回归台账） | `PG-069, PG-086` | [16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md) | [03-deployment-ops-backup-and-migration.md](03-deployment-ops-backup-and-migration.md) §7 + [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md) |
| `2.4.1-表一-2` | 主数据实例文档（人员等不少于 3 个实例） | `PG-099` | [12-data-standard-system-and-mdm-instances.md](12-data-standard-system-and-mdm-instances.md) | [04-user-and-training-manual.md](04-user-and-training-manual.md) §5 + `source/dts-mdm/` + `bin/dts-mdm-migrate.sh` |

---

## 3. 核心运维、合规、压测与校验脚本清单

| 脚本路径 | 对应条款 / GAP / PG | 核心能力与阶段 1 验证状态 | 阶段 2–4 执行时机（PENDING） |
|---|---|---|---|
| [docs/delivery-v2.2.5/scripts/benchmark-dts-api.sh](scripts/benchmark-dts-api.sh) | `2.3.3.4-1..3` / `GAP-45` / `PG-081～083` | 覆盖单表查询（≤3s）、复杂查询（≤6s）、并发（≥200）及 `mixed_core` 混合核心接口（OpenAPI + BI KPI）5 分钟稳态 ≥500 QPS 门禁压测；已通过 `bash -n` 静态校验 | 待阶段 2–3 在 `116.204.25.38` 部署正式 ARM64 包后实机压测并归档原始日志 |
| [bin/dts-ha-check.sh](../../bin/dts-ha-check.sh) | `2.3.3.3-6/7` / `GAP-26/27` / `PG-079～080` | 配合 `docker-compose.ha.yml` 执行无状态多副本与 Traefik 主动健康检查核验（`--config-only` 配置静态校核 + `--live` 运行态多实例及故障摘除核验）；阶段 1 配置模式校验通过 | 待甲方书面确认集群范围（`PG-142`）后在多节点环境执行 `--live` 实测 |
| [bin/dts-keycloak-apply-security-policy.sh](../../bin/dts-keycloak-apply-security-policy.sh) | `2.3.2.10-1` / `GAP-23` / `PG-061～062` | 幂等加固存量 Keycloak `S10` realm 口令复杂度（长度 ≥10、大小写+数字+特殊字符、历史口令 5 次）与防爆破锁定（5 次失败锁 15 分钟），支持读回逐项数值校验与 fail-closed | 待阶段 3 升级 `/data/dts-stack` 时同步执行加固并留存读回证据 |
| [bin/dts-backup](../../bin/dts-backup) | `2.3.2.5-3` / `GAP-16` / `PG-041～043` | PostgreSQL 17 全量/增量备份、应用数据文件归档（`app-data.tar.gz`）、非空制品校验及 `--restore` 隔离恢复演练；阶段 1 语法与演练路径验证通过 | 待阶段 3–4 在目标鲲鹏环境实操全量+增量备份及隔离恢复取证 |
| [bin/verify-delivery-manifest.sh](../../bin/verify-delivery-manifest.sh) | `2.4.1-1` / `PG-089` / `GAP-01/05/06/29` | 校验 `worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json` 全部注册交付件及 7 套离线 dbt 模型包 SHA-256；当前本机校验 **`checked=383 missing=0 mismatches=0`** | 待阶段 2 出包与介质刻录前再次复验并附入双套光盘校验清单 |

> 配套交付编排与专项工具：`docker-compose.ha.yml`（多节点无状态 HA 叠加配置）、`docker-compose.mdm.yml` + `builds/dts-mdm/Dockerfile{,.offline}`（独立 `dts-mdm` 容器化与离线构建配置，正式纳入 `imgversion.conf` 前须经用户确认）、`bin/dts-dept-code-unify.sh`（F5 跨服务部门编码统一迁移/回滚工具）、`bin/dts-mdm-migrate.sh`（F6 主数据迁移与对账工具）、`bin/dts-opm-credential.sh`（用友 ERP OPM 凭据工具）、`bin/dts-upgrade` / `bin/dts-upgrade-rollback`（离线一键升级与回滚脚本）。

---

## 4. 七套离线 dbt 数仓模型包与采购域治理资产总览（`checked=383 missing=0 mismatches=0`）

全部 7 套业务域离线 dbt 模型交付包均已登记在 `worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json` 并通过 `bin/verify-delivery-manifest.sh` 零缺件、零校验误差验证：

| 序号 | 业务域 | 交付包路径（相对 `worklog/v2.2.4/s10/datagovernance/`） | 模型数 / 测试数 | 源码基线 / 构建架构 | 备注与阶段 2–4 待办 |
|---|---|---|---:|---|---|
| 1 | 项目管理（`pjm`） | `06-delivery/packages/pjm/pjm-dbt-model-20261113-r8-integrated.zip` | 73 / 168 | `8924551d0`（`4cfd63680` 重打包，含 `PjmR8DeliveryPackageContractTest`） | 已在 `v2.2.5` 按源码重打包；待阶段 2 ARM64 复核与 F3 真实目标屏验收 |
| 2 | 设备管理（`eqp`） | `06-delivery/packages/eqp/eqp-dbt-model-20261113-r3-integrated.zip` | 24 / 60 | `38a3b6608` / `linux/arm64` | 已有 ARM64 离线校验记录；随 `v2.2.5` 回归验收 |
| 3 | 财务经费（`finance`） | `06-delivery/packages/finance/finance-dbt-model-20261113-r4-integrated.zip` | 29 / 87 | `56b5a815c` / `linux/arm64` | 覆盖 `PG-102` 财务类指标；待甲方真实口径终验 |
| 4 | 知识产权（`patent`） | `06-delivery/packages/patent/patent-dbt-model-20261113-r5-integrated.zip` | 7 / 18 | `5f39faea9` / `linux/arm64` | 已有 ARM64 离线校验记录；随整栈验收 |
| 5 | 科研合同（`research-contract`） | `06-delivery/packages/research-contract/research-contract-dbt-model-20261113-r3-integrated.zip` | 4 / 14 | `56b5a815c` / `linux/arm64` | 已有 ARM64 离线校验记录；随整栈验收 |
| 6 | 质量管理（`quality`） | `06-delivery/packages/quality/quality-dbt-model-20261130-r5-integrated.zip` | 17 / 64 | `756fc327b` / `linux/arm64` | 承接 QMIS 质量域模型；待 `PG-109` 真实接口联调 |
| 7 | **采购业务域（`procurement`）** | `06-delivery/packages/procurement/procurement-dbt-model-20261202-r1-integrated.zip` | **12 / 46** | `c6fcc9eab`（`d413da9a8` 入库 + `b226dfb35` 补齐 16 条质量规则） / `linux/amd64` | 覆盖 `GAP-01/05/06/28/29`（`PG-100/101/105/140`），含 01 规划标准、02 ODS 模板、03 dbt 模型、**04 质量规则包（16 条，`procurement-quality-rules.json`）**、**05 三套大屏（计划执行/供应商履约/合同签订进度）**，已通过 `ProcurementDeliveryPackageContractTest` 与 `ProcurementGovernanceAssetsContractTest`；**阶段 2 ARM64 复验与阶段 4 甲方真实源对账/签收仍为 PENDING** |
