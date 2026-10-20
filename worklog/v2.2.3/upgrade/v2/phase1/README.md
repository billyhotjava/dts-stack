# v2 操作手册：先启动全部 DTS 容器

本手册用于：**新版本 v2.2.3 已正式部署，旧版本的 PG data 已拷到新环境，但出现 PG 权限、镜像或其他容器启动失败。** 本轮目标仅为全部容器达到预期运行状态。大屏、用户、MDM 配置及业务数据的迁移与验收留到第二阶段。

不要再次覆盖当前 PG，不要执行 `init.sh`，不要清空数据库、跳过 Liquibase 或归档模型来强行通过启动。本阶段启动应用时仍可能执行应用自带的数据库结构升级；因此必须先完成镜像和冷备步骤。旧库与新配置的密码、加密密钥需要已经匹配；不匹配时先停止并定位，不能用重置业务库解决。

当前新机已只读确认：17 个常驻容器运行，带健康检查的均 healthy；3 个初始化容器 exited/0。**当前环境无需为了本手册重复停机。** 以下供下一次现场维护执行，不代表已经逐步在运行环境重跑。

## 1. 通用设置

执行用户为 root，环境为鲲鹏 ARM64、普通 rootful Docker。宿主机需要 Bash 4.4+、离线可用的 Docker/Compose、GNU coreutils/findutils、awk、diff、tar；不需要 Python、jq 或宿主机 psql。数据库命令通过正式容器执行，不联网安装组件。

将正式工具附件解压到部署目录以外，例如 `/data/dts-upgrade-tools/`，保留其整个 `upgrade/` 目录，不能只复制 v2：编号脚本仍调用上两级的 `run-ops.sh`。工具包校验和须先核对，包内再执行 `sha256sum -c SHA256SUMS`，`SOURCE_COMMIT` 用于追溯源码。

```bash
export DTS_UPGRADE=/data/dts-upgrade-tools/upgrade/v2/phase1
install -d -m 700 /data/dts-upgrade-work
cp "$DTS_UPGRADE/00-settings.sh" /data/dts-upgrade-work/site-settings.sh
chmod 600 /data/dts-upgrade-work/site-settings.sh
export DTS_V2_SETTINGS=/data/dts-upgrade-work/site-settings.sh
vi "$DTS_V2_SETTINGS"
```

必须核对/修改以下设置，模板不填密码：

| 变量 | 现场含义 |
| --- | --- |
| `DTS_DEPLOY_ROOT` | 已正式部署的新版本目录，本次 `/data/dts-stack` |
| `DTS_PROJECT` | 实际 Compose 项目名，本次 `dts-stack` |
| `DTS_COMPOSE_FILES` | 部署目录内正式 Compose 文件列表，含实际使用的 override，顺序须一致 |
| `DTS_PG_CONTAINER` | 实际 PG 容器名，不能凭模板猜测 |
| `DTS_PG_ROOT` | PG 挂载根目录，本次 `services/dts-pg/data` |
| `DTS_PG_SUBDIR` | 真正 PGDATA 的相对目录，本次 `pgdata` |
| `DTS_PG_LOG_DIR` | PG 独立日志挂载，本次 `logs/postgresql` |
| `DTS_EXPECTED_PG_IMAGE_ID` | 旧数据来源 PG 的实际 `.Image`，完整 `sha256:...`，不能填 tag |
| `DTS_WORK_ROOT` | 本次维护唯一目录，例如 `/data/dts-upgrade-work/v223-startup-20261020-01`，整个过程固定 |
| `DTS_ONE_SHOT_SERVICES` | 正式配置中的初始化服务；当前为模板中的 3 个 |
| `DTS_HEALTH_TIMEOUT` | 容器健康等待秒数，较慢设备可适当增大 |

镜像 ID 和项目名的只读查询示例（把容器名换成实际值）；旧机 PG ID 从旧机容器或既有冷备回执取得，需与目标一致：

```bash
docker ps -a --format '{{.Names}} {{.Status}}'
docker inspect dts-stack_dts-pg_1 --format '{{.Image}}'
docker inspect dts-stack_dts-pg_1 --format '{{index .Config.Labels "com.docker.compose.project"}}'
```

如果先前 `down` 已删除容器，01 无法以容器盘点。核对正式配置、项目名及全部镜像已离线装载后，可在部署目录按实际文件列表执行 **`docker-compose -p dts-stack --project-directory /data/dts-stack -f /data/dts-stack/docker-compose.legacy.yml create --no-build`**，只创建容器，不启动；Compose V2 将命令首项换为 `docker compose`。不要重新 init。现场有 override 时必须加入相同 `-f`。

