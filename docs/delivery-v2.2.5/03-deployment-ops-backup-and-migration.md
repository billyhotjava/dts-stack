# DTS 数据管理平台 v2.2.5 安装部署、运维、备份恢复与数据迁移手册

- **对应协议事项**：`PG-068`（安装部署手册）、`PG-069`（部署问题与解决方案库）、`PG-070`（先测试后发布升级台账）、`PG-041～043`（定时/增量备份与恢复验证）、`PG-096`（系统维护手册运维章）、`PG-132`（一键运维部署脚本）、`PG-134`（自动化运维）、`PG-135`（支持升级扩展）
- **交付状态**：**脚本与工程操作手册已交付；真实 `v2.2.5` ARM64 正式包离线安装、升级回滚及 PG 17 增量恢复演练须待正式出包后在目标鲲鹏环境执行取证。**

---

## 1. 环境分工与镜像治理红线

| 环境角色 | 节点示例 | 架构与部署目录 | 管控边界 |
|---|---|---|---|
| 本机开发与源码测试 | 本地开发机 | 源码工作区（`/opt/prod/s10/v2.2.5`，分支 `v2.2.5`） | 编码、单测、PG 集成测试、前端 Chrome 95 构建与 `git push` |
| `v2.2.5` 鲲鹏正式构建与部署验证 | `116.204.25.38` | `linux/arm64`；编译同步目录 `/opt/s10-stack/v2.2.5`（分支 `v2.2.5`）；纯部署目录 `/data/dts-stack` | 干净工作区核对 SHA 后执行 ARM64 镜像构建、离线导出，并在纯部署目录 `/data/dts-stack` 完成整栈功能回归（注：`116.204.84.99` / `/opt/prod/s10/v2.2.4` 为 `v2.2.4` 专用构建验证机） |
| 甲方测试与正式双环境 | 甲方现场测试与正式生产双环境（`PG-067`） | `linux/arm64`；纯部署目录 `/data/dts-stack` | 仅接收经核验的正式交付包与镜像；禁止源码编译、`docker cp` 补丁或覆盖业务数据 |

**`imgversion.conf` 严格约束**：所有 DTS 自有镜像（`IMAGE_DTS_ADMIN`、`IMAGE_DTS_PLATFORM`、`IMAGE_DTS_INGESTION`、`IMAGE_DTS_DATASERVICE`、`IMAGE_DTS_ANALYTICS`、`IMAGE_DTS_ADMIN_WEBAPP`、`IMAGE_DTS_PLATFORM_WEBAPP`、`IMAGE_DBT`、`IMAGE_AIRFLOW`、`IMAGE_ADDAX`）必须严格按提交入库的 `imgversion.conf` 命名，同标签构建必须记录 **源码 Git SHA + Docker Image ID / Digest + 包 SHA256 校验和**。

---

## 2. 离线安装与交付包核验步骤（`PG-068 / PG-132`）

### 2.1 安装前置检查
1. 操作系统与内核：银河麒麟 V10 SP2/SP3 或 openEuler 22.03 LTS（`aarch64`），Docker Engine ≥ 24.x，Docker Compose v2。
2. 硬件基线建议：单机标准部署 ≥ 16 vCPU / 64 GB RAM / 500 GB NVMe 或 SSD 数据盘；数据卷目录独立挂载 `/data/dts-stack`。
3. 离线镜像导入与交付清单校验：
```bash
# 1. 核验交付包内容与 SHA256 完整性（数据治理交付包）
bash bin/verify-delivery-manifest.sh worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json

# 2. 导入离线镜像并核对镜像 ID 与发布清单一致
docker load -i dts-images-arm64.tar.gz
docker images --digests | grep -E "dts-|postgres|keycloak|traefik|kafka"

# 3. 核对 .env 与 imgversion.conf 一致后初始化启动
./init.sh
docker compose -f docker-compose.yml -f docker-compose-app.yml up -d
```

### 2.2 关键服务健康与安全初始化复核
1. Keycloak 安全策略幂等同步：`bin/lib/dts-keycloak-realm.sh` 在部署初始化时自动向已存在 Realm（`S10`）增量补齐 `passwordPolicy`（长度≥10、大小写/数字/特殊字符、5 次历史密码、非用户名）与 `bruteForceProtected=true`（`failureFactor=5`、`waitIncrementSeconds=900`、`maxFailureWaitSeconds=1800`）。
2. 数据库 Liquibase 自动迁移验证：检查 5 个后端服务启动日志均输出 `Liquibase` 执行成功且无 Pending Lock。
3. 管理端与门户端访问核验：验证 Traefik 路由、`/openapi/mdm/v1/ping` 返回 200、登录鉴权、大屏渲染及 360 极速/Chrome 95 正常打开。

