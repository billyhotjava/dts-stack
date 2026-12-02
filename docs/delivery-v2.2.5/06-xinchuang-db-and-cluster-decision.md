# DTS 数据管理平台 v2.2.5 信创数据库兼容矩阵、BI 标准规范与多节点集群决策方案

- **对应协议事项**：`2.3.3.2-3`（`PG-073` 平台运行库指定信创版本适配 ★高风险、`PG-074` 多类外部数据库接入与分析、`GAP-24`）、`2.3.3.3-1`（`PG-075` / `GAP-25` BI 技术标准与规范遵循 △）、`2.3.3.3-6` / `2.3.3.3-7`（`PG-079/080` / `GAP-26/27` 多节点集群高可用与负载均衡 △）、`PG-142`（范围变更书面确认单）
- **源码与基线版本**：`v2.2.5 @ b226dfb35`（仓库分支 `v2.2.5`）
- **编制与刷新日期**：2026-12-03

> **四阶段诚实交付边界声明**
> - **阶段 1（源码、方言适配代码、量化扫描与 HA 配置校验）**：截至 `v2.2.5 @ b226dfb35`，平台已完成 7 类数据库（PG/DM8/KingbaseES/openGauss/Oracle/MySQL/SQL Server）连接器注册、增量水位方言、Addax 多驱动自动挂载与 BI 分页方言代码适配；已完成全仓 623 份 Liquibase 与 2,788 个 Java 文件的 PG 特性量化扫描；已完成 `docker-compose.ha.yml` 与 `./bin/dts-ha-check.sh --config-only` 阶段 1 配置合规验证（5/5 无状态服务 PASS）。
> - **阶段 2–4（商业驱动提供、实库验收、多节点实机故障切换与甲方书面决策）**：**未执行 / PENDING**。商业 JDBC 驱动 JAR（达梦/Oracle/人大金仓/openGauss 等）由甲方或授权渠道提供并按实库版本联调；多节点实机部署（`--live`）与运行库最终选型均须由甲方在 §5 书面确认后实施，本文绝不将阶段 1 配置/单测等同于真机实库或集群故障演练通过。

---

## 1. `PG-073` 平台自身运行库信创版本适配量化评估（`2.3.3.2-3` / `GAP-24`，★ 高风险决策项）

### 1.1 现状与全仓源码量化扫描证据（`v2.2.5 @ b226dfb35` 实查）

当前平台自身运行库基线为 **PostgreSQL 17.6**（`IMAGE_POSTGRES=postgres:17.6`）。对全部 5 个核心后端服务及可选 F6 `dts-mdm` 模块共 **623 份 Liquibase 变更脚本**与 **2,788 个 Java 源文件**执行 SQL 专属特性静态扫描（Java 侧按“含该特性的源文件数”精确统计，排除 Lambda `->` 与方法引用 `::` 干扰），PostgreSQL 方言依赖分布如下：

| 服务模块 | Liquibase 脚本数 | LB 含 `JSONB` | LB 含 `::` 强转 | LB 含 `UUID` | LB 含 `TIMESTAMPTZ` | LB 含 `ON CONFLICT` | LB 含 `pg_*` 函数/目录 | Java 源文件数 | Java 含 SQL `JSONB/->>` 文件数 | Java 含 SQL `::类型` 文件数 | Java 含 `ON CONFLICT` 文件数 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| `dts-platform` | 336 | 72 | 45 | 111 | 52 | 6 | 20 | 1,860 | 87 | 92 | 73 |
| `dts-ingestion` | 50 | 14 | 4 | 8 | 10 | 1 | 6 | 265 | 22 | 16 | 13 |
| `dts-analytics` | 59 | 0 | 1 | 7 | 22 | 0 | 1 | 313 | 1 | 1 | 2 |
| `dts-dataservice` | 4 | 1 | 0 | 2 | 2 | 0 | 0 | 50 | 1 | 1 | 3 |
| `dts-admin` | 172 | 28 | 27 | 3 | 4 | 26 | 16 | 269 | 10 | 1 | 0 |
| `dts-mdm`（可选 F6） | 2 | 1 | 1 | 0 | 1 | 0 | 1 | 31 | 3 | 0 | 2 |
| **全仓合计** | **623** | **116** | **78** | **131** | **91** | **33** | **44** | **2,788** | **124** | **111** | **93** |

