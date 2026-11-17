# F2/F3 接缝修复全量同 SHA 鲲鹏 ARM64 构建与运行包验证记录（2026-11-17）

- **受测与构建源码 SHA**：`3dd535b48f80c9cd8cba9e5b46bb1763ea97a759`（分支 `v2.2.4`，构建前后本机与 84.99 `/opt/prod/s10/v2.2.4` 工作区均干净）。
- **构建批次时间戳**：`20261117132314`
- **正式构建清单**：`/opt/prod/s10/v2.2.4/builds/legacy-dist/build-manifest-20261117132314.conf`（SHA256: `a00f698e7770e846bfeb13d5d7a21926bec80a38f98d49151be3f0a74f3a008e`）
- **完整机器核验数据**：[verification.json](verification.json)

## 1. 全量 10 项同 SHA 鲲鹏（`linux/arm64`）镜像核对

执行入口：

```sh
DTS_BUILD_EXPECTED_SHA=3dd535b48f80c9cd8cba9e5b46bb1763ea97a759 \
DTS_BUILD_TIMESTAMP=20261117132314 \
bash builds/dts-build.sh -all --legacy --no-save
```

| `imgversion.conf` 键 | 正式镜像标签 | ARM64 镜像 ID 前缀 | `org.opencontainers.image.revision` | 结果 |
| --- | --- | --- | --- | --- |
| `IMAGE_DTS_ADMIN` | `dts-admin:1.0.0` | `cb4d4887e217` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |
| `IMAGE_DTS_PLATFORM` | `dts-platform:1.0.0` | `f1e169fb4d6e` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |
| `IMAGE_DTS_INGESTION` | `dts-ingestion:1.0.0` | `91881b21b665` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |
| `IMAGE_DTS_DATASERVICE` | `dts-dataservice:1.0.0` | `d4a76635201a` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |
| `IMAGE_DTS_ANALYTICS` | `dts-analytics:1.0.0` | `281827df554c` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |
| `IMAGE_DTS_ADMIN_WEBAPP` | `dts-admin-webapp:1.0.0` | `e4bbf6e4ec98` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |
| `IMAGE_DTS_PLATFORM_WEBAPP` | `dts-platform-webapp:1.0.0` | `b5922c3b7eaf` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |
| `IMAGE_AIRFLOW` | `dts-airflow-om:2.9.3-om` | `d9fbb1ba1635` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |
| `IMAGE_DBT` | `dts-dbt:1.10.0` | `beef0a369421` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |
| `IMAGE_ADDAX` | `dts-addax:6.0.8` | `8e8c94da0f4c` | `3dd535b48f80c9cd8cba9e5b46bb1763ea97a759` | PASS |

- 31 项交付契约检查与离线依赖校验（`en_core_web_md`、`addax-6.0.8.tar.gz`）在正式构建前置阶段全部通过。
- 直接从镜像 `/app/app.jar` 提取核验：
  - `dts-ingestion.jar`（SHA256 `9948f87d38edd006f624983a5555baddebbc158bcd35dbd2f69f35e9ad2acb6e`）包含 `_dts_task_id` 建表/补列逻辑及 `SOURCE_MANAGED` 目标解析。
  - `dts-platform.jar`（SHA256 `6ceaea326bb03248539f7add34446b3e39bcbab1082c3a2fa1b7440767a9d23b`）包含调用方身份头透传、`MODEL_RUN_INPUT_MULTI_TABLE_UNSUPPORTED`、`terminalAudited` 单次终态审计及 6 处 `CONCURRENTLY` 无效索引自愈 SQL。
- 构建前 10 个旧镜像 ID 及运行容器引用已完整记录在 `verification.json` 的 `preBuildRollbackImageIds` 中作为回滚依据，未使用配置外自定义 tag。

## 2. 运行文件包与只读升级预览

```sh
DTS_BUILD_EXPECTED_SHA=3dd535b48f80c9cd8cba9e5b46bb1763ea97a759 \
DTS_BUILD_TIMESTAMP=20261117132314 \
bash builds/dts-build.sh --pack --legacy --no-images --output /tmp/dts-runtime-3dd535b48.tar.gz
```

- 运行文件包：`/tmp/dts-runtime-3dd535b48.tar.gz`（`101584003` 字节，SHA256 `4d1841b3cfe6fcf7f155282640b7c547ec582e479da2a559f218987add84fbfb`，不含镜像 tar，完整离线镜像导出包为 `NOT_RUN`）。
- 只读升级预览：`/tmp/dts-upgrade-plan-3dd535b48/report.html`（PostgreSQL 17→17 兼容检查通过，`risk-list.txt` 为空，Airflow 运行时模块 `dbt_task_factory.py` 与 `ingestion_operator.py` 标记为 `BACKUP_AND_UPDATE`，现场定制模型与配置标记为 `KEEP_SITE`）。

## 3. 部署与验收边界

- **容器部署**：`NOT_RUN`。84.99 `/data/dts-stack` 未执行 `apply`、`init` 或容器重启，构建前后 21 个运行容器 ID 与镜像引用完全未变。
- **真实页面与整栈业务验收**：`NOT_RUN`（须待用户确认升级 `/data/dts-stack` 后执行）。
