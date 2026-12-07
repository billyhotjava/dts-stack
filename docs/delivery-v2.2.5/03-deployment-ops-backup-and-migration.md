# DTS 数据管理平台 v2.2.5 安装部署、运维、备份恢复与数据迁移手册

- **对应协议事项**：`2.4.1-9` / `PG-068`（安装部署手册）、`PG-069`（部署问题与解决方案库）、`PG-070`（先测试后发布升级台账）、`PG-041～043`（定时/增量备份与恢复验证）、`PG-079/080`（无状态高可用与负载均衡）、`PG-096`（系统维护手册运维章）、`PG-132`（一键运维部署脚本）、`PG-134`（自动化运维）、`PG-135`（支持升级扩展） / `T089`、`T059`
- **源码与配置基线**：分支 `v2.2.5`，Git HEAD `ab2ab9163`（Batch R6-1，配套独立手册：[15-three-admins-ops-and-security-manual.md](15-three-admins-ops-and-security-manual.md)、[16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md)）
- **交付状态**：**阶段 1 脚本、Compose 叠加配置与工程操作手册已基于 `v2.2.5 @ ab2ab9163` 交付并通过本机校验；阶段 2–4（远程鲲鹏 `116.204.25.38` ARM64 正式构建出包、`/data/dts-stack` 部署升级回滚、HA 实机切换及 PG 17 增量恢复演练）均处于 `NOT_EXECUTED / PENDING` 状态，须待正式出包后在目标鲲鹏环境实测取证。**

---

## 1. 环境分工与镜像治理红线

| 环境角色 | 节点示例 | 架构与部署目录 | 管控边界 |
|---|---|---|---|
| 本机开发与源码测试 | 本地开发机 | 源码工作区（`/opt/prod/s10/v2.2.5`，分支 `v2.2.5`） | 编码、单测、PG 17.6 Liquibase 集成测试、前端 Chrome 95 构建与 `git push` |
| `v2.2.5` 鲲鹏正式构建与部署验证 | `116.204.25.38` | `linux/arm64`；编译同步目录 `/opt/s10-stack/v2.2.5`（分支 `v2.2.5`）；纯部署目录 `/data/dts-stack` | 干净工作区核对 SHA 后执行 ARM64 镜像构建、离线导出，并在纯部署目录 `/data/dts-stack` 完成整栈功能回归（注：`116.204.84.99` / `/opt/prod/s10/v2.2.4` 为 `v2.2.4` 专用构建验证机） |
| 甲方测试与正式双环境 | 甲方现场测试与正式生产双环境（`PG-067`） | `linux/arm64`；纯部署目录 `/data/dts-stack` | 仅接收经核验的正式交付包与镜像；禁止源码编译、`docker cp` 补丁、容器内改文件或覆盖业务数据 |

**`imgversion.conf` 严格约束**：所有 DTS 自有镜像（`IMAGE_DTS_ADMIN`、`IMAGE_DTS_PLATFORM`、`IMAGE_DTS_INGESTION`、`IMAGE_DTS_DATASERVICE`、`IMAGE_DTS_ANALYTICS`、`IMAGE_DTS_ADMIN_WEBAPP`、`IMAGE_DTS_PLATFORM_WEBAPP`、`IMAGE_DBT`、`IMAGE_AIRFLOW`、`IMAGE_ADDAX`，以及按需启用独立主数据模块时正式声明的 `IMAGE_DTS_MDM`）必须严格按已提交入库的仓库根目录 `imgversion.conf` 命名，同标签不同构建必须记录 **源码 Git SHA + Docker Image ID / Digest + 包 SHA256 校验和**。

---

## 2. 离线安装与交付包核验步骤（`PG-068 / PG-132`）