---

## 3. 版本升级与一键回滚流程（`PG-070 / PG-135`）

严格执行 **先备份 → 先测试环境验证 → 影响评估签批 → 正式环境升级 → 回归验证** 闭环（参考既有脚本 `bin/dts-upgrade-lite`、`bin/dts-upgrade-rollback`、`docs/release/v2.2.3/upgrade-lite-operations-kylin-kunpeng.md`）：

```bash
# Step 1: 升级前强制执行一次全量备份并校验
bin/dts-backup --mode full --dir /data/dts-backups/postgres
bin/dts-backup --restore-check latest --dir /data/dts-backups/postgres

# Step 2: 演练/计划升级（先验证目标镜像与配置差异）
bin/dts-upgrade-lite --dry-run

# Step 3: 经确认后执行正式升级
bin/dts-upgrade-lite

# Step 4: 若关键回归失败，立即执行回滚（恢复上一版本镜像配置并按需还原备份）
bin/dts-upgrade-rollback
```

---

## 4. PostgreSQL 17 全量/增量备份与恢复演练（`PG-041～043`）

`v2.2.5`（Sprint 113 `S6/T04`）已完整实现基于 **PostgreSQL 17 原生 WAL 摘要（`summarize_wal`）** 的全量 + 增量备份与自动化恢复校验工具链。

### 4.1 PG 17 增量备份前置配置
- 配置文件：`services/dts-pg/conf/pg17-incremental-backup.conf`
  ```ini
  wal_level = replica
  summarize_wal = on
  wal_summary_keep_time = 10d
  max_wal_senders = 10
  ```
- 自动初始化脚本：`services/dts-pg/init/20-enable-incremental-backup.sh`（新初始化集群自动启用，支持 `DTS_PG_ENABLE_INCREMENTAL_BACKUP=false` 显式关闭）。
- 存量运行库在线启用（无需停机重启，当 `wal_level` 已为 `replica` 时立即生效）：
  ```bash
  docker exec -i dts-pg psql -U postgres <<'SQL'
  ALTER SYSTEM SET wal_level = 'replica';
  ALTER SYSTEM SET summarize_wal = 'on';
  ALTER SYSTEM SET wal_summary_keep_time = '10d';
  ALTER SYSTEM SET max_wal_senders = 10;
  SELECT pg_reload_conf();
  SQL
  ```

### 4.2 备份与恢复演练标准命令（`bin/dts-backup`）
```bash
# 1. 全量备份（逻辑 pg_dump -Fc + 物理 pg_basebackup + 应用配置打包 + SHA256SUMS + backup-manifest.json）
bin/dts-backup --mode full --dir /data/dts-backups/postgres --retention-days 14

# 2. 增量备份（基于最近一次有效物理备份 manifest 执行 pg_basebackup --incremental；前置不满足时自动安全回退全量）
bin/dts-backup --mode incremental --dir /data/dts-backups/postgres --retention-days 14

# 3. 列出所有可用备份及父子增量链
bin/dts-backup --list --dir /data/dts-backups/postgres

# 4. 独立隔离恢复演练（自动在临时 <db>_restore_check 库及隔离目录运行 pg_verifybackup / pg_combinebackup，演练完毕自动清理）
bin/dts-backup --restore-check latest --dir /data/dts-backups/postgres
```

### 4.3 备份安全与保留策略
- 权限收紧：备份目录权限强制 `700`，备份文件强制 `600`；命令行及日志严禁打印明文口令。
- 增量链保护：保留期清理自动跳过仍被活跃增量备份引用的父全量目录，防止增量链断裂。
- 平台调度联动：`SecurityBackupScheduler.java` 按平台配置的定时策略触发备份并接收 `--callback-url` / `--callback-token` 状态回写；失败任务自动被 `OpsAlertRuleService` 捕获为高优先级运维告警。

---

## 5. 数据迁移与容灾应急预案

