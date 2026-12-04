# V225-F6 正式发布配置草案（待用户确认后方可合入正式 `imgversion.conf` 与基础部署配置）

> [!NOTE]
> **2026-12-04 更新（已合入，本草案仅作历史记录）**：经用户确认，`dts-mdm` 与 `dts-admin`、`dts-dataservice` 同样处理：`IMAGE_DTS_MDM=dts-mdm:1.0.0` 已写入 `imgversion.conf`，并纳入 `source/pom.xml`、`builds/dts-build.sh`、`docker-compose-app.yml`、`docker-compose.legacy.yml`、`init.sh` 与 `bin/dts-upgrade-lite`；`builds/dts-mdm/Dockerfile{,.offline}` 改为与 `dts-dataservice` 相同的写法；叠加编排 `docker-compose.mdm.yml` 已删除。下文第 3、5 节的叠加与手工建库步骤不再适用，以 [部署手册 §5.2](../../../../../../docs/delivery-v2.2.5/03-deployment-ops-backup-and-migration.md) 为准。

> [!IMPORTANT]
> 遵循仓库 `AGENTS.md` 镜像与部署红线：**本轮未修改仓库根 `imgversion.conf`、`docker-compose-app.yml`、`source/pom.xml`、`builds/dts-build.sh` 或任何初始化/升级脚本**。
> 独立的构建脚本与可选叠加编排已就绪于 `builds/dts-mdm/`（`Dockerfile`、`Dockerfile.offline`）及仓库根目录 `docker-compose.mdm.yml`（fail-closed，未声明 `IMAGE_DTS_MDM` 时拒绝解析）。以下正式发布合入补丁须经用户确认后再合入基础文件，并在旧鲲鹏服务器 `116.204.25.38`（ARM64，编译同步目录 `/opt/s10-stack/v2.2.5`，纯部署目录 `/data/dts-stack`）执行正式构建、打包与升级演练。

---

## 1. `imgversion.conf` 草案补丁

```diff
 IMAGE_DTS_INGESTION=dts-ingestion:1.0.0
 IMAGE_DTS_DATASERVICE=dts-dataservice:1.0.0
+IMAGE_DTS_MDM=dts-mdm:1.0.0
 IMAGE_DTS_ADMIN_WEBAPP=dts-admin-webapp:1.0.0
```

## 2. `source/pom.xml` 草案补丁

```diff
     <modules>
         <module>dts-common</module>
         <module>dts-platform</module>
         <module>dts-ingestion</module>
         <module>dts-admin</module>
         <module>dts-analytics</module>
         <module>dts-dataservice</module>
+        <module>dts-mdm</module>
     </modules>
```

## 3. 可选独立编排 `docker-compose.mdm.yml` 与基础 `docker-compose-app.yml` 对齐说明

独立可选编排文件已落盘于仓库根目录 **`docker-compose.mdm.yml`**，无需改动 `docker-compose-app.yml` 即可通过叠加方式启用或校验：

```bash
# 1) 校验配置（必须从正式 imgversion.conf / .env 提供 IMAGE_DTS_MDM，未设置则 fail-closed 报错）
IMAGE_DTS_MDM=dts-mdm:1.0.0 PG_PWD_MDM='<secret>' \
  docker compose -f docker-compose-app.yml -f docker-compose.mdm.yml config

# 2) 影子启动 dts-mdm 进行迁移与对账（DTS_MDM_BASE_URL 保持留空，不影响既有 dts-admin 拉取）
docker compose -f docker-compose-app.yml -f docker-compose.mdm.yml up -d dts-mdm

# 3) 对账通过后在 .env 设置 DTS_MDM_BASE_URL=http://dts-mdm:8089 与 DTS_MDM_TOKEN_DATASERVICE，切换消费端
docker compose -f docker-compose-app.yml -f docker-compose.mdm.yml up -d dts-mdm dts-dataservice
```

`docker-compose.mdm.yml` 核心约束（后续如合入 `docker-compose-app.yml` 保持逐项一致）：
- `dts-mdm` 镜像严格使用 `${IMAGE_DTS_MDM:?IMAGE_DTS_MDM must be declared in imgversion.conf}`（fail-closed）；
- 仅依赖 `dts-pg`（`condition: service_healthy`），拥有独立库 `dts_mdm`，零跨库/零反向耦合；
- 以非 root 用户 `dts`（UID/GID `10001:10001`）运行，宿主机 `./logs/dts-mdm` 目录需确保 `10001:10001` 可写；
- `dts-dataservice` 仅注入可选环境变量（不添加 `depends_on: dts-mdm`，确保 `dts-mdm` 停机不阻塞 `dts-dataservice` 启动与离线快照服务）：