### 2.1 安装前置检查
1. **操作系统与底座**：银河麒麟 V10 SP2/SP3 或 openEuler 22.03 LTS（`aarch64`），推荐 Docker Engine ≥ 24.x + Docker Compose v2；若现场仍为老版本 Docker 18.09，本仓库所有 Compose 与脚本已兼容 `seccomp=unconfined`、`nproc=65535` 与零 `docker exec -e`（详见 [16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md) `KB-001`）。
2. **硬件与目录基线**：单机标准部署 ≥ 16 vCPU / 64 GB RAM / 500 GB NVMe 或 SSD 数据盘；持久化目录独立挂载 `/data/dts-stack`；确认 `/var/tmp` 所在磁盘分区可用空间充足（避免写入 16 GB 内存型 `/tmp` `tmpfs` 导致 OOM，见 `KB-002`）。
3. **商用 JDBC 驱动准备**：将甲方授权的达梦（`DmJdbcDriver18.jar`）、人大金仓、Oracle、SQL Server 等外部驱动放置于 `/data/dts-stack/services/jdbc/`（挂载至容器 `/opt/dts/jdbc`）。
4. **离线镜像导入与交付清单校验**：
```bash
# 1. 核验数据治理交付包清单与全部文件 SHA256 完整性（阶段 1 基线 checked=383 missing=0 mismatches=0）
bash bin/verify-delivery-manifest.sh worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json

# 2. 导入离线镜像并逐项核对镜像标签、架构（arm64）与 Image ID/Digest 与发布清单一致
docker load -i dts-images-arm64.tar.gz
docker images --digests | grep -E "dts-|postgres|keycloak|traefik|kafka"

# 3. 核对 .env 与正式 imgversion.conf 一致后初始化启动（主编排文件为 docker-compose-app.yml，仓库根目录不存在 docker-compose.yml）
./init.sh
docker compose -f docker-compose-app.yml up -d
```

### 2.2 关键服务健康与安全初始化复核
1. **Keycloak 安全策略巡检与幂等加固（`GAP-23`）**：
   - `bin/lib/dts-keycloak-realm.sh` 在部署初始化时自动向存量 `S10` Realm 补齐口令复杂度与防暴力破解策略。
   - 存量升级或安装完成后，使用独立加固脚本执行只读核验与幂等下发（含 fail-closed 回读校验，详见 `15-three-admins-ops-and-security-manual.md` §5.1）：
     ```bash
     ./bin/dts-keycloak-apply-security-policy.sh --dry-run --env-file /data/dts-stack/.env
     ./bin/dts-keycloak-apply-security-policy.sh --apply --env-file /data/dts-stack/.env
     ```
2. **数据库 Liquibase 自动迁移验证**：检查 5 个核心后端服务（及可选 `dts-mdm`）启动日志均输出 Liquibase 执行成功且无 `databasechangeloglock` 残留锁。
3. **管理端与门户端核心核验**：验证 Traefik 路由、`/openapi/mdm/v1/ping` 返回 200、登录鉴权、`/ops/overview` 监控指标采集（`dts-admin` `/management/metrics/**` 内部令牌只读放行）、离线 36 套 GeoJSON 地图大屏渲染及 360 极速/Chrome 95 正常打开。

---

## 3. 版本升级、`v2.2.5` Liquibase 迁移说明与一键回滚（`PG-070 / PG-135`）

### 3.1 `v2.2.5 @ ab2ab9163` 数据库 Liquibase 增量迁移总清单

升级部署时，各微服务在启动阶段自动按顺序执行对应库的 Liquibase 变更集（均已在本机真实 `postgres:17.6` 集成测试中验证通过）：

