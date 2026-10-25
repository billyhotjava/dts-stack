# F2/T13 与 S10DC-193 发布记录（2026-10-25，84.99）

用户 2026-10-25 要求提交并推送，然后重建容器并重新部署。范围确认为 analytics + admin，沿用方案 1：只换镜像。

## 1. 源码与测试

- 源码：`8f5438245c9965c94107e9b30895aa4293a5976a`，分支 `v2.2.3`，已推送；构建时工作区干净，且与 origin 一致。
  - 构建前，另一个会话遗留的 F3 规划文档已按用户确认原样提交（`8f5438245` 本身）。
- 和 84.99 当前镜像的源码标签相比，只有两个服务的代码有变化，所以只重建这两个：
  - analytics：`97c295a40` 之后有 T13 `7f55cd172`；
  - admin：`b0fda4006` 之后有 S10DC-193 `e8f5bf5bd`。
  - platform、ingestion、两个 webapp、dbt/airflow 的代码都没变。
- 同一 SHA 复测，在 Maven 容器中执行：
  - analytics：`DataLakeDatabaseInitializerTest`、`DataLakeInitializationRetryTest`、`PlatformAnalyticsDatabaseRegistrationServiceTest`、`PlatformAnalyticsLegacyBindingTransactionTest`，共 17 项通过；
  - admin：S10DC-193 记录列出的 8 个菜单迁移/种子测试类，共 44 项通过（Testcontainers PG 17.4）。
- T14–T16（`1d69c2fe6`、`a58416636`、`8847bf178`）只是 v3 工具目录里的脚本，不进镜像。

## 2. 正式构建与交付包

- 入口：`DTS_BUILD_EXPECTED_SHA=<SHA> bash builds/dts-build.sh --image dts-analytics dts-admin --legacy --opmanager-output <发布目录>/dts-opmanager-upgrade.tar.gz`
- 发布目录：`/data/dts-releases/s107-f2-t13-20261025-162241`
  - 交付包：`dts-opmanager-upgrade.tar.gz`，674M；
  - 旧镜像备份：`backup/analytics-before.tar`、`backup/admin-before.tar`；
  - 其他：`build.log`、`evidence/`、`RELEASE-RESULT.md`、`SHA256SUMS`（16 个文件，校验通过）。
- 镜像：arm64，源码标签为上述 SHA，从包内重新加载后 ID 一致。

| 镜像 | 部署前 | 部署后 |
|---|---|---|
| `dts-analytics:1.0.0` | `sha256:e8cf9e889996…`（`97c295a40`） | `sha256:48e801688fc8eaa49ca36815f48b3f8245679bbb9f14a38ffb82ea392e46d5b1` |
| `dts-admin:1.0.0` | `sha256:0898882f211d…`（`b0fda4006`） | `sha256:54fce802875dc410aef86864158c492d35bcc311cf92417bf9ab46c20d2eeba4` |

- 本次没有打 `dts-upgrade-v3.tar.gz`。这个工具包只用于把升级脚本和 PJM 重建脚本带到现场，重建容器用不到它。

## 3. 容器部署

- 在 `/data/dts-stack` 执行：`docker-compose -p dts-stack -f docker-compose.legacy.yml up -d --no-deps --no-build --force-recreate dts-analytics dts-admin`。
- 结果：
  - 16:50:53 开始，35 秒内两者均 healthy，重启次数 0；
  - 其他容器的 ID 与镜像引用不变；
  - `.env`、`docker-compose.legacy.yml`、`imgversion.conf` 的 SHA256 前后一致；
  - 未运行 init。

## 4. 部署后核对（只读）

| 项 | 部署前 | 部署后 |
|---|---|---|
| analytics `/api/health` | 200 | 200 |
| admin `/management/health` | UP | UP |
| T13：`dts_analytics.analytics_database` | 仅 id=1“数据仓库 (biadmin)”，`tenant_id` 空，只有 `platformDataSourceId` | 仍为 id=1、1 行；“数据湖 (数仓)”，`tenant_id=default`，`platform_data_source_id=a0000000-…0001`，`source=data-lake` |
| T13 日志 | — | `Source registration ready attempt=1`，元数据同步完成，无 ERROR |
| S10DC-193：changeset | 未执行 | `20261024-01-retire-legacy-bi-metrics-menu` EXECUTED（16:51:06） |
| S10DC-193：`portal_menu` 1052–1056 | `deleted=f` | `deleted=t`，`last_modified_by=20261024-retire-legacy-bi-metrics-menu` |
| `dts_admin.databasechangeloglock` | — | 无锁 |

证据文件在发布目录的 `evidence/` 下：
- `verify-after.txt`、`logs-after.txt`；
- `containers-before.txt`、`containers-after.txt`；
- `deploy-config-before.sha256`、`images-after-load.txt`。

## 5. 未执行

- 真实页面验收：
  - S10DC-193：菜单树不再出现 5 个旧入口；新版原子指标、模型工作台、建模概览可用；旧深链接能兼容跳转；用 xiezm 在 Chrome 95 上回归；
  - TC90：绑定该数据库的大屏与卡片照常查询。
- PJM 重建完整演练（TC87–TC89、TC91）。其中 retire 会删除 84.99 上 10 张旧 ODS 表和 6 个视图，执行前需要用户确认。
- 现场交付。

## 6. 回退

```bash
cd /data/dts-stack
R=/data/dts-releases/s107-f2-t13-20261025-162241
docker load -i $R/backup/analytics-before.tar   # dts-analytics:1.0.0 -> sha256:e8cf9e889996…
docker load -i $R/backup/admin-before.tar       # dts-admin:1.0.0     -> sha256:0898882f211d…
docker-compose -p dts-stack -f docker-compose.legacy.yml up -d --no-deps --no-build --force-recreate dts-analytics dts-admin
```

- 菜单数据不会随镜像回退。需要时执行该 changeset 的正式 Liquibase rollback：只恢复本次 actor 标记、且之后没有被他人修改的行。
- 镜像回退也不会撤销 T13 的接管，id=1 这一行保持接管后的状态。