此外，平台业务数仓、运维备份及上游第三方组件对 PostgreSQL 存在如下底座依赖：
- **数仓 dbt 宏与 BI SQL**：`FILTER (WHERE ...)`、`ARRAY_AGG`、`DATE_TRUNC`、`MAKE_DATE`、`TO_CHAR`、正则匹配运算符 `~`、PL/pgSQL 辅助函数 `public.dts_try_to_date(text)`、`pg_advisory_xact_lock`、`xid8`（可选 `dts-mdm` 增量变更序）。
- **物理增量备份脚本**：`bin/dts-backup` 使用 PostgreSQL 17 原生 `pg_dump`、`pg_basebackup --incremental`、`summarize_wal`、`pg_verifybackup`、`pg_combinebackup`（注：应用内轻量引擎 `JdbcBackupSnapshotExecutor` 已实现纯 Java JDBC 逻辑快照 `.json.gz`，对 PG 兼容系更易迁移）。
- **上游第三方组件**：`Keycloak 26.3.4`、`Airflow 2.9.3`、`OpenMetadata 1.11.5` 均内置使用 PostgreSQL 方言。

### 1.2 四类主流信创数据库作为“平台自身运行库”兼容性评估矩阵

| 候选信创数据库 | 兼容模式 | Liquibase (623 份) 与原生 SQL 兼容度 | 第三方组件（Keycloak/Airflow/OM）兼容度 | 备份脚本适配度 | 预估改造成本与风险等级 | 工程推荐结论 |
|---|---|---|---|---|---|---|
| **人大金仓 KingbaseES V8R6 / V9** | **PG 兼容模式** | **高（85%～92%）**：原生支持 `JSONB`、`::`、`UUID`、`ON CONFLICT`、`FILTER (WHERE)` 及大部分 `pg_catalog` 视图 | **高**：可直接使用 PG 协议驱动或金仓 PG 兼容驱动 | 中（物理备份改用 `sys_dump` / `sys_rman` 替代 PG 17 `summarize_wal`） | **中低风险**（预计 2～4 人周专项适配+全量回归） | **首选推荐（若甲方须替换平台自身运行库）** |
| **GaussDB / openGauss（商业信创版）** | **PG 兼容模式** | **中高（75%～85%）**：支持大部分 PG 语法，但 `JSONB` 部分操作、PG 14+ 特性（含 `xid8`）与 `pg_catalog` 存在差异 | **中**：Keycloak/Airflow 需验证 JDBC 驱动与 DDL 兼容 | 中（物理备份切换 `gs_dump` / `gs_probackup`） | **中风险**（预计 4～6 人周专项适配+逐项实测） | **次选推荐** |
| **OceanBase（商业版 PG 模式）** | 商业版 PG 模式（社区版无 PG 模式） | **中（65%～75%）**：存在分布式主键/外键约束、`pg_advisory_lock` 与部分 PG 17 特性限制 | **中低**：需逐个验证 Keycloak/OpenMetadata/Airflow 兼容性 | 较高（需重构物理备份脚本对接 OB 备份接口） | **中高风险**（预计 6～10 人周 + 商业授权采购） | **谨慎评估** |
| **达梦 DM8（作平台自身运行库）** | Oracle 兼容模式为主（**非 PG 系**） | **极低（<25%）**：不支持 PG `JSONB`、`::`、`ON CONFLICT`、`FILTER (WHERE)`、`pg_advisory_lock`、PL/pgSQL 及 623 份 PG 方言脚本 | **极低**：Keycloak / Airflow / OpenMetadata 均不原生支持 DM8 | 极高（备份恢复与 dbt 适配器需重写） | **极高风险（需重做持久层与全部脚本，≥ 3～6 人月）** | **强烈不建议作运行库；须走 `PG-142` 书面锁定边界（注意：DM8 作外部数据源采集与分析已在 §2 完成代码适配）** |

### 1.3 运行库选型立即执行建议
1. **书面锁定唯一版本**：提请甲方在现场部署前以书面形式明确 `PG-073` 对应的唯一信创运行库厂商及通过国家安全测评的精确版本号。
2. **明确双轨路径**：若锁定为 **KingbaseES / openGauss（PG 兼容系）**，立即拉起专项分支执行 623 份 Liquibase 实库迁移、dbt 编译与物理备份切换；若采用 **PostgreSQL 17.6 运行库 + 信创/主流外部数据源全链路采集分析（`PG-074`）**，通过 §5 签署 `PG-142` 书面范围确认单。