| 服务与数据库 | 新增 Liquibase 变更文件（`v2.2.5`） | 变更内容摘要与升级注意事项 |
|---|---|---|
| **`dts-admin`**（`dts_admin`） | `20261202_01_audit_entry_protocol_elements.xml`<br>`20261202_02_dept_code_unification_state.xml`<br>`20261202_03_portal_menu_data_filling_upgrade.xml`<br>`20261202_04_portal_menu_data_filling_compat.xml` | ① `audit_entry` 扩展协议六要素一等列（`target_ip`、`affected_feature`、`error_message`、`http_status`、`duration_ms`）；② 部门编码统一迁移状态与按行回退日志表；③ **`20261202_03` 已声明 `<validCheckSum>ANY</validCheckSum>`** 兼容早期存量升级库；④ **`20261202_04`** 使用 `pg_advisory_xact_lock` 与 `setval` 同步 `portal_menu_seq` / `portal_menu_visibility_seq`，幂等对齐「数据填报（`dataFilling`）」菜单路径（`resource/data-filling`）、排序（`sort_order=5`）与四元组去重角色可见性（见 `KB-004`）。 |
| **`dts-platform`**（`dts_platform`） | `20261202_01` ～ `20261202_19`（共 19 组变更） | `01` 标准附件审批、`02` 元数据暂存审批、`03` 需求反馈与通知、`04` 脚本工作台真实执行、`05` 敏感扫描与批量脱敏、`06` 定时备份计划、`07` 质量标准同步与告警、`08` 开放接口写策略、`09` 自定义运维告警、`10/11` 数据填报表单与任务版本快照、**`12` 标准附件并发替换部分唯一索引 `uk_std_att_pending_replace`**、`13` `bi_report_link` `published_at`/`publish_seq`、`14` 元模型注册表（5 表 + 7 内置类型）、`15` 大屏图片素材库、`16` 质量告警 `recovered_at`、`17` 指标自定义扩展属性、`18` 多层级主题域树（`parent_id`/`node_type`）、`19` 非结构化文件资产表。升级后可无缝向后兼容存量业务数据。 |
| **`dts-analytics`**（`dts_analytics`） | `0059_screen_template_multipage_spec.xml` | 为 `analytics_screen_template` 幂等新增 `pages_json`、`carousel_json`、`v2_spec_json` 列，支撑多页大屏模板画廊（已通过 `0001..0059` PG 17.6 IT 17/17 校验）。 |
| **`dts-ingestion`**（`dts_ingestion`） | `20261202_01_mq_and_realtime_state.xml` | 新建 `ingestion_mq_checkpoint`（Kafka 消费位点表）与 `ingestion_realtime_state`（实时微批同步状态与水位线检查点表）。 |
| **`dts-dataservice`**（`dts_dataservice`） | `20261202_01_app_write_grant.sql` | `ds_app_api_grant` 幂等新增 `allow_write boolean not null default false`（默认关闭外部写入，安全失败关闭）。 |

> **存量部门编码收敛联动**：若升级前存在历史非标准中文或重复部门编码，请在业务停写窗口内执行 `./bin/dts-dept-code-unify.sh audit-all --token-stdin --fail-on-conflicts` 盘点并按 `15-three-admins-ops-and-security-manual.md` §5.3 完成 `migrate` / `complete` 闭环。

### 3.2 标准升级与一键回滚命令
严格执行 **先备份 → 先测试环境验证 → 影响评估签批 → 正式环境升级 → 回归验证** 闭环（参考 `bin/dts-upgrade-lite`、`bin/dts-upgrade-rollback`、`docs/release/v2.2.3/upgrade-lite-operations-kylin-kunpeng.md`）：

```bash
# Step 1: 升级前强制执行一次全量备份并完成隔离恢复校验
bin/dts-backup --mode full --dir /data/dts-backups/postgres
bin/dts-backup --restore-check latest --dir /data/dts-backups/postgres

# Step 2: 演练/计划升级（先验证目标镜像与配置差异）
bin/dts-upgrade-lite --dry-run

# Step 3: 经用户确认后执行正式升级
bin/dts-upgrade-lite

# Step 4: 升级后复核 Keycloak 安全基线与服务健康
bin/dts-keycloak-apply-security-policy.sh --dry-run --env-file /data/dts-stack/.env

# Step 5: 若关键回归失败，立即执行回滚（恢复上一版本镜像配置并按需从隔离备份还原）
bin/dts-upgrade-rollback
```

---

## 4. PostgreSQL 17 全量/增量备份、应用数据快照与 `--restore` 隔离恢复（`PG-041～043` / `GAP-16`）

`v2.2.5` 完整构建了基于 **PostgreSQL 17 原生 WAL 摘要（`summarize_wal`）+ 白名单应用数据快照（`app-data.tar.gz`）+ 隔离目录恢复演练（`--restore`）** 的端到端备份恢复工具链。

### 4.1 PG 17 增量备份前置配置
- 配置文件：`services/dts-pg/conf/pg17-incremental-backup.conf`（`wal_level = replica`、`summarize_wal = on`、`wal_summary_keep_time = 10d`、`max_wal_senders = 10`）。
- 自动初始化脚本：`services/dts-pg/init/20-enable-incremental-backup.sh`（新初始化集群自动启用，支持 `DTS_PG_ENABLE_INCREMENTAL_BACKUP=false` 显式关闭）。
- 存量运行库在线启用（当 `wal_level` 已为 `replica` 时无需重启）：
  ```bash
  docker exec -i dts-pg psql -U postgres <<'SQL'
  ALTER SYSTEM SET wal_level = 'replica';
  ALTER SYSTEM SET summarize_wal = 'on';
  ALTER SYSTEM SET wal_summary_keep_time = '10d';
  ALTER SYSTEM SET max_wal_senders = 10;
  SELECT pg_reload_conf();
  SQL
  ```