不要把工具包内的模板直接当已填写设置使用。设置文件属于操作员脚本，可以 source；产品 `.env` 不能 source/eval。设置和备份放部署目录外，保留为 root 私有文件，不提交凭据到 Git。

## 2. 按顺序执行第一阶段

每步成功后再执行下一步。修改操作显式传 `--yes`；失败即停，先用 90 诊断，不连续粘贴成一键启动。01、02 会生成新目录；已有结果不能覆盖重跑，保留原维护目录查明原因。

### 01：只读盘点与兼容性检查

```bash
bash "$DTS_UPGRADE/01-check-environment.sh"
```

检查 PG 实际 ID/ARM64/主版本、挂载、Compose 项目，记录数值属主和权限。盘点包括当前容器实际镜像，以及正式 `imgversion.conf` 中的 dbt/Airflow/Addax 运行镜像。存在同 tag 不同实际 ID 时拒绝继续，不能跳过或临时改 tag。

检查输出的磁盘空间：须容纳镜像归档、完整 PG 冷备、现场文件备份及恢复时另一个 PG 副本。备份与部署在同一磁盘不能抵御整盘故障，需要另存到外部介质。

### 02：备份当前实际镜像

```bash
bash "$DTS_UPGRADE/02-backup-images.sh" --yes
```

备份位于 `DTS_WORK_ROOT/inventory/images/`，含 DTS、PG 及盘点到的公共组件，保存实际 Image ID、原引用和校验和。固定的 `:1.0.0` 不能区分构建，必须以本次 ID 和归档为准。脚本执行归档与校验，**没有在这一步实际恢复加载**。

这里保存的是**当前新环境**的镜像。若旧 06patch 的 `:1.0.0` 已被覆盖且无旧镜像归档，本步骤不能找回它。后续不要自行改名或追加版本后缀；正式名称仍以各分支已提交的 `imgversion.conf` 为准。

### 03：停全部服务，冷备当前状态

```bash
bash "$DTS_UPGRADE/03-stop-and-backup.sh" --yes
```

执行 Compose stop，确认目标及相关挂载不再使用。将当前已经拷入的 PG 冷备到 `DTS_WORK_ROOT/backup/pg/`，进行独立副本、数值权限及全量 SHA256 检查，生成复制回执。**不会把旧 PG 再拷到部署目录。**

同时备份当前 `.env`、config、data、证书、已存在的 vendor/drivers/upload、dbt profiles 和 Airflow config/dags 等现场文件。此处保留配置用于本轮恢复，不执行旧 `.env` 或 MDM 配置合并。Kafka、ES 及其他命名卷不做迁移或删除；容器启动不能等同于这些数据已完成备份。

如果报告 postmaster.pid、在线使用、符号链接/外部表空间或子挂载等异常，停止核对来源和布局，不删除 pid、不覆盖目标绕过检查。

### 04：修复 PG 数据和日志权限

```bash
bash "$DTS_UPGRADE/04-fix-pg-permissions.sh" --yes
```

脚本使用**已核对的 PG 镜像 ID**，启动一个无网络、无数据挂载的短命令容器读取 `postgres` 的数值 UID/GID，然后仅修复：

- `services/dts-pg/data` 及其内部数据属主；挂载根和 `pgdata` 权限设为 700。
- 独立 `logs/postgresql` 属主；日志目录权限设为 750。

本次镜像实际 postgres 为 `999:999`，脚本动态读取，不写死。宿主显示 `systemd-coredump` 等用户名只是同一数值 UID 的宿主名称映射，判断依据是 UID/GID；root 启动 Docker 不代表 PG 进程以 root 运行。先前 `chown -R root .` 会破坏容器内非 root 用户访问，因此不能再次对整个部署目录执行。

脚本比较本次修改前后全部数据文件内容，并记录权限结果。不会递归改所有组件、不会 chmod 777。当前为普通 rootful Docker；userns/rootless、其他 PGDATA 布局需另行核对，脚本会拒绝。

### 05：只启动 PostgreSQL

```bash
bash "$DTS_UPGRADE/05-start-postgres.sh" --yes
```

使用正式 Compose、禁止 build、只重建 PG 容器，等待 pg_isready，再执行容器内实际 SQL 连接检查，验证运行 Image ID。此处使用本地数据库连接，不代表已经验证所有服务的 TCP 密码和业务账号。

### 06：暂停后台执行，隔离启动影响

```bash
bash "$DTS_UPGRADE/06-freeze-background-jobs.sh" --yes
```

