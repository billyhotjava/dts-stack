# DTS 数据管理平台 v2.2.5 信创运行库适配评估与多节点集群决策方案

- **对应协议事项**：`PG-073`（平台运行库指定信创版本适配 ★高风险）、`PG-074`（达梦/Oracle/MySQL/SQL Server 四类外部数据库接入分析）、`PG-075`（BI 行业技术标准与证明方式 △）、`PG-079`（多节点集群高可用与容错 △）、`PG-080`（多节点负载均衡与高并发稳定性 △）、`PG-142`（范围变更书面确认单）
- **交付状态**：**代码量化扫描评估、四库接入清单、BI 标准口径、集群架构设计及 `PG-142` 决策单模板已交付；最终技术选型与合同边界须由甲方书面确认。**

---

## 1. `PG-073` 平台自身运行库信创版本适配量化评估（★ 高风险决策项）

### 1.1 现状与源码量化扫描证据（2026-12-02 全仓实查）

当前平台自身运行库为 **PostgreSQL 17.6**（`IMAGE_POSTGRES=postgres:17.6`）。对 5 个后端服务全部 **610 份 Liquibase 变更脚本**与 **2,702 个 Java 源文件**进行静态扫描，PostgreSQL 专属特性实际分布如下：

| 服务模块 | Liquibase 脚本数 | `JSONB` 脚本数 | `::` 类型强转 | `UUID` 类型 | `TIMESTAMPTZ` | `ON CONFLICT` | `PG_*` 系统函数/目录 | Java 原生 `JSONB/->` | Java `::` 强转 | Java `ON CONFLICT` |
|---|---|---|---|---|---|---|---|---|---|---|
| `dts-platform` | 327 | 71 | 44 | 107 | 50 | 5 | 20 | 754 | 497 | 41 |
| `dts-ingestion` | 50 | 14 | 4 | 8 | 10 | 1 | 6 | 117 | 72 | 10 |
| `dts-analytics` | 57 | 0 | 1 | 7 | 21 | 0 | 1 | 102 | 76 | 0 |
| `dts-dataservice` | 4 | 1 | 0 | 2 | 2 | 0 | 0 | 16 | 10 | 2 |
| `dts-admin` | 172 | 26 | 25 | 3 | 3 | 26 | 14 | 86 | 63 | 0 |
| **全仓合计** | **610** | **112** | **74** | **127** | **86** | **32** | **41** | **1,075** | **718** | **53** |

此外，平台业务数仓与运维脚本强依赖以下 PostgreSQL 特性：
- **数仓 dbt 宏与 BI SQL**：`FILTER (WHERE ...)`、`ARRAY_AGG`、`DATE_TRUNC`、`MAKE_DATE`、`TO_CHAR`、正则匹配运算符 `~`、PL/pgSQL 辅助函数 `public.dts_try_to_date(text)`、`pg_advisory_xact_lock`。
- **备份恢复脚本**：`bin/dts-backup` 使用 PostgreSQL 17 原生 `pg_dump`、`pg_basebackup --incremental`、`summarize_wal`、`pg_verifybackup`、`pg_combinebackup`。
- **上游第三方组件**：`Keycloak 26.3.4`、`Airflow 2.9.3`、`OpenMetadata 1.11.5` 均内置使用 PostgreSQL 方言。

### 1.2 四类主流信创数据库作为“平台自身运行库”兼容性评估矩阵