---

## 2. `PG-074` 七类主流及信创数据库全链路兼容矩阵（`2.3.3.2-3` / `GAP-24`）

截至 `v2.2.5 @ b226dfb35`，平台已在 **连接器注册中心（`ConnectorRegistryService`）**、**增量水位 SQL 生成器（`IncrementalWatermarkSql`）**、**Airflow + Addax 多驱动自动挂载（`AirflowDagService`）** 及 **BI 方言分页引擎（`dts-analytics` `SqlDialectHelper` + `AnalysisSqlCompiler` + `SemanticQueryService`）** 与 **元数据/连接工厂（`AddaxJdbcConfigNormalizer`、`JdbcMetadataService`、`DbtTargetConnectionFactory`）** 完成 7 类数据库的端到端代码级方言支持：

| 数据库类型 | `ConnectorRegistryService` 键 / 默认端口 / 驱动类 | `IncrementalWatermarkSql` 增量水位字面量方言 | `AirflowDagService` Addax 插件路由与驱动挂载 | `dts-analytics` `SqlDialectHelper` 分页方言 | JDBC 驱动供应方式 | 现场实库闭环状态（阶段 4） |
|---|---|---|---|---|---|---|
| **PostgreSQL**（14–17.6） | `postgresql` / `5432` / `org.postgresql.Driver`（方言 `postgresql`） | `TIMESTAMP '...'` / `TIMESTAMPTZ '...'`（精度 6 位微秒）；`DATE '...'` | `postgresqlreader` / `postgresqlwriter`；自动挂载至 `rdbms*` 与 `postgresql*/libs` | `LIMIT_OFFSET`（`LIMIT N [OFFSET M]`） | **随官方镜像内置** | **已作平台自身基线运行库常态验证** |
| **达梦 DM8** | `dm` / `5236` / `dm.jdbc.driver.DmDriver`（方言 `dm`） | `TO_TIMESTAMP('...','YYYY-MM-DD HH24:MI:SS.FF9')` / `TO_TIMESTAMP_TZ`（精度 9 位纳秒）；`DATE '...'` | 走 `rdbmsreader` / `rdbmswriter`；`AirflowDagService` 自动只读挂载 `TASK_DRIVER_JARS` 至 `/opt/addax/plugin/{reader,writer}/rdbms*/lib(s)` | `LIMIT_OFFSET`（DM8 原生兼容 `LIMIT N OFFSET M`） | **商业授权 JAR（待甲方/厂商提供 `DmJdbcDriver18.jar` 放入 `services/jdbc/`）** | **阶段 1 代码就绪；商业 JAR 供应与实库验收 PENDING** |
| **人大金仓 KingbaseES**（V8R6/V9） | `kingbase` / `54321` / `com.kingbase8.Driver`（方言 `postgresql`） | `TIMESTAMP '...'` / `TIMESTAMPTZ '...'`（PG 兼容模式精度 6 位）；`DATE '...'` | 走 `rdbmsreader` / `rdbmswriter`（或 PG 兼容插件）；自动只读挂载金仓驱动 JAR | `LIMIT_OFFSET`（PG 兼容模式原生支持） | **商业授权 JAR（待甲方/厂商提供 `kingbase8-*.jar` 放入 `services/jdbc/`）** | **阶段 1 代码就绪；商业 JAR 供应与实库验收 PENDING** |
| **openGauss / GaussDB** | `opengauss` / `5432` / `org.opengauss.Driver`（方言 `postgresql`） | `TIMESTAMP '...'` / `TIMESTAMPTZ '...'`（PG 兼容模式精度 6 位）；`DATE '...'` | 走 `rdbmsreader` / `rdbmswriter`；自动只读挂载 openGauss 驱动 JAR | `LIMIT_OFFSET`（PG 兼容模式原生支持） | **开源/商业 JAR（按甲方通过测评版本放入 `services/jdbc/`）** | **阶段 1 代码就绪；目标版本 JAR 与实库验收 PENDING** |
| **Oracle**（11g/12c/19c） | `oracle` / `1521` / `oracle.jdbc.OracleDriver`（方言 `oracle`） | `TO_TIMESTAMP('...','YYYY-MM-DD HH24:MI:SS.FF9')` / `TO_TIMESTAMP_TZ`（精度 9 位纳秒）；`DATE '...'` | 按 URL/类型自动推断 `oraclereader` / `oraclewriter` 并挂载驱动至 `/opt/addax/plugin/{reader,writer}/oracle*/libs` 与 `rdbms*` | `ORACLE`：**`FETCH FIRST N ROWS ONLY`**（带偏移时 **`OFFSET M ROWS FETCH NEXT N ROWS ONLY`**） | **商业授权 JAR（待甲方提供 `ojdbc8/11.jar` 放入 `services/jdbc/`）** | **阶段 1 代码就绪；商业 JAR 供应与实库验收 PENDING** |
| **MySQL**（5.7/8.0） | `mysql` / `3306` / `com.mysql.cj.jdbc.Driver`（方言 `mysql`） | `CAST('...' AS DATETIME(6))` / `CAST('...' AS DATE)`（明确拒绝模糊 `timestamptz` 防会话时区漂移） | 按 URL/类型自动推断 `mysqlreader` / `mysqlwriter` 并挂载驱动至 `mysql*/libs` 与 `rdbms*` | `LIMIT_OFFSET`（`LIMIT N [OFFSET M]`） | **随镜像/连接器内置**（支持外部覆写） | **阶段 1 代码就绪；待甲方实库闭环取证 PENDING** |
| **SQL Server**（2016/2019） | `sqlserver` / `1433` / `com.microsoft.sqlserver.jdbc.SQLServerDriver`（方言 `sqlserver`） | `CAST('...' AS datetime2(7))` / `datetimeoffset(7)`（精度 7 位）与 `CAST('...' AS DATE)` | 按 URL/类型自动推断 `sqlserverreader` / `sqlserverwriter` 并挂载驱动至 `sqlserver*/libs` 与 `rdbms*` | `SQLSERVER`：无 `ORDER BY` 且无偏移用 **`SELECT TOP (N) * FROM (...) _dts_lim`**；带 `ORDER BY` 或偏移用 **`[ORDER BY (SELECT NULL)] OFFSET M ROWS FETCH NEXT N ROWS ONLY`** | **内置或按版本受控放入 `services/jdbc/`** | **阶段 1 代码就绪；待甲方实库闭环取证 PENDING** |