### 5.1 跨主机/跨环境数据迁移步骤
1. 源环境冻结业务写入（暂停 Airflow 调度与数据接入定时任务）。
2. 执行 `bin/dts-backup --mode full` 生成逻辑 dump、物理基线备份及 `app-config.tar.gz`，同步校验 `SHA256SUMS`。
3. 目标环境核对 PostgreSQL 大版本（17.6）、字符集（UTF-8）与 `services/dts-pg/init/10-init-users.sh` 账号初始化。
4. 通过 `pg_restore` 或物理目录恢复各业务库（从 `.env` `PG_DB_*` 自动发现，含 `dts_admin`、`dts_platform`、`dts_ingestion`、`dts_analytics`、`dts_dataservice`、`keycloak`、`bi_warehouse` 等），随后执行各表行数抽样与业务金额对账。

### 5.2 常见故障应急处置（Runbook）

| 故障现象 | 快速定位命令 | 应急处置动作 |
|---|---|---|
| 某业务微服务容器频繁重启 | `docker logs --tail 200 <container>`；检查 `pg_isready` 与 Liquibase 锁表 `databasechangeloglock` | 确认 PG 连通后，若因异常强杀遗留锁行且确认无实例正在迁移，释放锁并重启单服务 |
| OpenAPI 返回 401 / 403 / 429 | 查询 `dts-admin` 审计中心（筛选六要素：`source_ip`、`target_ip`、`affected_feature`、`error_message`） | 核对令牌有效期、源 IP 白名单、API 授权与写开关、限流配额 |
| BI 看板无数据或部门数据异常 | 检查 `dts-analytics` 日志与用户 Keycloak `dept_code` 属性 | 核对用户所属部门编码、大屏额外授权 `extra_dept_codes` 及模型 `resp_dept_code` 对齐 |
| 增量备份回退为全量备份 | `docker exec dts-pg psql -U postgres -c "SHOW summarize_wal; SHOW wal_level;"` | 确认 `summarize_wal=on` 且存在合法父全量 `backup_manifest`，重新执行一次全量建立新链基线 |

---

## 6. 部署问题与解决方案库（`PG-069` 汇总索引）

| 问题编号 | 适用版本 | 典型现象 | 根因分析 | 标准解决方案 |
|---|---|---|---|---|
| `DEP-001` | `v2.2.2+` | ARM64 鲲鹏环境拉取或构建镜像架构不匹配报错 `exec format error` | 混用 x86_64 镜像或未在鲲鹏宿主机构建 | 严格在 `linux/arm64` 鲲鹏主机按 `imgversion.conf` 构建并用 `docker inspect --format '{{.Architecture}}'` 核验 |
| `DEP-002` | `v2.2.3+` | 360 极速浏览器（内核 78～95）前端白屏或语法报错 | 使用 ES2023+ 无 polyfill API 或原生 CSS 嵌套 | 禁止无 polyfill API，统一使用 Chrome 95 legacy 构建链并执行 `pnpm build` 回归 |
| `DEP-003` | `v2.2.4+` | 升级部署后 Keycloak 密码策略/防暴力破解未生效 | 旧版初始化脚本仅在 Realm 404 时导入，跳过存量 Realm | `v2.2.5` 已加固 `bin/lib/dts-keycloak-realm.sh`，对存量 `S10` Realm 幂等下发策略配置 |
| `DEP-004` | `v2.2.4+` | 离线文件上传中文乱码或科学计数法/占位符导致数值转换失败 | Excel 含全角符号、零宽空格、`#N/A` 等异常单元格 | 使用统一 `nullif_placeholder` 与 `parse_numeric_safe` 宏清洗，结合 `FileUploadService` 预检定位错误行 |
| `DEP-005` | `v2.2.4+` | 增量备份脚本执行报错提示缺少 WAL summary | PG 17 存量实例未开启 `summarize_wal` | 执行 `20-enable-incremental-backup.sh` 或在线执行 `ALTER SYSTEM SET summarize_wal = 'on'; SELECT pg_reload_conf();` |
| `DEP-006` | `v2.2.4+` | 达梦 DM8 等外部数据源连接提示找不到 JDBC 驱动 | 非开源商用驱动未随源码镜像打包 | 将甲方授权的 `DmJdbcDriver18.jar` 等外部驱动放入 `services/jdbc/`（容器挂载路径 `/opt/dts/jdbc`）并重启对应服务 |