### 4.2 备份产物、`.env` 前置依赖与 `app-data.tar.gz` 白名单快照
- **`.env` 强前置约定（对齐 `bin/dts-backup` 真实行为）**：
  - **备份阶段**：执行 `bin/dts-backup` 全量备份（默认 `--mode full`，或 `--mode incremental` 因未开启 `summarize_wal`/无有效父备份而回退至全量时），脚本通过 `discover_databases()` 自动解析 `.env` 中的 `PG_DB_*` 键发现待备份业务库（默认路径 `${ROOT_DIR}/.env`，可通过环境变量 **`DTS_BACKUP_ENV_FILE=/data/dts-stack/.env`** 显式覆盖）；若缺失 `.env` 或未声明非空 `PG_DB_*`，脚本将 fail-closed 直接报错退出。默认同时以权限 `600` 归档 `.env` 为独立产物 **`env.backup`**（可通过 `--exclude-env` 或 `DTS_BACKUP_EXCLUDE_ENV=1` 显式跳过）。
  - **恢复阶段**：每次演练指定一个新的空目录，可提前放入权限为 `600` 的 `.env`。备份中的 `env.backup` 默认仅在目标缺少 `.env` 时恢复，指定 `--overwrite-env` 可以替换。逻辑库恢复与 `--start-stack` 都要求非空 `.env` 和备份内的正式 Compose 配置。Compose v1 还需要安装 Python 3 的 PyYAML 模块。
- 每次执行 `bin/dts-backup`（`--mode full` 或 `--mode incremental`）均生成完整可验证产物目录 `<dir>/<YYYYMMDD-HHMMSS>/`：
1. **数据库层**：全量模式生成各业务库逻辑归档 `<db>.dump`（`pg_dump -Fc`，从 `.env` `PG_DB_*` 自动发现）+ PG 17 物理全量 `physical/`（`pg_basebackup --checkpoint=fast --manifest-checksums=SHA256`）；增量模式生成基于最近有效父 `backup_manifest` 的 PG 17 物理增量 `physical/`（前置不满足时自动告警并安全回退全量）。
2. **配置与环境快照**使用 `app-config.tar.gz` 归档 `imgversion.conf`、Compose 配置、PostgreSQL 初始化配置，以及运行需要的证书、驱动、DAG 与挂载脚本。环境变量单独归档到权限为 `600` 的 `env.backup`，指定 `--exclude-env` 可跳过。文件校验值存于 `config-manifest.txt`。
3. **应用数据快照（`app-data.tar.gz` + `app-data-manifest.txt`，`v2.2.5` 新增）**：按安全白名单打包并逐文件生成 SHA256 清单（禁止路径穿越，自动排除备份目录本身避免递归打包），默认覆盖存在路径：
   - `./config`、`./data`
   - `./services/dts-platform/upload`（平台上传与受管文件目录）
   - `./services/dts-dbt`（dbt 项目与运行产物）
   - `./services/dts-airflow/plugins`、`./services/dts-airflow/extra`、`./services/dts-airflow/config`
   - `./services/dts-trino`、`./services/dts-proxy/dynamic`
   - 支持通过环境变量 `DTS_BACKUP_APP_DATA_PATHS` 按现场需求覆盖白名单路径。
4. **完整性清单**：`manifest.txt`、`SHA256SUMS`（覆盖所有 dump、配置包、`env.backup`、应用数据包与物理 manifest）及 `backup-manifest.json`（记录增量父目录链 `parent_dir`）。