> **现场逐库实测闭环要求（阶段 4 PENDING）**：对甲方提供的每类真实测试数据库，均须按统一四步完成取证并签字归档：① 驱动注册与连通性测试 → ② 元数据表/列结构自动发现 → ③ Addax 全量 + 水位增量采集入受管 ODS（对账行数与时间精度）→ ④ 关联建模与 BI 自助查询/分页对账。

---

## 3. `GAP-25`（`2.3.3.3-1` / `PG-075`）BI 技术标准与规范遵循对照表（△）

为明确协议 `2.3.3.3-1`（“遵循业界公认的 BI 技术标准和规范”）的客观验收口径，下表列出平台 BI、开放数据服务、身份安全与前端可视化严格遵循的 8 大类国际/国家标准及对应的代码级实现与验证证明方式，提请甲方在 §5 书面确认（不自行臆造协议外标准）：

| 序号 | 技术标准域 | 遵循标准名称与版本 | `v2.2.5 @ b226dfb35` 平台实现载体 | 验证与证明方式 | 当前状态 |
|---|---|---|---|---|---|
| 1 | **标准查询语言** | **ISO/IEC 9075（SQL-92 / SQL:2016）** | 自助即席 SQL 工作台（`SqlWorkbenchService`）、BI 卡片与大屏 SQL 引擎（`SqlDialectHelper`、`AnalysisSqlCompiler`、`SemanticQueryService`）、数仓 dbt 1.10.0 分层模型 | 标准窗口函数/CTE/分组聚合查询、多库标准分页（`FETCH FIRST`/`OFFSET FETCH`/`LIMIT`）单元测试与实库查询结果对账 | 阶段 1 代码与单测完备；阶段 4 待甲方确认标准口径 |
| 2 | **开放接口与数据交换** | **OpenAPI 3.0 / RESTful HTTP / RFC 8259 (JSON) / W3C XML 1.0** | `dts-dataservice`（`OpenDataResource`、`OpenMetadataResource`、`OpenDictResource`、`OpenMdmResource`、`OpenApiFormat`、`SimpleXml`）与平台全量 REST 资源 | 统一固定错误码（`OpenApiError` 12 项）、内容协商（`?format=` 优先于 `Accept`）、UTF-8 编码与 XML 良构转义契约测试（`SimpleCsvXmlTest`） | 阶段 1 契约单测通过；阶段 4 待第三方联调验证 |
| 3 | **身份认证与联邦单点登录** | **OAuth 2.0 (RFC 6749) / OIDC 1.0 / JWT (RFC 7519) / SAML 2.0 / PKCS#7 (CMS)** | `dts-keycloak`（Keycloak 26.3.4，`S10` Realm `realm-dts.json`）、`dts-session-core`、PKI/USBKey 验签网关（`PkiChallengeService`、`PkiVerificationService`） | 标准 OIDC `.well-known/openid-configuration` 发现文档、Token Claim 校验（`dept_code`/`roles`/`personnel_level`）、统一登出及真机 PKI 验签验证 | 阶段 1 实现完备；阶段 4 待多系统 SSO 与真机 USBKey 联调 |
| 4 | **逗号分隔文本交换** | **RFC 4180（CSV 格式规范）** | `dts-dataservice` `SimpleCsv.java`、`dts-analytics` `QueryExportService`、`dts-platform` 数据填报/数据标准 CSV 导入导出 | 含逗号/换行/双引号字段严格双引号包裹与 `""` 转义、UTF-8 中文表头、空值保列位验证（`SimpleCsvXmlTest`） | 阶段 1 单测通过；阶段 4 待终端 Excel 打开验证 |
| 5 | **办公文档与版式报表输出** | **ISO/IEC 29500（OOXML `.xlsx` / `.docx`） / ISO 32000-1（PDF 1.7）** | `dts-analytics` `ReportWordRenderer`（Apache POI-OOXML `.docx`）、`ReportPdfRenderer`（Apache PDFBox + CJK TrueType 中文字体嵌入 PDF 1.7）、`QueryExportService`（`.xlsx`） | 自建卡片、报表工厂与大屏导出真实 `.xlsx`/`.docx`/`.pdf`，在 WPS/Microsoft Office 及国产 PDF 阅读器中无乱码打开且分页/表格/密级水印完整 | 阶段 1 单测通过；阶段 4 待甲方终端 Office 实测 |
| 6 | **可视化图表与地理空间数据** | **ECharts 5 可视化规范 / GeoJSON（RFC 7946）** | `dts-platform-webapp` 大屏与图表渲染器（饼/柱/折线/雷达/散点/地理地图、6 类交互逻辑）+ `public/assets/geojson/` 内置 **36 套离线标准 GeoJSON 地图（3.4 MB）** | 断网离线环境下加载中国、世界及全国省级 RFC 7946 GeoJSON 边界渲染与交互钻取，验证零外网请求 | 阶段 1 资产与测试完备；阶段 4 待离线环境实测 |
| 7 | **前端 Web 与信创终端浏览兼容** | **W3C HTML5 / CSS3 / ECMAScript ES2019 / Chrome 95+ 兼容基线** | `dts-platform-webapp` 与 `dts-admin-webapp` Vite legacy 构建、禁用无 polyfill 现代语法与原生 CSS 嵌套、`ScaleAdapter`（`fit`/`fill`/`stretch`）多终端自适应 | 在信创桌面（银河麒麟/统信 UOS）及 Windows 下用 360 极速（78+）与奇安信可信浏览器全链路回归 | 阶段 1 构建红线受控；阶段 4 待终端实测 |
| 8 | **涉密安全与合规规范** | **`BMB17.1-2024` / `BMB17.2-2024`（涉密信息系统分级保护）与商密/等保接口衔接** | 三员分立（`dts-admin`）、Keycloak 强口令与防爆破校验（`KeycloakAdminRestClient`）、`DatasetRowColumnPolicyEvaluator` 6 通道统一行列脱敏、六要素不可抵赖集中审计（`audit_entry`）、SM2/RSA 双模 PKI 接口 | [05-security-and-compliance-matrix.md](05-security-and-compliance-matrix.md) 逐条源码映射自检 + 甲方指定机构离线/在线测评与密评报告 | 阶段 1 矩阵与代码收口；阶段 4 待指定机构测评出证 |

