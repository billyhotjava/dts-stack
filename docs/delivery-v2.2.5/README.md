# DTS 数据管理平台 v2.2.5 正式交付文档与验收资产总索引

- **版本基线**：`v2.2.5`（对应 Sprint 113 `V225-F1`～`V225-F6` 协议差距快速补齐与核心能力收口；当前远端代码基线 `origin/v2.2.5 @ c6fcc9eab`，叠加采购域离线 dbt 模型交付包 `procurement-dbt-model-20261202-r1-integrated.zip`）
- **编制与刷新日期**：2026-12-02（初版底稿基线 `e4ef1953a`，已同步刷新至 `c6fcc9eab`）
- **适用范围**：对齐技术协议 [docs/req/dts.pdf](../req/dts.pdf) 原文对照 125 条、2026-12-02 复核版真实基线 GAP 45 条（含原 1–29 号与新增 30–45 号）及逐项跟踪 PG/Jira 144 项（`PG-001`～`PG-144`），汇总交付文档定稿底稿、外部联调清单、信创与集群专项决策、安全合规对照矩阵、性能压测套件与外部签收台账。
- **物理交付规格（协议 `2.4.1` / `2.4.2`）**：终版评审通过后须导出 **纸质版 1 套 + 不可擦写光盘 2 套**（含兼容 Office `.docx`/`.xlsx` 可编辑版与盖章扫描 `.pdf` 版，另附 2 套含源码/补丁的正式软件安装介质）。

> **诚实交付边界声明（严禁混淆四阶段状态）**
> - **阶段 1（源码、本机测试与离线模型包）**：截至 `origin/v2.2.5 @ c6fcc9eab`（含 `01d6180f1`、`5f8ee964d`、`0e0df46c8`、`96d1e7b9a`、`8924551d0`、`4cfd63680`、`c6fcc9eab` 全部 Wave R2-0～R2-2 与 Round 3 源码补齐）以及本轮采购域离线 dbt 交付包 `procurement-dbt-model-20261202-r1-integrated.zip`，本目录全部文档与脚本均为基于真实源码核验生成的**工程交付底稿与可执行验证工具**（阶段 1 已完成并本机验证）。
> - **阶段 2（远程鲲鹏 `116.204.25.38` ARM64 正式构建与出包）**：**未执行 / PENDING**（此前仅旧提交 `f5e0ddae3` 产过 `dts-patch-20261202-v225-r2`；`4f6238c41`～`c6fcc9eab` 及后续提交尚未在 ARM64 正式构建；**2026-12-02 晚间 `116.204.25.38` SSH 临时不可达，远程构建暂挂待主机恢复**）。
> - **阶段 3（纯部署目录 `116.204.25.38:/data/dts-stack` 容器部署）**：**未执行 / PENDING**（须待阶段 2 正式出包并经用户确认后执行升级部署）。
> - **阶段 4（真实页面验收、实机压测、外部联调、甲方口径确认、14 份正式文档定稿与指定机构安全测评）**：**未执行 / PENDING**。凡涉及鲲鹏实机压测、外部业务系统真机联调、甲方书面口径确认、指定机构离线/在线安全密评出证、现场部署演练及客户书面签收的事项，均已逐项单列为外部前置依赖，**未在实机取得原始日志或盖章扫描件前，严禁宣称客户已验收或测评已通过**。

---

## 1. 交付文档总览与协议跟踪项映射