| 候选信创数据库 | 兼容模式 | Liquibase (610 份) 与原生 SQL 兼容度 | 第三方组件（Keycloak/Airflow/OM）兼容度 | 备份脚本适配度 | 预估改造成本与风险等级 | 工程推荐结论 |
|---|---|---|---|---|---|---|
| **人大金仓 KingbaseES V8R6 / V9** | **PG 兼容模式** | **高（85%～92%）**：原生支持 `JSONB`、`::`、`UUID`、`ON CONFLICT`、`FILTER (WHERE)`、大部分 `pg_catalog` 视图 | **高**：可直接使用 PG 协议驱动或金仓 PG 兼容驱动 | 中（需改用 `sys_dump` / `sys_rman` 替代 PG 17 `summarize_wal` 增量） | **中低风险**（预计 2～4 人周专项分支适配+全量回归） | **首选推荐（若甲方须替换运行库）** |
| **GaussDB / openGauss（商业信创版）** | **PG 兼容模式** | **中高（75%～85%）**：支持大部分 PG 9.2/12 语法，但 `JSONB` 部分操作、PG 14+ 语法与 `pg_catalog` 存在差异 | **中**：Keycloak/Airflow 需验证 JDBC 驱动与部分 DDL 兼容 | 中（需切换 `gs_dump` / `gs_probackup`） | **中风险**（预计 4～6 人周专项适配+逐项实测） | **次选推荐** |
| **OceanBase（商业版 PG 模式）** | 商业版 PG 模式（社区版无 PG 模式） | **中（65%～75%）**：存在分布式主键/外键约束、`pg_advisory_lock` 与部分 PG 17 特性限制 | **中低**：需逐个验证 Keycloak/OpenMetadata/Airflow 兼容性 | 较高（需重构物理备份脚本对接 OB 备份接口） | **中高风险**（预计 6～10 人周 + 商业授权采购） | **谨慎评估** |
| **达梦 DM8（作为平台自身运行库）** | Oracle 兼容模式为主（**非 PG 系**） | **极低（<25%）**：不支持 PG `JSONB`、`::`、`ON CONFLICT`、`FILTER (WHERE)`、`pg_advisory_lock`、PL/pgSQL 语法及 610 份 PG 方言脚本 | **极低**：Keycloak / Airflow / OpenMetadata 均不原生支持 DM8 | 极高（备份恢复与 dbt 适配器需重写） | **极高风险（需重做数据访问层与全部脚本，≥ 3～6 人月）** | **强烈不建议作运行库；须立即走 `PG-142` 书面锁定边界（注意：DM8 作外部数据源采集分析已支持，见 §2）** |

### 1.3 立即执行动作建议
1. **书面确认目标产品**：请甲方在进入现场交付前以书面形式锁定 `PG-073` 对应的**唯一指定信创数据库厂商及通过测评版本号**。
2. **分支策略**：若锁定为 **KingbaseES / openGauss（PG 兼容系）**，立即拉起专项适配分支执行 610 份 Liquibase 迁移测试、dbt 模型编译测试与备份工具切换；若要求保持 **PostgreSQL 17.6 运行库 + 信创数据源采集分析（`PG-074`）**，通过 `PG-142` 签署书面范围确认单。

---

## 2. `PG-074` 四类外部数据库接入与分析实测清单

平台采集与分析引擎已内置四类主流数据库方言与连接器路由（核验自 `JdbcConnectionTestService.java:208-212`、`DatabaseResource.java:804-806`、`AddaxJobServiceTest.java`）：

| 数据库类型 | JDBC URL 与驱动类 | 驱动交付方式 | 现场逐库实测必验闭环（待甲方提供测试库） | 当前状态 |
|---|---|---|---|---|
| **达梦 DM8** | `jdbc:dm://...` / `dm.jdbc.driver.DmDriver` | 将甲方授权 `DmJdbcDriver18.jar` 放入 `services/jdbc/`（容器 `/opt/dts/jdbc`） | ① 连接测试 → ② 元数据表结构读取 → ③ Addax 采集入 ODS → ④ 关联建模与 BI 看板查询对账 | **连接器就绪，待实库取证** |
| **Oracle（11g/19c）** | `jdbc:oracle:thin:...` / `oracle.jdbc.OracleDriver` | 同上（受控放入 `services/jdbc/`） | ① 连接测试 → ② 表结构读取 → ③ 全量/增量入 ODS → ④ 关联建模与 BI 查询对账 | **连接器就绪，待实库取证** |
| **MySQL（5.7/8.0）** | `jdbc:mysql://...` / `com.mysql.cj.jdbc.Driver` | 随镜像/连接器内置 | ① 连接测试 → ② 表结构读取 → ③ 全量/增量入 ODS → ④ 关联建模与 BI 查询对账 | **连接器就绪，待实库取证** |
| **SQL Server（2016/2019）** | `jdbc:sqlserver://...` / `com.microsoft.sqlserver.jdbc.SQLServerDriver` | 随镜像/连接器内置或放 `services/jdbc/` | ① 连接测试 → ② 表结构读取 → ③ 全量/增量入 ODS → ④ 关联建模与 BI 查询对账 | **连接器就绪，待实库取证** |

---

## 3. `PG-075` BI 技术标准与证明方式口径（△）

平台 BI 与数据服务模块严格遵循以下公开国际/国家通用技术标准，建议提请甲方书面确认口径并作为 `PG-075` 验收依据（不自行臆造协议外标准）：

