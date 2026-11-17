# Sprint-110 发布计划（G3）

## 改动了什么

| 服务 | 变化 |
|---|---|
| dts-dataservice | 新服务，新镜像 `dts-dataservice:1.0.0`，独立库 `dts_dataservice` |
| dts-admin | 内部导出接口、审计分类登记（Liquibase `20261116_02`）、接收 dataservice 审计；审计时间改为保留推送方给出的时间 |
| dts-platform | forward-auth 识别 `/dataservice/api` |
| dts-platform-webapp | 访问令牌页新增"外部应用"页签（所级管理员可见） |
| compose | 新增 `dts-dataservice` 服务段；`dts-admin` 新增环境变量和内部接口拦截路由；`dts-pg` 新增建库变量 |
| .env | 新增 `IMAGE_DTS_DATASERVICE`、`PG_DB/USER/PWD_DATASERVICE`、`DTS_DATASERVICE_TO_ADMIN_TOKEN` |

1107（v2.2.3）到 v2.2.4 的 compose 差异只有上面这些；内部接口拦截复用的中间件 `audit-ingest-public-deny` 在 1107 已存在。

## 正式升级工具的缺口

`dts-upgrade-lite apply` 会加载镜像、更新 `IMAGE_*`、同步运行时文件，但以下几步**不会做**，现场又不能运行 `init.sh`，需要手工补：

1. 不覆盖现场 compose（只出差异报告），新服务段要手工合入；
2. 不生成 `PG_PWD_DATASERVICE` 和 `DTS_DATASERVICE_TO_ADMIN_TOKEN`（包内只有 `.env.template`）；
3. 不建 `dts_dataservice` 库和角色。

是否把这三步做进升级工具，待确认。

## 升级步骤（现场，不运行 init.sh）

```bash
cd /data/dts-stack
F=docker-compose.legacy.yml      # 按现场实际
P=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}' $(docker ps -qf name=dts-admin))
TS=$(date +%Y%m%d%H%M%S)
```

1. **准备**：校验交付包 sha256；确认 `HOST_API` 域名第三方可解析、证书覆盖、443 对第三方开放。
2. **备份和回滚标签**（必须在加载新镜像前，新旧镜像标签相同）：
   ```bash
   for f in $F .env imgversion.conf; do cp -p $f $f.bak-$TS; done
   for s in dts-admin dts-platform dts-platform-webapp; do docker tag $s:1.0.0 $s:rollback-$TS; done
   ```
3. **常规升级**：`dts-upgrade-lite apply`（报告"compose 与新包不同"属预期）。
4. **补 .env**（先 `grep` 确认这几个键不存在）：
   ```bash
   cat >> .env <<EOF

   # dts-dataservice $TS
   PG_DB_DATASERVICE=dts_dataservice
   PG_USER_DATASERVICE=dts_dataservice
   PG_PWD_DATASERVICE=$(openssl rand -hex 24)
   DTS_DATASERVICE_TO_ADMIN_TOKEN=$(openssl rand -hex 32)
   EOF
   chmod 600 .env
   ```
   不用升级工具时，再加 `IMAGE_DTS_DATASERVICE=dts-dataservice:1.0.0`。
5. **更新 compose**：现场 compose 与 1107 包内一致时，直接换成新包的（权限 600）；现场改过时，手工合入 4 处：`dts-dataservice` 服务段、`dts-admin` 的 `DTS_DATASERVICE_TO_ADMIN_TOKEN`、`dts-admin` 的 `open-mdm-export-public-deny` 路由 6 行、`dts-pg` 的 `PG_*_DATASERVICE` 3 行。然后 `docker-compose -p $P -f $F config -q`。
6. **建库**（只建这一个角色和库，不改其他角色密码，可重复执行）：
   ```bash
   v() { grep "^$1=" .env | cut -d= -f2-; }
   PG=$(docker-compose -p $P -f $F ps -q dts-pg)
   docker exec -i $PG sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d postgres -v u="$1" -v pw="$2" -v db="$3"' \
     _ "$(v PG_USER_DATASERVICE)" "$(v PG_PWD_DATASERVICE)" "$(v PG_DB_DATASERVICE)" <<'SQL'
   SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'u', :'pw') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'u') \gexec
   SELECT format('CREATE DATABASE %I OWNER %I', :'db', :'u') WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db') \gexec
   SQL
   mkdir -p logs/dts-dataservice
   ```
7. **按顺序重建**（admin 要拿到新令牌，即使第 3 步重启过也要再重建；platform 健康后再起 webapp）：
   ```bash
   up() { docker-compose -p $P -f $F up -d --no-deps --force-recreate "$@"; }
   up dts-admin; up dts-platform; up dts-platform-webapp; up dts-dataservice   # 每步等 healthy
   ```

## 验证

- 4 个容器 healthy，重启次数 0；
- admin 库 `databasechangelog` 有 `20261116-02-dataservice-audit-catalog`；
- dataservice 日志出现 `event=mdm_sync_replaced`；首次同步前接口返回 503 属正常；
- `https://<HOST_API>/openapi/mdm/v1/ping` 返回 200；`https://<HOST_ADMIN_UI>/api/internal/open-mdm/v1/depts` 返回 403；
- 所级管理员（如所级数据管理员）登录后，数据服务中心 → 访问令牌 下能看到"外部应用"页签；部门角色和普通员工看不到。

## 回滚

1. 用了升级工具时，先 `dts-upgrade-lite rollback --backup-dir <备份目录>`；
2. `docker-compose -p $P -f $F rm -sf dts-dataservice`；
3. 把 3 个 `rollback-$TS` 标签打回 `1.0.0`，恢复 `*.bak-$TS` 的 compose、.env、imgversion，按第 7 步重建 admin、platform、webapp；
4. `dts_dataservice` 库可保留，不影响旧版本；admin 新增的审计分类数据对旧版无影响。

## 84.99 实际执行记录

见 `it/README.md`（2026-11-16，fe46140b3）：备份文件 `*.bak-20261116-s110`，回滚镜像 `*:rollback-20261116-*`。
