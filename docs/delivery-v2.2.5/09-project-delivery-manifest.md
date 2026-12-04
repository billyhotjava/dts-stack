# DTS 数据管理平台 v2.2.5 本项目交付清单

## 1. 文档控制信息与交付边界声明

### 1.1 文档控制信息

| 属性项 | 内容 |
|---|---|
| 文档编号 | `S10-DTS-V225-DOC-09` |
| 文档名称 | DTS 数据管理平台 v2.2.5 本项目交付清单（含软件产品清单、离线数仓模型包清单与交付文档清单） |
| 对应技术协议条款 | `2.4.1-1`（PDF p.13，★实质性）、`2.4.1-交付形式`（PDF p.13）、`2.4.1 表一`（PDF p.14）、`2.4.2-1`（PDF p.14） |
| 对应内部跟踪编号 | `T081` / `PG-089` / `S10DC-335`；关联 `PG-106` / `S10DC-352`（双套软件安装介质） |
| 产品版本与源码基线 | `v2.2.5`（Git 分支 `v2.2.5`，源码基线 `ab2ab9163`，完整 SHA `ab2ab9163b8b824fd81ef20c203db0c612dc2395`，含 Batch R5-2 `5653d35e3`、Batch R6-1 对抗审计加固与 Batch R6-2 文档校准） |
| 目标生产运行架构 | 华为鲲鹏 `linux/arm64`（远程构建/部署验证主机 `116.204.25.38`，纯部署目录 `/data/dts-stack`） |
| 权威镜像命名清单 | 仓库根目录 [imgversion.conf](../../imgversion.conf)（唯一命名依据，禁止非声明标签与重打 tag 替代一致性验证） |
| 编制日期与当前版次 | `2026-12-03` / `v2.2.5-R6 工程交付评审稿（STAGE1_READY）` |

### 1.2 四阶段诚实交付状态声明

> [!IMPORTANT]
> 本清单严格按照项目四阶段治理口径分别如实报告各阶段客观事实，**未执行的远程构建、容器部署、实机压测、外部联调与甲方盖章签收均明确标为 `PENDING / NOT_EXECUTED`，严禁混淆工程底稿就绪与现场验收通过**。

| 交付阶段 | 涵盖范围 | 当前状态 | 客观事实说明与关闭条件 |
|---|---|---|---|
| **阶段 1：源码、本机测试、离线模型包与交付文档工程稿** | `v2.2.5`（`ab2ab9163`，含 Batch R6-1 86 文件对抗审计加固与 Batch R6-2 文档台账校准）全量源码与本机单元/契约/集成测试、7 业务域离线 dbt 模型交付包与 SHA-256 校验、采购域质量规则包、30 份现行 BI 大屏 JSON、16 份正式交付文档底稿与自动化校验脚本 | **已完成并本机验证（`STAGE1_DONE`）** | 离线资产清单经 `bin/verify-delivery-manifest.sh` 核验零缺失、零哈希漂移（`checked=383 missing=0 mismatches=0`）；核心服务与对抗回归测试本机通过 |
| **阶段 2：远程鲲鹏 `116.204.25.38` ARM64 正式构建与出包** | 在 `116.204.25.38` 编译同步目录 `/opt/s10-stack/v2.2.5` 干净工作区拉齐目标 SHA 后，严格按 `imgversion.conf` 构建全部 ARM64 正式镜像并导出离线安装介质包与校验和 | **未执行（`PENDING`）** | 历史上仅旧提交 `f5e0ddae3` 产过补丁包 `dts-patch-20261202-v225-r2`；`4f6238c41`～`ab2ab9163` 及 Batch R6-2 尚未在 ARM64 正式构建（2026-12-02 晚间 `116.204.25.38` SSH 临时不可达，待主机恢复后执行） |
| **阶段 3：纯部署目录容器部署与基线加固** | 经用户书面确认后，仅通过正式交付包在 `116.204.25.38:/data/dts-stack` 及甲方现场测试/正式双环境执行部署升级、Keycloak `S10` Realm 安全基线加固及 F5 部门编码统一升级演练 | **未执行（`PENDING`）** | 须待阶段 2 正式出包、逐项核对镜像 ID/Digest 与 `.env` 一致并取得用户部署确认后执行 |
| **阶段 4：真实页面验收、实机压测、外部联调、第三方测评与客户终验签收** | Chrome 95 / 360 极速（78+）/ 奇安信浏览器真机回归、`mixed_core` ≥500 QPS 实机压测、ERP/PLM/QMIS/一体化平台/SSO/PKI 真机联调、指定机构离线/在线安全测评、文档鲜章纸质与双套光盘签收 | **未执行（`PENDING`）** | 须待阶段 3 部署完成后在真实目标环境采集原始日志、对账单、第三方测评报告及甲方盖章签字扫描件后关闭 |

---

## 2. 软件产品交付清单

所有 DTS 自有应用镜像、运行时自有镜像及基础依赖组件镜像的名称与标签均**逐字严格对应**仓库根目录已提交的 [imgversion.conf](../../imgversion.conf)。同一固定标签（如 `:1.0.0`）的不同构建版本，必须通过阶段 2 正式构建清单中的 **镜像 ID（`Image ID` / `RepoDigest`）+ Git 源码 SHA** 唯一识别并保留回滚依据。

### 2.1 DTS 自有应用与自有运行时镜像清单（10 项，严格匹配 `imgversion.conf`）