仅允许 PG 运行。记录现有 DAG 状态；检测到活动任务/运行则停止处理。通过正式 Airflow CLI 暂停现有 DAG，把当前 `.env` 中唯一的 `DTS_MDM_GATEWAY_ENABLED` 设置为 false，其他内容保留。该配置修改有 03 的备份，不涉及 MDM 数据迁移。

上游回调、自动化调用和平台业务入口仍须保持维护冻结；暂停现有 DAG 不能阻止外部新增/手动触发任务。本阶段不恢复生产调度。

### 07：启动全部正式服务

```bash
bash "$DTS_UPGRADE/07-start-all-containers.sh" --yes
```

先确认镜像引用仍指向 01 的实际 ID，再使用正式 Compose `up -d --no-build`。必须已经有完整离线镜像；缺少镜像时停止，从正式交付包恢复。Compose 返回成功不等于全部容器健康。

### 08：验证全部容器状态

```bash
bash "$DTS_UPGRADE/08-verify-all-containers.sh"
```

成功条件：清单内常驻容器 running，定义 healthcheck 的均 healthy，3 个初始化服务 exited/0；项目、挂载及实际镜像 ID 与启动前盘点一致。生成 `DTS_WORK_ROOT/runtime-after.tsv`。初始化容器不需要保持 running。

这只是第一阶段通过，不代表业务数据正确或大屏/用户验收完成。MDM 自动同步与现有 DAG 保持暂停；业务数据对账、旧配置及密钥合并、大屏播放/编辑和用户权限验证属于第二阶段，不在本手册自动执行。

## 3. 失败定位与恢复

| 现象 | 先执行 | 下一步 |
| --- | --- | --- |
| PG `permission denied` | `90-diagnose-service.sh dts-pg` | 核对实际挂载和数值属主；用 91 停全体后，已完成冷备时才重跑 04、05 |
| PG 版本/镜像 ID 不一致，或缺镜像 | `90-diagnose-service.sh dts-pg` | 不初始化数据；核对正式包与 02 归档，可用 92 恢复本轮镜像 |
| Keycloak `password authentication failed` | `90-diagnose-service.sh dts-keycloak` | PG 已可连接通常说明是角色/密码与当前配置不一致；增加启动等待不能修复，先核对旧环境配置，不重建用户库 |
| admin/platform 等数据库认证失败 | 对应 service 的 90 | 核对 JDBC 指向、数据库角色及站点密钥；不盲目改密码或覆盖整个 `.env` |
| 应用 Liquibase/旧表结构失败 | 对应 service 的 90，然后 91 | 保存日志，停止；第二阶段处理兼容性，不删除业务表/修改变更记录绕过 |
| Airflow 初始化失败/调度器重启 | 90 检查 `dts-airflow-init`、webserver、scheduler | 查 PG 连接、元数据升级日志及实际配置；不清空 airflow 库 |
| 其他容器读写目录失败 | 对应 service 的 90 | 根据该镜像实际用户和挂载逐项制定修复，不照抄 postgres 的 UID |

90 收集实际状态、退出码、镜像 ID/架构/默认用户、挂载数值权限，以及受限保存的 inspect 和日志；完整记录可能含凭据，不贴入 Git。表中仅写脚本名，实际运行命令如下：

```bash
bash "$DTS_UPGRADE/90-diagnose-service.sh" dts-pg
bash "$DTS_UPGRADE/91-stop-services.sh" --yes
```

**92：只恢复本轮备份的镜像**，先停当前项目，再校验/加载 02 的归档并恢复原引用，不自动启动：

```bash
bash "$DTS_UPGRADE/92-restore-current-images.sh" --yes
```

**93：恢复本轮修复前状态**，校验 03 冷备、恢复 02 镜像、当前旧库副本及备份现场文件；失败 PG 和配置改名保留，不直接删除，不自动启动：

```bash
bash "$DTS_UPGRADE/93-restore-pre-repair-state.sh" --yes
```

93 恢复的是“旧 PG 已拷入、尚未修复”的状态，可能仍含原来的错误权限或密码。它不是拷库前的新库，也不是完整降级到 06patch。恢复后另建维护目录重新盘点，不复用已有完成标记。完整回退 06patch 需要配套旧镜像、旧配置/密钥和升级前 PG 冷备，不能把旧应用直接接入已经升级的新库。

脚本不删除 Kafka/ES 命名卷，不执行 `down -v`、镜像 prune 或数据目录清空。所有备份、回执、受限日志应保留到第二阶段完成。

## 4. 本版验证范围

验证结果和限制见 [TEST-REPORT.md](TEST-REPORT.md)。源码与附件的校验通过后，仍应按现场维护窗口执行并保存每一步回执；不能把当前环境的只读健康状态当作这组新脚本已完整现场演练。