---

## 4. `GAP-26 / GAP-27`（`2.3.3.3-6/-7` / `PG-079/080`）集群部署与负载均衡方案（△ 非实质性条款）

协议原文将多节点集群高可用（`2.3.3.3-6`）与负载均衡（`2.3.3.3-7`）标注为 **`△` 非实质性要求**。针对甲方现场可能存在的“单机资源”与“多节点高可用”两种实际条件，`v2.2.5 @ b226dfb35` 在保持默认单节点稳定基线的同时，正式交付了可一键叠加的无状态 HA + Traefik 负载均衡编排层及自动化合规校验工具。

### 4.1 已交付的无状态多副本 HA 与 Traefik 负载均衡叠加层（`docker-compose.ha.yml`）

仓库根目录新增正式叠加配置文件 [docker-compose.ha.yml](../../docker-compose.ha.yml)，**严守镜像纪律（绝不覆写 `image:`，100% 继承 `docker-compose-app.yml` 与根目录 `imgversion.conf`）**，对全部 **5 个无状态面向请求的核心服务**启用 `replicas: ${DTS_HA_REPLICAS:-2}`（默认 ≥ 2 副本）、防御性清除固定 `container_name: !reset null` 避免扩容冲突，并为每个服务注入 Traefik v3.5.2 主动健康检查与故障自动摘除策略：