| 序号 | `imgversion.conf` 配置键 | 正式镜像名称与标签 | 对应源码 / 构建目录 | 核心业务职责说明 | 阶段 2 ARM64 镜像 ID / Digest |
|---|---|---|---|---|---|
| 1 | `IMAGE_DTS_ADMIN` | `dts-admin:1.0.0` | `source/dts-admin` | 三员分立权限管理、Keycloak 策略同步与防爆破、PKI/USBKey 验签、MDM 组织/人员网关与导出、部门编码统一治理、协议六要素集中审计中心 | `PENDING_STAGE2_ARM64_BUILD` |
| 2 | `IMAGE_DTS_PLATFORM` | `dts-platform:1.0.0` | `source/dts-platform` | 数据架构（多级主题域）、数据标准与附件审批、自定义数据填报、12 组件图形化加工与沙箱脚本执行、元数据暂存审批与自定义元模型、非结构化文件资产、生命周期严格审批与销毁证明、敏感值扫描/批量脱敏/定时备份、质量规则标准联动与预警清洗、指标中心（含自定义扩展属性）、运维告警与门户待办通知 | `PENDING_STAGE2_ARM64_BUILD` |
| 3 | `IMAGE_DTS_INGESTION` | `dts-ingestion:1.0.0` | `source/dts-ingestion` | 多源数据接入（JDBC 五库方言、用友 OPM HTTP、Excel/CSV/JSON/日志离线入湖、Kafka 断点续传与 Upsert、实时微批 PK 防漏采同步）、Addax 任务编排与统一受管 ODS 落库 | `PENDING_STAGE2_ARM64_BUILD` |
| 4 | `IMAGE_DTS_DATASERVICE` | `dts-dataservice:1.0.0` | `source/dts-dataservice` | 独立对外开放数据服务网关 `/openapi/**`（Token + IP 白名单 + 显式授权 + QPS 限流 + `maxLevel` 密级截断），支持 MDM、数据查询/批量/受控写入、元数据、数据字典及 JSON/XML/CSV 三格式协商 | `PENDING_STAGE2_ARM64_BUILD` |
| 5 | `IMAGE_DTS_ANALYTICS` | `dts-analytics:1.0.0` | `source/dts-analytics` | 领导驾驶舱可视化大屏（6 类交互、服务端部门范围 `IN ({{deptCodes}})` 强制过滤、公开屏多比例适配、多页模板与素材库）、自助分析（消费统一行列脱敏策略）、报表工厂（HTML/Markdown/Excel/PDF/Word `.docx`） | `PENDING_STAGE2_ARM64_BUILD` |
| 6 | `IMAGE_DTS_ADMIN_WEBAPP` | `dts-admin-webapp:1.0.0` | `source/dts-admin-webapp` | 三员分立管理端前端（React 18 + TypeScript + Chrome 95 legacy 兼容），覆盖用户/角色/Keycloak 安全策略/部门统一/审计中心/运维配置 | `PENDING_STAGE2_ARM64_BUILD` |
| 7 | `IMAGE_DTS_PLATFORM_WEBAPP` | `dts-platform-webapp:1.0.0` | `source/dts-platform-webapp` | 统一业务门户、数据治理、BI 驾驶舱（原 `dts-analytics-webapp-modern` 已完整嵌入）、数据填报与在线帮助中心前端（完整保留全部菜单，内置 36 套离线 GeoJSON 地图，零公网依赖） | `PENDING_STAGE2_ARM64_BUILD` |
| 8 | `IMAGE_DBT` | `dts-dbt:1.10.0` | `builds/dts-dbt` | DTS 自有离线 dbt-postgres 1.10.0 运行时镜像，用于零外网环境下编译、运行与测试数仓分层模型包 | `PENDING_STAGE2_ARM64_BUILD` |
| 9 | `IMAGE_AIRFLOW` | `dts-airflow-om:2.9.3-om` | `builds/dts-airflow-om` | DTS 自有 Apache Airflow 2.9.3 调度编排与 OpenMetadata 采集集成运行时镜像 | `PENDING_STAGE2_ARM64_BUILD` |
| 10 | `IMAGE_ADDAX` | `dts-addax:6.3.0` | `builds/dts-addax` | DTS 自有 Addax 6.3.0 离线/增量异构数据同步执行引擎镜像（适配 PostgreSQL、达梦、Oracle、MySQL、SQL Server 等多源驱动） | `PENDING_STAGE2_ARM64_BUILD` |

> **退役与合并项说明（逐字核验自 `imgversion.conf`）**：
> - `IMAGE_DTS_ANALYTICS_WEBAPP_MODERN` 已移除，其 BI 分析与大屏界面完整内嵌于 `dts-platform-webapp:1.0.0`；
> - `IMAGE_DTS_METRICS` 已退出默认应用镜像集合，仅在使用 `docker-compose.legacy.yml` 历史兼容模式时显式启用；
> - 共享内部库模块 `source/dts-common` 与 `source/dts-session-core` 编译打包入各 Java 21 微服务制品，不单独产出运行容器镜像。

### 2.2 基础依赖与平台支撑组件镜像清单（严格匹配 `imgversion.conf`）

