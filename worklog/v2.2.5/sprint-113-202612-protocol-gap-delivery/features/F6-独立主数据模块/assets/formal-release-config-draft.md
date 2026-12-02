# V225-F6 正式发布配置草案（待用户确认后方可合入正式 `imgversion.conf` 与部署配置）

> [!IMPORTANT]
> 遵循仓库 `AGENTS.md` 镜像与部署红线：**本轮未修改仓库根 `imgversion.conf`、`docker-compose-app.yml`、`source/pom.xml`、`builds/dts-build.sh` 或任何初始化/升级脚本**。以下为经核对的精确草案补丁，须经用户确认后再正式合入并在 `116.204.84.99`（ARM64）执行正式构建、打包与升级演练。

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

## 3. `docker-compose-app.yml` 草案片段（独立容器与库 `dts_mdm`，仅依赖 `dts-pg`）

```yaml
  dts-mdm:
    # V225-F6 (M-1): standalone organization & personnel master data service.
    # Owns dts_mdm database only; downtime never blocks other services from starting.
    image: ${IMAGE_DTS_MDM:?Set IMAGE_DTS_MDM from imgversion.conf}
    container_name: dts-mdm
    restart: unless-stopped
    depends_on:
      dts-pg:
        condition: service_healthy
        required: true
    mem_limit: ${MDM_MEM_LIMIT:-512m}
    environment:
      TZ: ${TZ:-Asia/Shanghai}
      SERVER_PORT: 8089
      LOG_ROOT: /logs
      SPRING_DATASOURCE_URL: jdbc:postgresql://dts-pg:5432/${PG_DB_MDM:-dts_mdm}
      SPRING_DATASOURCE_USERNAME: ${PG_USER_MDM:-dts_mdm}
      SPRING_DATASOURCE_PASSWORD: ${PG_PWD_MDM:?Set PG_PWD_MDM for dts-mdm}
      DTS_MDM_TOKEN_DATASERVICE: ${DTS_MDM_TOKEN_DATASERVICE:-}
      DTS_MDM_TOKEN_ADMIN: ${DTS_MDM_TOKEN_ADMIN:-}
      DTS_MDM_TOKEN_PLATFORM: ${DTS_MDM_TOKEN_PLATFORM:-}
      DTS_MDM_TOKEN_ANALYTICS: ${DTS_MDM_TOKEN_ANALYTICS:-}
      DTS_MDM_TOKEN_INGESTION: ${DTS_MDM_TOKEN_INGESTION:-}
      DTS_MDM_TOKEN_CLI: ${DTS_MDM_TOKEN_CLI:-}
    healthcheck:
      interval: 10s
      retries: 60
      start_period: 60s
      timeout: 10s
      test:
        - CMD-SHELL
        - curl -fsS http://127.0.0.1:8089/management/health >/dev/null 2>&1
    volumes:
      - ./logs/dts-mdm:/logs/dts-mdm:z
    security_opt:
      - seccomp=unconfined
    networks:
      - dts-core
```

同时，在 `dts-dataservice` 服务的 `environment` 中新增可选开关（默认空值，不破坏既有行为）：

```diff
       DTS_ADMIN_BASE_URL: ${DTS_DATASERVICE_ADMIN_BASE_URL:-http://dts-admin:8081}
       DTS_DATASERVICE_TO_ADMIN_TOKEN: ${DTS_DATASERVICE_TO_ADMIN_TOKEN:?Set DTS_DATASERVICE_TO_ADMIN_TOKEN for the open-MDM export and audit}
+      # V225-F6 optional switchover: set DTS_MDM_BASE_URL=http://dts-mdm:8089 after shadow parity passes
+      DTS_MDM_BASE_URL: ${DTS_MDM_BASE_URL:-}
+      DTS_MDM_SERVICE_TOKEN: ${DTS_MDM_TOKEN_DATASERVICE:-}
```

## 4. `builds/dts-mdm/Dockerfile` 草案（参照 `builds/dts-dataservice/Dockerfile`）

与 `builds/dts-dataservice/Dockerfile` 保持同构多阶段构建（`maven:3.9.9-eclipse-temurin-21` 编译 `-pl dts-mdm -am package` 或离线复用 `builds/dts-mdm/dts-mdm.jar`，运行期基于 `${RUNTIME_BASE_IMAGE:-eclipse-temurin:21-jre}`，`EXPOSE 8089`，`ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]`）。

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

升级脚本步骤顺序：
1. 创建/确认 `dts_mdm` 库与角色（不影响既有 `dts_admin` 数据）。
2. 启动 `dts-mdm` 容器并等待 `/management/health` 返回 `UP`（Liquibase 自动建表）。
3. 运维窗口内执行 `bin/dts-mdm-migrate.sh import --dry-run` → `import` → `reconcile`；任一步返回非 0 退出码则中止切换，不切换 `DTS_MDM_BASE_URL`。
4. 升级回退时仅需停止 `dts-mdm` 并清空 `DTS_MDM_BASE_URL`，即可恢复旧版本；如需清理已迁移行且保留业务改动，执行 `bin/dts-mdm-migrate.sh rollback --batch-id <id>`。