| HA 扩容服务 | 对应 Traefik Service | 副本配置 | Traefik 主动健康检查端点 | 探活周期 / 超时 | 负载均衡与会话策略 |
|---|---|---|---|---|---|
| `dts-platform` | `dts-platform` | `replicas: ${DTS_HA_REPLICAS:-2}` | `/management/health` | `10s` / `3s` | 无状态 JWT + `platform-forward-auth` 轮询分发（`passhostheader=true`） |
| `dts-dataservice` | `dts-dataservice` | `replicas: ${DTS_HA_REPLICAS:-2}` | `/management/health` | `10s` / `3s` | 无状态 Bearer Token 轮询分发（多机高并发场景建议叠加外置 Redis 共享限流桶） |
| `dts-analytics` | `dts-analytics-api` | `replicas: ${DTS_HA_REPLICAS:-2}` | `/api/health` | `10s` / `3s` | 无状态 JWT 轮询分发（如需临时会话亲和可按配置注释开启 Traefik `sticky.cookie`） |
| `dts-platform-webapp` | `dts-platform-ui` | `replicas: ${DTS_HA_REPLICAS:-2}` | `/index.html`（含容器内置 `wget` 探活） | `10s` / `3s` | 静态前端资产多副本无状态轮询 |
| `dts-admin-webapp` | `dts-admin-ui` | `replicas: ${DTS_HA_REPLICAS:-2}` | `/index.html`（含容器内置 `wget` 探活） | `10s` / `3s` | 三员管理端静态资产多副本无状态轮询 |

> **刻意保持单实例的服务边界**：`dts-admin`（发布固定主机端口 `38012` 与 MDM 网关回调）、`dts-ingestion`（后台定时/微批调度无对外 Traefik 路由）及有状态基础设施（`dts-pg`、`dts-keycloak`、`dts-elasticsearch`、`dts-kafka`、`dts-airflow-*`、`dts-openmetadata`、`dts-proxy`）在无状态叠加层中保持单实例，避免多实例抢占调度任务或端口冲突。

### 4.2 自动化 HA 合规校验工具（`bin/dts-ha-check.sh`）与当前验证状态

| 校验模式 | 执行命令 | 检查内容 | `v2.2.5 @ b226dfb35` 真实状态 |
|---|---|---|---|
| **阶段 1 配置合规校验（`--config-only`）** | `./bin/dts-ha-check.sh --config-only` | 合并校验 `docker-compose-app.yml` + `docker-compose.ha.yml` + 正式 `imgversion.conf`；验证 5 个无状态服务 `replicas >= 2`、无固定 `container_name`/宿主机端口冲突、Traefik 主动健康检查路径齐备 | **PASS（阶段 1 已实测通过：5/5 无状态服务全部 PASS）** |
| **阶段 3/4 运行态活体与故障切换核验（`--live`）** | `./bin/dts-ha-check.sh --live --traefik-url http://127.0.0.1:8080 --min-replicas 2` | 检查运行中容器健康副本数、调用 Traefik API (`/api/http/services`) 验证多实例健康上游注册及单副本摘除/恢复能力 | **PENDING（未执行；待现场具备多节点/扩容硬件并经甲方书面确认后部署实测）** |

### 4.3 现场落地双决策路径