### 4.3 备份、校验与 `--restore` 隔离恢复标准命令
```bash
# 0. 如从非部署根目录执行，先显式指定 .env 路径（确保含 PG_DB_* 定义）
export DTS_BACKUP_ENV_FILE=/data/dts-stack/.env

# 1. 全量备份（逻辑 dump + 物理 basebackup + app-config.tar.gz + env.backup + app-data.tar.gz + SHA256SUMS；如需跳过 .env 可加 --exclude-env）
bin/dts-backup --mode full --dir /data/dts-backups/postgres --retention-days 14

# 2. 增量备份（PG 17 原生 WAL 摘要增量链）
bin/dts-backup --mode incremental --dir /data/dts-backups/postgres --retention-days 14

# 3. 列出所有可用备份及父子增量链
bin/dts-backup --list --dir /data/dts-backups/postgres

# 4. 轻量级自动恢复校验（隔离 <db>_restore_check 库 + pg_verifybackup / pg_combinebackup，演练完毕自动清理）
bin/dts-backup --restore-check latest --dir /data/dts-backups/postgres

# 5. 完整隔离目录恢复演练 — Step A：默认 dry-run 恢复计划（强制要求 --target-dir，绝不默认改写 /data/dts-stack）
bin/dts-backup --restore latest --target-dir /var/tmp/dts-restore-drill --dir /data/dts-backups/postgres

# 6. 完整隔离目录恢复演练 — Step B：显式 --confirm-apply 落地还原至隔离目录（全链 SHA256SUMS 校验 + 解包 app-config/env.backup/app-data + 合成/恢复 PG 备份；如需覆盖已有 .env 加 --overwrite-env）
bin/dts-backup --restore latest --target-dir /var/tmp/dts-restore-drill --dir /data/dts-backups/postgres --confirm-apply

# 7. 可选：使用另一空目录启动独立的恢复栈并验证容器健康状态
bin/dts-backup --restore latest --target-dir /var/tmp/dts-restore-start --dir /data/dts-backups/postgres --confirm-apply --start-stack
```

物理恢复将通过 `pg_verifybackup` 的数据写入目标目录下的 `services/dts-pg/data/pgdata`，启动时直接使用这份数据。逻辑恢复先启动专用 PostgreSQL，按原库名导入并逐库确认可连接。未指定 `--start-stack` 时，逻辑恢复结束后会移除专用容器，保留恢复数据。恢复栈的 Compose 配置生成在目标目录的 `.dts-restore.compose.json`，使用独立内部网络，无宿主机端口或 Docker 套接字挂载。

### 4.4 备份安全与保留策略
- **权限收紧**：备份目录权限强制 `700`，备份文件强制 `600`；命令行与日志严禁打印明文口令。
- **增量链保护**：超期清理仅删除时间戳格式目录，并自动跳过仍被活跃增量备份引用的父全量目录，防止增量链断裂。
- **平台调度联动**：`SecurityBackupScheduler.java` 按平台 `/security/data-security` 第 5 页签定时策略触发备份并接收 `--callback-url` / `--callback-token` 回写；失败任务自动触发 `OpsAlertRuleService` 高优先级告警。

---

## 5. 无状态高可用部署（`docker-compose.ha.yml`）与独立主数据模块（`dts-mdm`）

### 5.1 无状态多副本 HA 与 Traefik 负载均衡叠加部署（`GAP-26/27`）
`v2.2.5` 提供官方 HA 叠加配置 `docker-compose.ha.yml` 与合规检查脚本 `bin/dts-ha-check.sh`，严格继承 `imgversion.conf`（叠加文件严禁重写 `image:`）：
- **支持多副本水平扩展的 4 个无状态服务**（默认 `DTS_HA_REPLICAS=2`，全部清除固定 `container_name` 与固定宿主机端口，并配置 Traefik 主动健康检查 `interval=10s` / `timeout=3s`）：
  1. `dts-dataservice`（健康检查 `/management/health`）
  2. `dts-analytics`（Traefik 服务名 `dts-analytics-api`，健康检查 `/api/health`）
  3. `dts-platform-webapp`（Traefik 服务名 `dts-platform-ui`，健康检查 `/index.html`）
  4. `dts-admin-webapp`（Traefik 服务名 `dts-admin-ui`，健康检查 `/index.html`）
- **保持单实例的服务与多宿主机扩展前置说明**：
  - `dts-platform`（R3-08 决策 A：约 28 个定时任务类无跨实例锁，多副本会重复执行；`dts-ha-check.sh --config-only` 发现其 `replicas` 不为 1 时判失败。单实例按连接池 `PLATFORM_DB_POOL_SIZE`（默认 50）、调度线程 `PLATFORM_SCHEDULING_POOL_SIZE`（默认 4）与内存上限 `PLATFORM_MEM_LIMIT`（默认 12g，堆约 9g）纵向调优）、`dts-admin`（发布固定回调端口 `38012` 与 MDM 网关端点）、`dts-ingestion`（后台调度工作器）及有状态基础设施（`dts-pg`、`dts-keycloak`、`dts-elasticsearch`、`dts-kafka`、`dts-airflow-*`、`dts-openmetadata`、`dts-proxy`）在本叠加配置中保持单实例。
  - 若升级为**跨物理主机多节点集群**，须先落地外部高可用 PostgreSQL（如 Patroni + etcd）、共享存储（NFS/GlusterFS 挂载 `upload`、`dts-dbt`、`drivers`、`dags`）及外部 Redis Sentinel（共享限流桶与分布式锁），具体决策见 [06-xinchuang-db-and-cluster-decision.md](06-xinchuang-db-and-cluster-decision.md) §4。