| 序号 | 组件类别 | `imgversion.conf` 配置键 | 正式镜像名称与标签 | 在平台中的核心作用 | 交付归属 |
|---|---|---|---|---|---|
| 1 | 反向代理与负载均衡 | `IMAGE_TRAEFIK` | `traefik:v3.5.2` | 统一入口网关、TLS 终端、前向鉴权与多实例无状态负载均衡 | 随离线运行包交付 |
| 2 | 关系型运行库与数仓 | `IMAGE_POSTGRES` | `postgres:17.6` | 平台核心元数据运行库及数仓 ODS/DWD/DWS/ADS 承载库（支持 PG 17 原生增量备份） | 随离线运行包交付 |
| 3 | 消息队列 | `IMAGE_KAFKA` | `apache/kafka:4.1.2` | 内置 Kafka 消息总线，支撑 MQ 数据采集与断点续传 | 随离线运行包交付 |
| 4 | 消息队列运维界面 | `IMAGE_KAFKA_UI` | `provectuslabs/kafka-ui:v0.7.2` | Kafka 主题、消费组与积压情况可视化巡检工具 | 随离线运行包交付 |
| 5 | 统一身份认证（SSO） | `IMAGE_KEYCLOAK` | `quay.io/keycloak/keycloak:26.3.4` | OIDC 1.0 / OAuth 2.0 / SAML 2.0 统一认证中心、`S10` Realm 强口令与防爆破策略执行 | 随离线运行包交付 |
| 6 | 联邦计算引擎 | `IMAGE_TRINO` | `trinodb/trino:451` | 跨异构数据源联邦 SQL 查询与探索分析引擎 | 随离线运行包交付 |
| 7 | 检索引擎 | `IMAGE_ELASTICSEARCH` | `docker.elastic.co/elasticsearch/elasticsearch:8.11.4` | OpenMetadata 与资产目录全文检索索引引擎 | 随离线运行包交付 |
| 8 | 元数据服务 | `IMAGE_OPENMETADATA` | `openmetadata/server:1.11.5` | 技术元数据存储、血缘图谱与目录服务底座 | 随离线运行包交付 |
| 9 | 元数据采集器 | `IMAGE_OPENMETADATA_INGESTION` | `openmetadata/ingestion:1.11.5` | 定时/手工元数据提取与血缘同步执行器 | 随离线运行包交付 |
| 10 | 离线构建辅助（Java） | `IMAGE_MAVEN` | `maven:3.9.9-eclipse-temurin-21` | 源码离线编译构建用 JDK 21 + Maven 3.9.9 基础镜像（非生产运行容器） | 随源码构建介质交付 |
| 11 | 离线构建辅助（前端） | `IMAGE_DEV_NODE` | `node:22-bookworm` | 前端离线构建专用 Node 22 基础镜像（非生产运行容器） | 随源码构建介质交付 |

### 2.3 独立模块 `V225-F6`（独立主数据服务 `dts-mdm`）状态说明

| 核验维度 | 当前真实状态（截至 `b226dfb35`） |
|---|---|
| 所属功能范围 | `V225-F6` 独立主数据模块（关联 `GAP-07` / 协议 `2.3.1.2-4`），独立管理组织机构（`mdm_organization`）、人员（`mdm_person`）与单调变更游标（`mdm_change_log`），拥有独立 PostgreSQL 数据库 `dts_mdm`，零反向耦合 |
| 阶段 1 已落盘工程资产 | ① 独立后端源码 `source/dts-mdm`（含单元与集成测试）；② 多阶段与纯离线构建模板 `builds/dts-mdm/Dockerfile`、`builds/dts-mdm/Dockerfile.offline`；③ 已纳入 `imgversion.conf`（`dts-mdm:1.0.0`）、父 pom、`builds/dts-build.sh` 与 `docker-compose-app.yml` / `docker-compose.legacy.yml`；④ 数据迁移、对账与按批次行级回滚脚本 `bin/dts-mdm-migrate.sh`；⑤ 正式发布合入草案 [formal-release-config-draft.md](../../worklog/v2.2.5/sprint-113-202612-protocol-gap-delivery/features/F6-独立主数据模块/assets/formal-release-config-draft.md) |
| **正式清单与部署待确认边界** | **严格遵守镜像与部署红线：`IMAGE_DTS_MDM=dts-mdm:1.0.0` 当前尚未合入仓库根 `imgversion.conf`、`source/pom.xml` 及基础 `docker-compose-app.yml`**。默认生产部署仍沿用 `dts-admin` 主数据网关 + `dts-dataservice` 本地快照稳定链路；是否启用独立 `dts-mdm` 容器并纳入本次正式交付镜像集，须经用户/甲方书面确认后按草案补丁合入正式配置，再在 `116.204.25.38` 重新执行阶段 2 正式构建、迁移对账与灰度切换 |

### 2.4 编排配置、自动化运维与验证脚本交付件

| 类别 | 仓库路径 | 功能说明与阶段状态 |
|---|---|---|
| 核心应用编排 | `docker-compose-app.yml` | 标准整栈生产编排配置，全部镜像标签严格引用 `imgversion.conf` / `.env`（阶段 1 就绪） |
| 多节点 HA/LB 可选叠加编排 | [docker-compose.ha.yml](../../docker-compose.ha.yml) + `bin/dts-ha-check.sh` | 对应 `GAP-26/27`（`PG-079/080`），支持无状态服务多副本扩展与 Traefik 负载均衡健康核验（配置静态校验就绪；多主机集群依赖外部共享库与 Redis 须走 `PG-142` 口径确认） |
| 独立主数据服务 | `docker-compose-app.yml` 中 `dts-mdm` 服务段 + `bin/dts-mdm-migrate.sh` | 对应 `V225-F6`，随正式交付包部署；`DTS_MDM_BASE_URL` 默认留空，支持影子导入、dry-run 迁移、一致性对账与回滚 |
| 备份与隔离恢复脚本 | `bin/dts-backup` | 支持全量 + PG 17 增量备份、应用数据归档 `app-data.tar.gz`、SHA-256 校验及 `--restore` / `--restore-check` 隔离恢复验证（阶段 1 就绪，实机演练待阶段 3） |
| Keycloak 安全基线脚本 | `bin/dts-keycloak-apply-security-policy.sh` | 幂等加固存量 `S10` Realm 强口令策略（`length(10)` 等 7 项规则）与登录防爆破策略（阶段 1 就绪，待阶段 3 在现场存量库执行） |
| 全平台部门编码统一脚本 | `bin/dts-dept-code-unify.sh` | 对应 `V225-F5`，支持 `audit-all`、`migrate --dry-run`、`migrate`、`rollback`、`complete` 全链路审计与迁移（阶段 1 就绪，待阶段 3 备份副本演练） |
| 交付清单哈希校验脚本 | `bin/verify-delivery-manifest.sh` | 自动核对 `delivery-manifest.json` 中所有注册文件与 ZIP 离线包存在性及 SHA-256 一致性（本机执行通过 `missing=0 mismatches=0`） |
| 自动化性能压测脚本 | [scripts/benchmark-dts-api.sh](scripts/benchmark-dts-api.sh) | 对应 `GAP-45`（`PG-081`～`083`），支持单表/复杂查询时延与 `mixed_core` ≥500 QPS 5 分钟稳态门禁压测（`bash -n` 通过，实机压测待阶段 3/4） |