| 序号 | 交付文档 / 脚本 | 覆盖 PG 编号 | 覆盖协议核心事项 | 当前状态（阶段 1 底稿） | 阶段 2–4 外部待闭环动作（PENDING） |
|---|---|---|---|---|---|
| 01 | [系统总体架构、详细设计与数据库设计](01-system-architecture-and-design.md) | `PG-089, 090, 091, 093, 094, 133` | 项目交付清单架构、实施方案技术路线、数据治理制度与平台设计、需求规格追溯、概要/详细/数据库设计、B/S Java 架构说明 | **代码/文档工程稿已交付** | 随最终 ARM64 正式包刷新 SHA/镜像 ID 并由甲方评审签字 |
| 02 | [集成接口规范与外部系统联调台账](02-interface-and-integration-spec.md) | `PG-092, 095, 107～112, 136, 066` | 开放接口规范（JSON/XML/CSV、元数据、字典、受控更新、MDM）与 ERP 用友 OPM、PLM、QMIS、一体化平台、第三方应用、多系统 SSO、PKI/USBKey 联调清单 | **工程规范与离线契约已交付** | 待甲方提供真实账套/测试环境/USBKey 完成真机联调签字 |
| 03 | [安装部署、运维、备份恢复与数据迁移手册](03-deployment-ops-backup-and-migration.md) | `PG-068, 069, 070, 084, 086, 093～096, 132, 134, 135` | 离线安装部署、升级回滚、PG 17 增量备份与 `--restore` 隔离恢复演练（`bin/dts-backup`）、故障应急预案、数据迁移方案、部署问题库与先测试后发布台账 | **脚本与工程手册已交付（主机口径已按 `T059` 统一为 `116.204.25.38`）** | 待 `116.204.25.38` 恢复并产出 `v2.2.5` 正式 ARM64 交付包后实操演练取证 |
| 04 | [用户操作手册、三员维护手册与培训大纲](04-user-and-training-manual.md) | `PG-076, 096, 097, 099, 116` | 全平台 12 大功能域用户操作流程（含 v2.2.5 新增能力）、三员分立操作维护手册、培训计划/课程大纲及 ≥3 个主数据实例文档 | **工程手册与大纲已交付** | 实机截图补全、导出 Office/PDF 定稿并开展现场培训签到归档 |
| 05 | [安全设计、等保/密评/商密控制项映射矩阵](05-security-and-compliance-matrix.md) | `PG-063～065, 067, 070～072` | 批准安全控制项到真实源码/配置/Liquibase 逐条对照矩阵（含 `GAP-23` Keycloak 校验与 `GAP-38` 统一行列脱敏）、双环境清单模板、信创 OS 与 360/奇安信浏览器兼容核验清单 | **代码自检矩阵已交付** | 待甲方指定测评机构开展离线/在线测评并归档正式测评报告 |
| 06 | [信创运行库适配评估与多节点集群决策方案](06-xinchuang-db-and-cluster-decision.md) | `PG-073, 074, 075, 079, 080, 142` | 基于全仓 Liquibase 与原生 SQL 扫描的达梦/人大金仓/GaussDB/OceanBase 兼容性评估、`GAP-24` 多库方言与驱动适配能力、四库外部接入实测清单、BI 标准口径、多节点 HA/LB（△）方案与书面决策单 | **工程评估与方言代码已交付** | 须甲方第一时间书面锁定目标信创运行库及集群范围（走 `PG-142`）并开展四库真机实测 |
| 07 | [性能压测方案与自动化压测套件](07-performance-benchmark-plan-and-scripts.md) + [benchmark-dts-api.sh](scripts/benchmark-dts-api.sh) | `PG-076, 081, 082, 083, 084, 085` | 在线 ≥1000 / 并发 ≥200、单表 ≤3s / 复杂 ≤6s、核心接口 `mixed_core` 5 分钟 ≥500 QPS 稳态门禁压测方案、异常故障测试矩阵及可执行压测脚本 | **压测方案与 `GAP-45` 脚本已交付（`bash -n` 通过）** | 待部署 `v2.2.5` 正式 ARM64 交付包后在 `116.204.25.38` 实机执行压测并归档原始日志 |
| 08 | [验收测试与外部履约/签收责任台账](08-acceptance-test-and-external-signoff-ledger.md) | `PG-064～065, 067, 070～072, 084～088, 106, 113～119, 132～135, 141～144` | 14 份正式文档签收追踪、涉密资质、驻场团队与专家、保密交底、培训实施、双套介质、质保安排及 `PG-142` 书面范围变更台账 | **台账骨架与工程状态已就绪** | 项目经理及甲方现场逐项补齐扫描件、签字单与原件核验记录 |

---

## 2. 14 份协议规定正式交付文档逐项定位（`PG-068/069/076/084/086/089～097/099`；定稿评审均为 PENDING）