- **部署与合规校验命令**：
  ```bash
  # 1. 部署前静态配置合规校验（4 个无状态服务全部 PASS，且 `dts-platform` 保持单实例）
  ./bin/dts-ha-check.sh --config-only

  # 2. 按需拉起多副本无状态 HA 叠加配置（须经用户确认）
  DTS_HA_REPLICAS=2 docker compose -f docker-compose-app.yml -f docker-compose.ha.yml up -d

  # 3. 运行态实时校验多上游注册与健康状态
  ./bin/dts-ha-check.sh --live --min-replicas 2
  ```

### 5.2 独立主数据模块部署与 State-Pull 平滑切换（`dts-mdm` / `V225-F6`）
`dts-mdm` 与 `dts-admin`、`dts-dataservice` 一样随正式交付包发布：镜像 `IMAGE_DTS_MDM=dts-mdm:1.0.0` 声明在 `imgversion.conf`，由 `builds/dts-build.sh`（`-all` 或 `--image dts-mdm`）构建，服务段写在 `docker-compose-app.yml` 与 `docker-compose.legacy.yml`，不再使用单独的叠加编排文件。
- **隔离不变量（ADR-9）**：`dts-mdm` 独占 `dts_mdm` 库并仅依赖 `dts-pg`；没有服务声明 `depends_on: dts-mdm`，`dts-mdm` 停机不影响 `dts-admin`、`dts-dataservice` 启动与本地快照对外服务。
- **数据库凭据**：`init.sh` 生成 `PG_DB_MDM`、`PG_USER_MDM`、`PG_PWD_MDM` 写入 `.env`，`dts-pg` 初始化脚本按 `PG_DB_*` 自动建库建用户（`bin/dts-backup` 同样按 `PG_DB_*` 自动发现）。存量环境首次引入时，`dts-pg` 不会重跑初始化，须在运行中的 `dts-pg` 执行一次运行期幂等脚本（不重启数据库）；`bin/dts-upgrade-lite` 会在交付包含 `dts-mdm` 而库不存在时登记风险：
  ```bash
  docker exec -e PG_DB_MDM="${PG_DB_MDM:-dts_mdm}" -e PG_USER_MDM="${PG_USER_MDM:-dts_mdm}" \
    -e PG_PWD_MDM="${PG_PWD_MDM:?Set PG_PWD_MDM}" dts-pg /docker-entrypoint-initdb.d/99-ensure-users-runtime.sh
  ```
- **切换开关**：`DTS_MDM_BASE_URL` 默认留空，`dts-dataservice` 与 `dts-admin` 继续从 `dts-admin` 取主数据；`dts-mdm` 启动后只运行自身 Liquibase，不改变现有数据流。
- **三步平滑切换流程**（切换须经用户确认）：
  ```bash
  # Step 1: 随正式部署启动 dts-mdm（DTS_MDM_BASE_URL 保持留空）
  docker compose -f docker-compose-app.yml up -d dts-mdm

  # Step 2: 影子导入与对账
  ./bin/dts-mdm-migrate.sh import --dry-run
  ./bin/dts-mdm-migrate.sh import
  ./bin/dts-mdm-migrate.sh reconcile

  # Step 3: 对账一致后，在 .env 设置 DTS_MDM_BASE_URL=http://dts-mdm:8089 与 DTS_MDM_TOKEN_DATASERVICE，重建 dts-dataservice
  docker compose -f docker-compose-app.yml up -d dts-dataservice
  ```

#### 已有业务对象的目录域绑定

已使用业务对象功能的环境，在升级前到主数据数据库运行以下只读查询。升级会自动清理 `Domain_Prj` 下从未产生定义版本或业务记录的 `PROJECT_ARCHIVE` 初始化登记。其余未绑定目录域的对象，包括已发布的项目档案，须在切换前补齐 UUID。仍有未绑定对象时，主数据服务启动迁移会停止并提示处理。

```sql
SELECT object_code, domain_code
FROM mdm_object_definition
WHERE domain_id IS NULL
ORDER BY object_code;
```