```yaml
  dts-dataservice:
    environment:
      # V225-F6 optional State-Pull switchover:
      # 留空保持从 dts-admin 拉取；迁移对账通过后设为 http://dts-mdm:8089
      DTS_MDM_BASE_URL: ${DTS_MDM_BASE_URL:-}
      DTS_MDM_SERVICE_NAME: ${DTS_MDM_SERVICE_NAME:-dts-dataservice}
      DTS_MDM_SERVICE_TOKEN: ${DTS_MDM_SERVICE_TOKEN:-${DTS_MDM_TOKEN_DATASERVICE:-}}
```

## 4. 独立镜像构建模板 `builds/dts-mdm/`

以下两个 Dockerfile 已参照 `builds/dts-dataservice/` 落盘，支持在 `116.204.25.38`（`/opt/s10-stack/v2.2.5`，`linux/arm64`）及离线环境独立构建：

- **`builds/dts-mdm/Dockerfile`**：多阶段构建（`maven:3.9.9-eclipse-temurin-21` 编译 `dts-mdm` 或离线复用 `builds/dts-mdm/dts-mdm.jar` → 运行期 `${RUNTIME_BASE_IMAGE:-eclipse-temurin:21-jre}`），以非 root 系统用户 `dts`（`10001:10001`）运行，暴露 `8089`，内置 `HEALTHCHECK` 探测 `/management/health`，零硬编码凭据。
- **`builds/dts-mdm/Dockerfile.offline`**：纯离线运行期镜像（零 `apt` 访问，基于 `eclipse-temurin:21.0.9_10-jre-noble`），复用预构建产物 `builds/dts-mdm/dts-mdm.jar`，同样以非 root 用户 `dts`（`10001:10001`）运行并内置 `/management/health` 健康检查。

> 正式构建仍须待 `IMAGE_DTS_MDM` 合入仓库根 `imgversion.conf` 后，在 `116.204.25.38` 的 `/opt/s10-stack/v2.2.5` 干净工作区通过仓库正式构建入口产出并校验 SHA/镜像 ID，严禁手写未声明标签。

## 5. 初始化建库与升级入口草案

在 `init.sh` / PostgreSQL 初始化 SQL 及 `bin/dts-upgrade-lite` 中追加幂等建库与建用户逻辑：

```sql
DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'dts_mdm') THEN
    CREATE ROLE dts_mdm LOGIN PASSWORD :'PG_PWD_MDM';
  END IF;
END $$;

SELECT 'CREATE DATABASE dts_mdm OWNER dts_mdm'
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = 'dts_mdm')\gexec
```

升级脚本步骤顺序（目标部署目录 `/data/dts-stack`）：
1. 创建/确认 `dts_mdm` 库与角色（不影响既有 `dts_admin` 数据），并准备日志目录权限（`mkdir -p ./logs/dts-mdm && chown -R 10001:10001 ./logs/dts-mdm`）。
2. 通过 `docker-compose.mdm.yml` 影子启动 `dts-mdm` 容器并等待 `/management/health` 返回 `UP`（Liquibase 自动建表）。
3. 运维窗口内执行 `bin/dts-mdm-migrate.sh import --dry-run` → `import` → `reconcile`；任一步返回非 0 退出码则中止切换，不切换 `DTS_MDM_BASE_URL`。
4. 对账通过后在 `.env` 配置 `DTS_MDM_BASE_URL=http://dts-mdm:8089`、`DTS_MDM_SERVICE_NAME=dts-dataservice`、`DTS_MDM_SERVICE_TOKEN`（或 `DTS_MDM_TOKEN_DATASERVICE`）并重建 `dts-dataservice` 完成切换。
5. 升级回退时仅需停止 `dts-mdm` 并清空 `DTS_MDM_BASE_URL`，即可恢复从 `dts-admin` 拉取；如需清理已迁移行且保留业务改动，执行 `bin/dts-mdm-migrate.sh rollback --batch-id <id>`。