| 标准领域 | 遵循标准名称 | 平台实现与验证证明方式 |
|---|---|---|
| 查询语言 | **ISO/IEC 9075（SQL-92 / SQL:2016）** | 自助分析、dbt 分层建模、大屏组件 SQL 均采用标准 SQL 查询语义 |
| 接口与数据交换 | **OpenAPI 3.0 / RESTful HTTP / RFC 8259 (JSON) / W3C XML 1.0 / RFC 4180 (CSV)** | `dts-dataservice` 提供标准 JSON/XML/CSV 格式协商与错误码契约 |
| 办公文档输出 | **ISO/IEC 29500（OOXML `.xlsx` / `.docx`） / ISO 32000 (PDF)** | `ReportFactoryService` + `ReportWordRenderer` + `QueryExportService` 输出标准可打开文件 |
| 身份认证与单点登录 | **OIDC 1.0 / OAuth 2.0 (RFC 6749) / JWT (RFC 7519) / SAML 2.0 / PKCS#7** | Keycloak `S10` Realm 标准协议元数据端点 + PKI 验签网关 |
| 字符编码与时区 | **UTF-8 / GB18030 兼容输入 / ISO 8601（Asia/Shanghai）** | 全链路 UTF-8 存储与导出，兼容国产终端浏览器与 Office 软件 |

---

## 4. `PG-079 / PG-080` 多节点集群高可用与负载均衡架构方案（△ 非实质性条款）

当前 `v2.2.5` 标准交付基线为**单节点容器化部署**（匹配甲方现有测试/模拟现场单机资源）。协议原文标注 `PG-079 / PG-080` 为 `△` 非实质性要求，具体交付分两套决策路径：

### 路径 A：现场为单机资源（推荐通过 `PG-142` 书面确认）
- 保持单节点全栈容器交付，依托 **PG 17 定时全量 + 增量备份（`bin/dts-backup`）+ 一键回滚（`bin/dts-upgrade-rollback`）+ 运维告警自愈**保障 RPO/RTO，并将单节点交付边界写入 `PG-142` 确认单。

### 路径 B：现场提供 ≥3 台服务器并明确要求多节点集群高可用（须另立独立架构实施包）

```mermaid
flowchart LR
    VIP["Keepalived VIP / 硬件负载均衡 (L4/L7)"]
    LB1["Traefik/Nginx 节点1"]
    LB2["Traefik/Nginx 节点2"]
    App1["无状态应用实例组1 (admin/platform/analytics/dataservice/ingestion)"]
    App2["无状态应用实例组2 (admin/platform/analytics/dataservice/ingestion)"]
    Redis["Redis Sentinel (外置会话/限流令牌桶/分布式锁)"]
    PGM["PostgreSQL 主库 (Patroni + etcd)"]
    PGS["PostgreSQL 同步备库 (自动故障切换)"]
    NFS["共享持久化存储 (备份/上传文件/dbt工程)"]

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

**路径 B 必须补齐的工程前置改造清单**：
1. 引入 Redis Sentinel 外置存储 `dts-dataservice` 令牌限流器（`AppRateLimiter`）与 `dts-analytics` / `dts-platform` 共享会话缓存；
2. 定时任务（`SecurityBackupScheduler`、`OpsRunSyncScheduler`、`RealtimeIngestionRunner`）启用分布式互斥锁防止多实例重复执行；
3. 数据库升级为 Patroni + etcd 主备流复制高可用集群，上传文件与备份目录挂载共享存储；
4. 在 ≥2 实例真实硬件上完成单节点宕机自动摘除、故障恢复与压力稳定性实测取证。

---

## 5. 专项技术口径书面决策确认单（关联 `PG-142`）

| 决策项 | 对应 PG | 待甲方书面勾选的最终决策结论 | 甲方签字 / 日期 |
|---|---|---|---|
| 1. 平台自身运行库选型 | `PG-073` | [ ] 维持 PG 17.6 运行库并签署 `PG-142`　[ ] 指定 KingbaseES（版本：______）　[ ] 指定 openGauss/GaussDB（版本：______）　[ ] 其他（需另行评估变更） | ____________ |
| 2. 四类外部数据源实测库 | `PG-074` | 确认提供测试库清单：[ ] DM8　[ ] Oracle　[ ] MySQL　[ ] SQL Server（驱动提供方：______） | ____________ |
| 3. BI 行业技术标准口径 | `PG-075` | [ ] 认可本文 §3 所列行业标准与证明方式　[ ] 补充其他指定标准：______ | ____________ |
| 4. 单节点 vs 多节点集群 | `PG-079/080` | [ ] 现场单机资源，按路径 A 单节点交付（走 `PG-142` 确认）　[ ] 现场具备多节点硬件，启动路径 B 专项实施 | ____________ |