对每个需要绑定的对象，由业务责任人核对平台目录中的目标数据域，记录对象编码和经确认的 `catalog_domain.id`。历史编码只用于辅助核对。完成备份并暂停主数据写入后，在主数据数据库中使用 `psql` 参数 `object_code` 和 `domain_uuid` 更新单个对象。

```sql
BEGIN;
UPDATE mdm_object_definition
SET domain_id = :'domain_uuid'::uuid
WHERE object_code = :'object_code' AND domain_id IS NULL
RETURNING object_code, domain_id;
```

确认返回一行且 UUID 与核对结果一致后执行 `COMMIT`，否则执行 `ROLLBACK` 并复核。完成绑定后重新执行正式升级，并在对应数据域核对对象定义和业务记录。

#### 正式合同编号校验

已按交付模板登记的合同对象，升级时会为已签订或归档的有效记录补齐正式合同编号唯一规则。发现现行编号重复或待流转定义与规则不兼容时，迁移会停止。由合同数据责任人处理冲突后重新执行升级。回退到尚未执行该规则的版本后，如期间维护了合同，重新升级前须复核现行记录的编号唯一性。

---

## 6. 数据迁移与常见故障应急处置（Runbook）

### 6.1 跨主机/跨环境数据迁移步骤
1. 源环境冻结业务写入（暂停 Airflow 调度与数据接入定时任务）。
2. 执行 `bin/dts-backup --mode full` 生成逻辑 dump、物理基线备份、`app-config.tar.gz` 与 `app-data.tar.gz`，同步校验 `SHA256SUMS`。
3. 目标环境核对 PostgreSQL 大版本（`17.6`）、字符集（`UTF-8`）与 `services/dts-pg/init/10-init-users.sh` 账号初始化。
4. 使用 `bin/dts-backup --restore <TS> --target-dir <DIR> --confirm-apply` 还原配置、应用数据与各业务库（自动发现 `.env` `PG_DB_*`，含 `dts_admin`、`dts_platform`、`dts_ingestion`、`dts_analytics`、`dts_dataservice`、`keycloak`、`bi_warehouse` 及可选 `dts_mdm`），随后执行各表行数抽样与业务金额对账。

### 6.2 高频故障快速定位与处置索引

| 故障现象 | 快速定位命令 | 应急处置动作 | 关联知识库 |
|---|---|---|---|
| 微服务容器反复重启 / Liquibase 校验或锁异常 | `docker logs --tail 200 <container>`；查 PG `databasechangeloglock` | 确认 `dts-pg` 连通且无实例迁移中；确认已合入 `20261202_03/04` 补丁后再谨慎释放遗留死锁 | `KB-004` |
| OpenAPI 返回 401 / 403 / 429 | 查询管理端 `/admin/audit`（筛选六要素与 `http_status`） | 核对令牌有效期、源 IP 白名单、授权与 `allow_write` 开关、限流配额 | `KB-014` |
| BI 看板无数据或外部库查询报 `LIMIT` 语法错 | 检查 `dts-analytics` 日志、Keycloak `dept_code` 与数据源引擎类型 | 核对 `dept_code`/`extra_dept_codes`；确认已升级含 `SqlDialectHelper` 的 `v2.2.5` 镜像 | `KB-015` |
| 增量备份回退为全量备份 | `docker exec dts-pg psql -U postgres -c "SHOW summarize_wal; SHOW wal_level;"` | 开启 `summarize_wal=on` 并执行一次全量建立新父基线 | `15-手册 §6` |
| 离线内网地图白屏或脚本工作台缺 `python3` | 查浏览器 Network 面板 / `docker exec dts-platform python3 --version` | 确认升级至含 36 套本地 GeoJSON 与预装 `python3` 的 `v2.2.5` 镜像 | `KB-003`、`KB-007` |

---

## 7. 部署与运维问题库完整索引（`PG-069`）

本手册历史 `DEP-001`～`DEP-006` 已全面扩充升级为独立交付文档 **[16-deployment-issues-knowledge-base.md](16-deployment-issues-knowledge-base.md)**（收录 `KB-001`～`KB-016` 共 16 项真实闭环工程问题，每项均附 Symptom / Root Cause / Permanent Fix / Verification Command），三员日常维护与应急流程详见 **[15-three-admins-ops-and-security-manual.md](15-three-admins-ops-and-security-manual.md)**。