### 2.5 正式软件安装介质交付规格（协议 `2.4.2-1` / `PG-106`）

依据技术协议 `2.4.2-1`，项目验收时交付**两套不可擦写光盘介质（正式版 1 套 + 备份版 1 套）**，两套介质内容与 SHA-256 校验值严格一致，均对应同一冻结 Git 提交 SHA：

| 介质目录分区 | 包含交付内容 | 当前状态 |
|---|---|---|
| `/01-images/` | 按 `imgversion.conf` 导出的全部 `linux/arm64` 离线容器镜像 `.tar.gz` 及 `images-sha256.txt`、`build-manifest.json`（含镜像 ID/Digest 与源码 SHA） | `PENDING_STAGE2_ARM64_BUILD` |
| `/02-source-and-patch/` | 冻结基线对应完整平台二次开发源码归档、正式发布补丁包、Liquibase 全量迁移脚本（610+ 份）与离线构建说明 | `PENDING_STAGE2_ARM64_BUILD` |
| `/03-deploy-and-scripts/` | `docker-compose-app.yml`、可选叠加编排、`init.sh` / 升级回滚脚本及全部 `bin/dts-*.sh` 运维工具 | `PENDING_STAGE2_ARM64_BUILD` |
| `/04-datagovernance-packages/` | 7 个业务域离线 dbt 模型包（ZIP + `.sha256` + 构建证据 JSON）、标准与质量规则包、30 份现行 BI 大屏 JSON 及 `delivery-manifest.json` | `STAGE1_READY`（随阶段 2 统一刻录） |
| `/05-checksums/` | 全介质递归 `MANIFEST.sha256` 与核验脚本 | `PENDING_STAGE2_ARM64_BUILD` |

---

## 3. 7 个业务域离线 dbt 模型交付包、质量规则包与大屏清单

以下全部离线资产路径、64 位 SHA-256、字节大小、模型数及 dbt 测试结果均直接核验自权威清单 [delivery-manifest.json](../../worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json) 与仓库实际落盘文件。

### 3.1 7 业务域离线 dbt 模型包全量清单