| 序号 | 协议正式交付物名称 | 对应 PG | v2.2.5 底稿与复用基线 |
|---|---|---|---|
| 1 | 项目交付清单 | `PG-089` | 本文档 + `worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json` + `bin/verify-delivery-manifest.sh` |
| 2 | 本项目实施方案 | `PG-090` | `01-system-architecture-and-design.md` §1/§6 + `docs/implementation/dts-architecture-2025-11-16.md` |
| 3 | 数据管理制度及流程体系文件（九类完整制度，含独立主数据/指标数据管理制度） | `PG-091` | `01-system-architecture-and-design.md` §5（5.1–5.9） + `docs/implementation/governance/dg.md` + `worklog/v2.2.4/s10/datagovernance/01-planning/governance-operating-plan.json` |
| 4 | 数据标准体系文件（含采购/供应商标准） | `PG-092` | `worklog/v2.2.4/s10/datagovernance/01-planning/procurement/procurement-{subject-domain,data-standards,indicator-standards}.json` + 既有 5 域标准资产 |
| 5 | 需求规格说明书 | `PG-093` | `01-system-architecture-and-design.md` §2 + `worklog/v2.2.5/sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/assets/protocol-gap-task-matrix.csv` |
| 6 | 平台设计方案（概要/详细/数据库） | `PG-094` | `01-system-architecture-and-design.md` §3–§4 |
| 7 | 内部测试报告（功能/性能/接口/异常） | `PG-084` | `07-performance-benchmark-plan-and-scripts.md` + `08-acceptance-test-and-external-signoff-ledger.md` §2 + `worklog/v2.2.4/s10/release/20261201/md/02-测试报告.md` |
| 8 | 集成接口说明 | `PG-095` | `02-interface-and-integration-spec.md` + `docs/intergration/mdm/DTS主数据接口接入指南.md` + `docs/intergration/pki/pki-auth.md` |
| 9 | 安装部署手册 | `PG-068` | `03-deployment-ops-backup-and-migration.md` §1–§4 + `docs/release/v2.2.3/offline-upgrade-guide-kylin-kunpeng.md` |
| 10 | 用户操作手册 | `PG-076` | `04-user-and-training-manual.md` §1–§2 + `docs/user-guide/` |
| 11 | 三员操作及系统维护手册 | `PG-096` | `04-user-and-training-manual.md` §3 + `03-deployment-ops-backup-and-migration.md` §5–§7 |
| 12 | 培训计划和培训材料 | `PG-097` | `04-user-and-training-manual.md` §4 |
| 13 | 部署问题库 & 重要 BUG 回归追踪台账 | `PG-069, PG-086` | `03-deployment-ops-backup-and-migration.md` §8 + `08-acceptance-test-and-external-signoff-ledger.md` §3 |
| 14 | 主数据实例文档（≥3 个实例）与采购域治理包 | `PG-099, PG-100/101/105/140` | `04-user-and-training-manual.md` §5 + `worklog/v2.2.4/s10/datagovernance/{01-planning,02-ingestion,03-modeling,05-applications}/procurement/` + `06-delivery/packages/procurement/procurement-dbt-model-20261202-r1-integrated.zip` |

---

## 3. 采购业务域三主题工程交付包索引（`V225-F1/S12/T01`，关联 `GAP-01/05/06/28/29`）

| 资产阶段 | 目录与关键文件 | 对应主题、构建验证与待办边界 |
|---|---|---|
| 01 规划与标准 | `worklog/v2.2.4/s10/datagovernance/01-planning/procurement/`：`procurement-subject-domain.json`、`procurement-data-standards.json`、`procurement-indicator-standards.json` | 全口径采购计划执行、供应商履约评价、合同签订进度（`PG-100/101/105/140`） |
| 02 ODS 采集模板 | `worklog/v2.2.4/s10/datagovernance/02-ingestion/procurement/procurement-ods-templates.json` | `ods_proc_purchase_plan`、`ods_proc_supplier_perf`、`ods_proc_contract_progress`（含 `_dts_task_id`/`_dts_batch_id`/`_dts_ingested_at`） |
| 03 数仓 dbt 模型与测试 | `worklog/v2.2.4/s10/datagovernance/03-modeling/procurement/dbt/`（3 STG + 3 DWD + 3 DWS + 3 ADS + 4 项对账与跨批次保留测试） | 保留 `resp_dept_code` 与全部比率分子分母列，遵循 `dim-code-design` 稳定 ASCII 编码规范 |
| 05 BI 驾驶舱大屏 | `worklog/v2.2.4/s10/datagovernance/05-applications/procurement/`：`screen-proc-plan-execution.json`、`screen-proc-supplier-performance.json`、`screen-proc-contract-progress.json` | 全部 SQL 组件内置服务端部门权限过滤 `IN ({{deptCodes}})` 与分子分母实时重算 |
| 06 离线 dbt 交付包与校验 | `worklog/v2.2.4/s10/datagovernance/06-delivery/packages/procurement/`：`procurement-dbt-model-20261202-r1-integrated.zip`（`.sha256` + `procurement-integrated-build-evidence-20261202-r1.json`） | 基于 `c6fcc9eab` 与隔离 `postgres:17.6` + `dts-dbt:1.10.0` 构建（12 模型 / 3 外部源 / 46 测试全过 / 二次全量零漂移），已注册 `delivery-manifest.json`（`verify-delivery-manifest.sh` 通过）并通过 `ProcurementDeliveryPackageContractTest`；**阶段 3 部署与阶段 4 甲方真实源对账/签收仍为 PENDING** |