#### 路径 A：现场为单机资源（推荐通过 `PG-142` 书面确认）
- 按标准 `docker-compose-app.yml` 单节点全栈交付，或按需启用 `docker-compose.ha.yml` 单机多副本防进程级故障；
- 依托 **PG 17 定时全量 + 增量备份（`bin/dts-backup` + `app-data.tar.gz` + `--restore` 隔离恢复）+ `JdbcBackupSnapshotExecutor` + 一键回滚（`bin/dts-upgrade-rollback`）+ 运维告警中心**保障业务连续性，并将单机交付边界写入 §5 `PG-142` 确认单。

#### 路径 B：现场提供 ≥ 3 台服务器并明确要求跨主机全栈高可用（须另立多机部署实施包）

```mermaid
flowchart LR
    VIP["Keepalived VIP / 硬件负载均衡 (L4/L7)"]
    LB1["Traefik/Nginx 节点1"]
    LB2["Traefik/Nginx 节点2"]
    App1["无状态应用实例组1 (platform/analytics/dataservice/webapps)"]
    App2["无状态应用实例组2 (platform/analytics/dataservice/webapps)"]
    Redis["Redis Sentinel (外置会话/共享限流令牌桶/分布式锁)"]
    PGM["PostgreSQL 主库 (Patroni + etcd)"]
    PGS["PostgreSQL 同步备库 (自动故障切换)"]
    NFS["共享持久化存储 (上传文件/备份/dbt工程/驱动/DAG)"]

    VIP --> LB1
    VIP --> LB2
    LB1 --> App1
    LB1 --> App2
    LB2 --> App1
    LB2 --> App2
    App1 --> Redis
    App2 --> Redis
    App1 --> PGM
    App2 --> PGM
    PGM --> PGS
    App1 --> NFS
    App2 --> NFS
```

**路径 B 跨主机集群必须补齐的工程前置条件**：
1. **共享存储挂载**：将 `./services/dts-platform/upload`、`./services/dts-dbt`、`services/dts-platform/drivers`、`services/dts-airflow/dags` 与备份目录挂载至 NFS/GlusterFS 共享存储；
2. **外置共享状态与分布式锁**：引入 Redis Sentinel 统一托管 `dts-dataservice` `AppRateLimiter` 令牌桶及跨实例共享缓存，并为定时调度器（`SecurityBackupScheduler`、`OpsRunSyncScheduler`、`RealtimeIngestionRunner`）启用分布式互斥锁后再考虑后台服务多活；
3. **数据库与接入层高可用**：PostgreSQL 升级为 Patroni + etcd 流复制主备集群（Liquibase 启动已支持 PG 咨询锁协调），Traefik 前端叠加 Keepalived VIP 或硬件负载均衡；
4. **实机故障切换取证**：在 ≥ 2 台物理/虚拟节点运行 `./bin/dts-ha-check.sh --live`，实测模拟单节点/单实例宕机自动摘除、零人工介入恢复及高并发压测稳定性并归档原始日志。

---

## 5. 专项技术口径书面决策确认单（关联 `PG-142`）

| 决策项 | 对应 PG / GAP | 待甲方书面勾选的最终决策结论 | 甲方签字 / 日期 |
|---|---|---|---|
| 1. 平台自身运行库选型 | `PG-073` / `GAP-24` | [ ] 维持 PG 17.6 运行库并签署 `PG-142`　[ ] 指定 KingbaseES（版本：______）　[ ] 指定 openGauss/GaussDB（版本：______）　[ ] 其他（须另行评估变更） | ____________ |
| 2. 外部数据库实测与驱动供给 | `PG-074` / `GAP-24` | 确认提供实测库及授权 JDBC JAR：[ ] DM8　[ ] KingbaseES　[ ] openGauss　[ ] Oracle　[ ] MySQL　[ ] SQL Server（驱动提供方：______） | ____________ |
| 3. BI 技术标准与规范口径 | `PG-075` / `GAP-25` | [ ] 认可本文 §3 所列 8 大类行业标准与验证方式　[ ] 补充其他指定标准：______ | ____________ |
| 4. 单节点 vs 多节点集群方案 | `PG-079/080` / `GAP-26/27` | [ ] 现场单机资源，按路径 A 单节点（或单机无状态 HA）交付并签署 `PG-142`　[ ] 现场具备 ≥3 台多机硬件，启动路径 B 全栈集群实施与 `--live` 实测 | ____________ |