| 序号 | 业务域 | 离线模型交付包（ZIP 真实路径） | 完整 SHA-256 校验和 | 大小（Bytes） | 模型总数（规范 / 技术 / ODS / 外部源） | dbt 测试结果（Pass / Warn） | 二次全量零漂移 | 构建架构与源码 Commit | 质量规则包 / 画像资产 | 配套现行大屏数 |
|---|---|---|---|---:|---|---|---|---:|---|---:|
| 1 | **项目管理域（`pjm`）** | [pjm-dbt-model-20261113-r8-integrated.zip](../../worklog/v2.2.4/s10/datagovernance/06-delivery/packages/pjm/pjm-dbt-model-20261113-r8-integrated.zip) | `b481e1e8d98540ec9afa0c097ac44748931fd35c2774829ee64bd09c0de22150` | 409,178 | 73（53 / 20 / 10 / 0） | 168 Pass / 0 Warn | 是（`true`） | `8924551d0`（r8 重打包，待 ARM64 实机复验） | 包内嵌 168 项 dbt 测试（`pm_schema_v2.yml` 等） | **12 份现行**（+2 份 v5 草案） |
| 2 | **采购业务域（`procurement`）** | [procurement-dbt-model-20261202-r1-integrated.zip](../../worklog/v2.2.4/s10/datagovernance/06-delivery/packages/procurement/procurement-dbt-model-20261202-r1-integrated.zip) | `c0e1b6e6b6e0b36acea382468c20a832297e4735f6995c6153d0f92945685ae6` | 112,257 | 12（9 / 3 / 0 / 3） | 46 Pass / 0 Warn | 是（`true`） | `linux/amd64` / `c6fcc9eab`（阶段 2 同步 ARM64 复验） | 独立规则包 [procurement-quality-rules.json](../../worklog/v2.2.4/s10/datagovernance/04-quality/procurement/procurement-quality-rules.json)（**16 条规则**，`32,213 B`，SHA-256 `9d9248b7e39d7ed326d65e12df1ad34f52be97bf1ccddbda210e27d67c4fe0b0`）+ 46 项 dbt 测试 | **3 份现行** |
| 3 | **设备管理域（`eqp`）** | [eqp-dbt-model-20261113-r3-integrated.zip](../../worklog/v2.2.4/s10/datagovernance/06-delivery/packages/eqp/eqp-dbt-model-20261113-r3-integrated.zip) | `f44f837f550c8cfbd7e16aa7db841cc3447ada06f115244b235ed19cd60d014f` | 212,843 | 24（19 / 5 / 4 / 0） | 60 Pass / 3 Warn | 是（`true`） | `linux/arm64` / `38a3b6608` | 包内嵌 60 项 dbt 测试（含里程碑顺序、孤儿任务与汇总金额冲突测试） | **2 份现行** |
| 4 | **财务管理域（`finance`）** | [finance-dbt-model-20261113-r4-integrated.zip](../../worklog/v2.2.4/s10/datagovernance/06-delivery/packages/finance/finance-dbt-model-20261113-r4-integrated.zip) | `b9a8badff93e18dc0d038901386fd1b721a5eccd78243232a1555204465b3382` | 186,995 | 29（24 / 5 / 5 / 0） | 87 Pass / 0 Warn | 是（`true`） | `linux/arm64` / `56b5a815c` | 包内嵌 87 项 dbt 测试（预算/科研经费/合同余额/个人往来） | **5 份现行**（含科研采购合同 1 份） |
| 5 | **专利管理域（`patent`）** | [patent-dbt-model-20261113-r5-integrated.zip](../../worklog/v2.2.4/s10/datagovernance/06-delivery/packages/patent/patent-dbt-model-20261113-r5-integrated.zip) | `47ebf43d4ddc7b5f07c3be6ccc1250c1c60df593b5e1c4026587331d2f920f2e` | 99,988 | 7（6 / 1 / 1 / 0） | 18 Pass / 1 Warn | 是（`true`） | `linux/arm64` / `5f39faea9` | 领域质量画像 [domain-profile.html](../../worklog/v2.2.4/s10/datagovernance/04-quality/patent/domain-profile.html) + 18 项 dbt 测试 | **1 份现行** |
| 6 | **质量管理域（`quality`）** | [quality-dbt-model-20261130-r5-integrated.zip](../../worklog/v2.2.4/s10/datagovernance/06-delivery/packages/quality/quality-dbt-model-20261130-r5-integrated.zip) | `d56d5c5955ac4c2168d535fc59aa158559c192470a07c6aeb6647bcb820a3e30` | 174,057 | 17（15 / 2 / 2 / 0） | 64 Pass / 0 Warn | 是（`true`） | `linux/arm64` / `756fc327b` | 领域质量画像 [domain-profile.html](../../worklog/v2.2.4/s10/datagovernance/04-quality/quality/domain-profile.html) + 64 项 dbt 测试 + 2 份 ODS 初始化 SQL | **7 份现行** |
| 7 | **科研采购合同专题（`research-contract`）** | [research-contract-dbt-model-20261113-r3-integrated.zip](../../worklog/v2.2.4/s10/datagovernance/06-delivery/packages/research-contract/research-contract-dbt-model-20261113-r3-integrated.zip) | `691de858cd13df555183ab25aa336135ee442a94b7ab710bfb0a6a39ae03bb90` | 88,875 | 4（3 / 1 / 1 / 0） | 14 Pass / 0 Warn | 是（`true`） | `linux/arm64` / `56b5a815c` | 包内嵌 14 项 dbt 测试 | 归并计入财务域 `s10-fin-research-contract.json` |
| **合计** | **7 个业务域离线模型包** | **7 份集成 ZIP 包（附 `.sha256` 与构建证据 JSON）** | 经 `bin/verify-delivery-manifest.sh` 校验全量通过 | **1,284,193** | **166 个模型**（129 规范 / 37 技术） | **457 Pass / 4 Warn** | **7/7 通过** | 5 域 ARM64 已验 + 2 域待阶段 2 ARM64 复验 | **1 份独立 16 条 JSON 质量规则包 + 2 份质量画像 + 457 项 dbt 测试** | **30 份现行大屏**（+2 份草案） |

> **模型包运行态状态说明**：`procurement` 离线交付包在 `delivery-manifest.json` 中显式标记 `runtimeDeployment: "NOT_EXECUTED"`、`actualCustomerUiAcceptance: "NOT_EXECUTED"`；全部 7 域离线模型包与 30 份大屏 JSON 均须在阶段 3 部署后使用甲方真实业务数据完成逐屏对账与甲方书面签收（`PG-104 / PG-105`）。

### 3.2 30 份现行 BI 领导驾驶舱大屏资产明细索引

| 业务域 | 现行大屏数 | 大屏资产文件清单（均位于 `worklog/v2.2.4/s10/datagovernance/05-applications/`） |
|---|---:|---|
| 项目管理域（`pjm`） | 12（另 2 草案） | `pjm/current/`：`gpmc-strategic-overview-v4.json`、`gpmc-overview-v4.json`、`gpmc-execution-board-v4.json`、`gpmc-budget-board-v4.json`、`gpmc-quality-board-v4.json`、`gpmc-risk-board-v4.json`、`gpmc-tech-state-board-v4.json`、`gpmc-drill-execution-v4.json`、`gpmc-drill-budget-v4.json`、`gpmc-drill-quality-v4.json`、`gpmc-drill-risk-v4.json`、`gpmc-drill-tech-state-v4.json`（另 `pjm/drafts/` 含 `gpmc-strategic-overview-v5-dark.json`、`gpmc-strategic-overview-v5-light.json` 2 份深浅色草案） |
| 采购业务域（`procurement`） | 3 | `procurement/`：`screen-proc-plan-execution.json`（全口径采购计划执行）、`screen-proc-supplier-performance.json`（供应商履约评价）、`screen-proc-contract-progress.json`（采购合同签订进度） |
| 质量管理域（`quality`） | 7 | `quality/current/`：`s10-quality-ncr-board.json`、`s10-quality-goal-board.json`、`s10-quality-goal-board-v2.json`、`s10-quality-goal-overview-v3.json`、`s10-quality-goal-overview-v4.json`、`s10-quality-goal-detail-v3.json`、`s10-quality-goal-detail-v4.json` |
| 财务管理域（`finance`） | 5 | `finance/current/`：`s10-fin-budget-execution.json`、`s10-fin-research-fund.json`、`s10-fin-research-contract.json`、`s10-fin-contract-balance.json`、`s10-fin-personal-balance.json` |
| 设备管理域（`eqp`） | 2 | `eqp/current/`：`gpmc-eqp-tracking-20261026-r3.json`、`gpmc-eqp-risk-20261026.json` |
| 专利管理域（`patent`） | 1 | `patent/current/`：`s10-patent-overview.json` |

---

## 4. 完整 16 份交付文档清单（与 `README.md` 16 册总索引及协议条款逐项对齐）

依据技术协议 `2.4.1-1`～`2.4.1-12`（PDF p.13）、`2.3.3.1-4`（部署问题库）、`2.4.1-表一-2`（主数据实例文档）及安全合规、信创与压测验收要求，本项目在 `docs/delivery-v2.2.5/` 下完整独立成册 **16 份正式交付文档**（`01`～`16`，总索引见 [README.md](README.md)），并实现协议全部 12 项核心技术文件 + 2 项专项交付文档 + 4 项工程专题手册的双向闭环覆盖。

**法定介质与装订规格（协议 `2.4.1-交付形式` / `T093`）**：
- **纸质版**：**1 套**，A4 规范装订，封面及骑缝须**加盖乙方单位鲜章**；
- **电子版**：**2 套不可擦写光盘**，每套同时包含 **可编辑电子版**（兼容 Microsoft Office / WPS 的 `.docx` / `.xlsx` / `.pptx`）与 **盖章扫描版**（完整鲜章与评审签字 `.pdf`）。

### 4.1 全套 16 份正式交付文档全量对照表（`01`～`16` 逐册映射）

| 序号 | 协议条款 | 对应 PG / Jira | 正式交付文档名称 | 仓库精确文档路径（阶段 1 独立成册已就绪） | 介质格式要求 | 纸质 / 光盘份数 | 当前状态 |
|---:|---|---|---|---|---|---|---|
| 01 | `2.4.1-6`、`2.3.3.2-4`（`T086`） | `PG-094, PG-133` / `S10DC-340` | 《数据管理平台设计方案（概要/详细/数据库）》 | [01-system-architecture-and-design.md](01-system-architecture-and-design.md) | 可编辑 `.docx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 正式底稿就绪；待随 ARM64 正式包刷新 SHA 并评审签字（`PENDING`） |
| 02 | `2.4.1-8`、`2.3.1.2-1/4`、`2.3.2.7-2`（`T088`） | `PG-095, PG-046～049, PG-066, PG-107～112, PG-136` / `S10DC-341` | 《集成接口说明与外部系统联调台账》 | [02-interface-and-integration-spec.md](02-interface-and-integration-spec.md) | 可编辑 `.docx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 规范与离线契约就绪；待外部真机联调签字补齐（`PENDING`） |
| 03 | `2.4.1-9`、`2.3.3.1-2/3/5`、`2.3.2.5-3`（`T089`） | `PG-068, PG-070, PG-041～043, PG-132, PG-134～135` / `S10DC-314` | 《数据管理平台安装部署、运维、备份恢复与数据迁移手册》 | [03-deployment-ops-backup-and-migration.md](03-deployment-ops-backup-and-migration.md) | 可编辑 `.docx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 手册与脚本就绪；待阶段 3 鲲鹏实机安装与恢复演练取证（`PENDING`） |
| 04 | `2.4.1-10`、`2.4.1-12`、`2.3.3.3-2`、`四-5-1`（`T090`/`T092`） | `PG-076, PG-077, PG-097, PG-116` / `S10DC-322, S10DC-343` | 《数据管理平台用户使用手册、培训计划和培训材料》 | [04-user-and-training-manual.md](04-user-and-training-manual.md)（§1–§2 用户手册、§4 培训计划与大纲，配套 `docs/user-guide/`） | 可编辑 `.docx/.pptx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 手册与大纲就绪；待实机截图、PPT 课件与培训签到归档（`PENDING`） |
| 05 | `2.3.2.10-1/2`、`2.3.2.5-1/2`、`2.3.3.1-1`、`2.3.3.2-1/2` | `PG-038～040, PG-061～067, PG-070～072` | 《安全设计、等保/密评/商密控制项映射矩阵》 | [05-security-and-compliance-matrix.md](05-security-and-compliance-matrix.md) | 可编辑 `.docx/.xlsx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 源码逐条映射矩阵就绪；待指定机构离线/在线安全测评出证（`PENDING`） |
| 06 | `2.3.3.2-3`、`2.3.3.3-1/6/7`、`四-1-1` | `PG-073～075, PG-079～080, PG-142` | 《信创运行库适配评估与多节点集群决策方案》 | [06-xinchuang-db-and-cluster-decision.md](06-xinchuang-db-and-cluster-decision.md) | 可编辑 `.docx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 评估与 HA/方言资产就绪；待甲方书面签署 `PG-142` 决策单（`PENDING`） |
| 07 | `2.3.3.4-1/2/3`、`2.3.3.5-2` | `PG-081～083, PG-085` | 《性能压测方案、异常测试矩阵与自动化压测套件》 | [07-performance-benchmark-plan-and-scripts.md](07-performance-benchmark-plan-and-scripts.md) + [scripts/benchmark-dts-api.sh](scripts/benchmark-dts-api.sh) | 可编辑 `.docx/.xlsx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 方案与脚本就绪；待阶段 3/4 鲲鹏实机压测采集原始日志（`PENDING`） |
| 08 | `2.3.3.6-1/2`、`2.4.2-1`、`四/五/七` | `PG-064～065, 067, 070～072, 086～088, 106, 113～119, 132, 134～135, 141～144` | 《验收测试与外部履约/签收责任台账》 | [08-acceptance-test-and-external-signoff-ledger.md](08-acceptance-test-and-external-signoff-ledger.md) | 可编辑 `.docx/.xlsx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 责任台账就绪；待现场补齐资质核验、测评报告与签字件（`PENDING`） |
| 09 | `2.4.1-1`、`2.4.1-交付形式`、`2.4.2-1`（`T081`） | `PG-089, PG-106` / `S10DC-335` | 《本项目交付清单》 | [09-project-delivery-manifest.md](09-project-delivery-manifest.md)（本文档）+ [delivery-manifest.json](../../worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json) | 可编辑 `.docx/.xlsx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 正式底稿就绪；待阶段 2 刷新 ARM64 镜像 ID 与双套介质签收（`PENDING`） |
| 10 | `2.4.1-2` + `2.3.1.3-2`（`T082`/`T017`） | `PG-090, PG-140, PG-141` / `S10DC-336` | 《本项目总体实施方案》 | [10-overall-implementation-plan.md](10-overall-implementation-plan.md)（完整覆盖 11 项规划、6 大表单模板与 `T0+4/5/6/11/12/14月` 里程碑） | 可编辑 `.docx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 正式底稿就绪；待甲方评审签字并导出 Office/PDF（`PENDING`） |
| 11 | `2.4.1-3` + `2.3.1.1-1`（`T083`/`T010`） | `PG-091` / `S10DC-337` | 《数据管理制度与流程体系文件》 | [11-data-governance-policy-system.md](11-data-governance-policy-system.md)（完整 9 大管理办法、审批流与 `v2.2.5` 平台 API 映射） | 可编辑 `.docx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 正式底稿就绪；待甲方评审受控发文（`PENDING`） |
| 12 | `2.4.1-4` + `2.3.1.1-2` + `2.4.1-表一-2`（`T084`/`T011`/`T095`） | `PG-092, PG-098, PG-099, PG-100～103` / `S10DC-338, S10DC-345` | 《数据标准体系文件与主数据实例汇编（5 个完整实例）》 | [12-data-standard-system-and-mdm-instances.md](12-data-standard-system-and-mdm-instances.md)（四大指标标准、模型开发规范与 5 大主数据实例） | 可编辑 `.docx/.xlsx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 正式底稿就绪；待甲方口径终审与真机展示验收（`PENDING`） |
| 13 | `2.4.1-5`、`2.1.1-1～3`、`2.3.2.1～2.3.2.10`（`T085`） | `PG-093`（全量追溯 `PG-001～PG-144`） / `S10DC-339` | 《数据管理平台需求规格说明书（SRS）》 | [13-platform-requirements-specification.md](13-platform-requirements-specification.md) + [protocol-gap-task-matrix.csv](../../worklog/v2.2.5/sprint-113-202612-protocol-gap-delivery/features/F1-协议差距快速补齐与交付/assets/protocol-gap-task-matrix.csv) | 可编辑 `.docx/.xlsx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 正式底稿就绪；待随最终正式包完成甲方评审签字（`PENDING`） |
| 14 | `2.4.1-7` + `2.3.3.5-1/2/3`（`T087`/`T076`） | `PG-084, PG-085, PG-086` / `S10DC-330` | 《数据管理平台内部测试计划与阶段一测试报告》 | [14-internal-test-plan-and-report.md](14-internal-test-plan-and-report.md)（联动 `07` 压测脚本与 `08` 回归台账） | 可编辑 `.docx/.xlsx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 计划与实证就绪；**阶段 2–4 ARM64 实机功能/压测/异常日志待采集（`PENDING`）** |
| 15 | `2.4.1-11`、`2.3.2.10-1`、`2.3.3.3-3`（`T091`） | `PG-096, PG-060～062, PG-134` / `S10DC-342` | 《数据管理平台三员操作及系统维护手册》 | [15-three-admins-ops-and-security-manual.md](15-three-admins-ops-and-security-manual.md)（衔接 `03` 备份恢复与 `05` 合规矩阵） | 可编辑 `.docx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 正式底稿就绪；待实机截图与现场三员实操校验后定稿（`PENDING`） |
| 16 | `2.3.3.1-4`、`2.3.3.5-3`（`T060`） | `PG-069, PG-086` / `S10DC-315, S10DC-332` | 《部署与运维问题知识库（含重要 BUG 回归闭环）》 | [16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md)（汇集 16 项真实工程/构建/部署问题闭环） | 可编辑 `.docx/.xlsx` + 鲜章扫描 `.pdf` | 纸质 1 套 + 光盘 2 套 | 阶段 1 正式底稿就绪；待阶段 2–4 现场部署试运行持续追加并定稿（`PENDING`） |

> **与协议 `2.4.1-1`～`2.4.1-12` 及 `2.3.3.1-4` / `2.4.1-表一-2` 快速交叉索引**：`2.4.1-1`→`09`、`2.4.1-2`→`10`、`2.4.1-3`→`11`、`2.4.1-4`→`12`、`2.4.1-5`→`13`、`2.4.1-6`→`01`、`2.4.1-7`→`14`、`2.4.1-8`→`02`、`2.4.1-9`→`03`、`2.4.1-10`→`04`、`2.4.1-11`→`15`、`2.4.1-12`→`04` §4、`2.3.3.1-4`→`16`、`2.4.1-表一-2`→`12` §6；其余 `05`/`06`/`07`/`08` 为安全合规、信创集群决策、性能压测与验收签收专题配套文档，共同组成 16 册完整交付文档体系。

### 4.2 技术协议 `2.4.1 表一` 平台实施成果交付核验索引

| 表一序号 | 协议条款 | 实施成果要求 | 法定交付形式 | 本项目对应资产与当前状态 |
|---|---|---|---|---|
| 1 | `2.4.1-表一-1`（`PG-098`） | 主数据/元数据/参考数据/指标四类数据标准元模型 | 平台中模型化展示 | 平台标准中心、自定义元模型（5 张表）与指标中心已上线（阶段 1 就绪，阶段 4 界面演示签收 `PENDING`） |
| 2 | `2.4.1-表一-2`（`PG-099`） | 人员等不少于 3 个主数据实例文档 | 文档 | 已编制 5 个完整主数据实例（人员、组织、项目、供应商、合同），见 [12-data-standard-system-and-mdm-instances.md](12-data-standard-system-and-mdm-instances.md) §6（待评审 `PENDING`） |
| 3 | `2.4.1-表一-3`（`PG-100`～`103`） | 采购类、供应商类、财务类、项目管理类四类指标数据标准 | 平台中模型化展示 | 四类指标标准文档及 dbt 模型已就绪（见 `12` §4 与各域指标包），待甲方确认最终口径并真机展示验收（`PENDING`） |
| 4 | `2.4.1-表一-4`（`PG-104`） | 数据仓库分层设计、逻辑模型、物理模型构建 | 数据仓库各层逻辑/物理模型管理 | 7 域 166 个 ODS/STG/DWD/DWS/ADS 分层模型离线包已通过构建与零漂移测试，待正式环境导入对账验收（`PENDING`） |
| 5 | `2.4.1-表一-5`（`PG-105`） | 甲方指定的领导驾驶舱 | 平台中展示 | 30 份现行大屏 JSON（含 PJM 12 屏、采购域 3 屏、财务 5 屏、质量 7 屏、设备 2 屏、专利 1 屏）已就绪，待甲方确认指定清单与真实数据逐屏验收（`PENDING`） |

---

## 5. 交付前一致性自检命令与甲乙双方签收栏模板

### 5.1 交付物一致性自动校验命令（阶段 1 / 阶段 2 必跑）

```bash
# 1. 核验仓库内 7 业务域离线模型包、大屏 JSON 与质量规则包 SHA-256 零偏差
./bin/verify-delivery-manifest.sh

# 2. 核验正式部署编排解析出的全部镜像严格匹配根目录 imgversion.conf
grep -E '^(IMAGE_DTS_|IMAGE_DBT|IMAGE_AIRFLOW|IMAGE_ADDAX|IMAGE_POSTGRES|IMAGE_KEYCLOAK|IMAGE_TRAEFIK|IMAGE_KAFKA|IMAGE_TRINO|IMAGE_ELASTICSEARCH|IMAGE_OPENMETADATA)' imgversion.conf

# 3. 核验无状态 HA/LB 可选叠加配置语法（仅配置校验，不启动容器）
./bin/dts-ha-check.sh --config-only
```

### 5.2 项目交付物总签收单模板（阶段 4 终验使用，严禁提前预填）

```markdown
========================================================================
              DTS 数据管理平台 v2.2.5 项目交付物正式签收单
========================================================================
项目名称：DTS 数据管理平台建设与数据治理实施项目
交付版本：v2.2.5              冻结源码 Git SHA：________________________
正式交付包编号：____________________  总校验文件 SHA-256：______________

一、软件产品与安装介质核验（协议 2.4.2-1 / PG-106）
[ ] 10 个 DTS 自有镜像（含 7 应用镜像 + dts-dbt + dts-airflow-om + dts-addax）与 imgversion.conf 逐字一致
[ ] 9 个运行期基础组件镜像 + 2 个离线构建辅助镜像校验无误
[x] 独立模块 F6（dts-mdm）纳入本期正式交付（2026-12-04 用户确认，已合入 imgversion.conf）；[ ] 主数据拉取源切换到 dts-mdm（待对账后确认）
[ ] 7 个业务域离线 dbt 模型交付包（166 模型 / 30 现行大屏 / 采购 16 条质量规则）SHA-256 核验通过
[ ] 正式软件安装光盘介质 2 套（含镜像、二开源码、补丁、部署脚本、SHA-256 校验表）可读无损坏

二、16 份正式交付文档核验（协议 2.4.1-1～12、2.3.3.1-4、2.4.1-表一-2 及专项附件）
[ ] 纸质版 1 套（A4 装订完整、封面与骑缝均已加盖乙方单位鲜章）
[ ] 电子版不可擦写光盘 2 套（每套均含兼容 Office 可编辑版 + 盖章扫描 PDF 版）
[ ] 16 份文档与表一 5 类平台实施成果清单核对齐全、版本一致

三、签收意见与双方签章
交付方（乙方）项目经理签字：________________    日期：____年__月__日
交付方单位盖章：

接收方（甲方）项目负责人签字：______________    日期：____年__月__日
接收方单位盖章：
========================================================================
```
