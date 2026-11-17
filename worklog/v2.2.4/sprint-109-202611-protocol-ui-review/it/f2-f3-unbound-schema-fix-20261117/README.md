# F2/F3 未绑定目标默认 Schema 解析与预览脱敏同步修复及 ARM64 构建验证（2026-11-17）

- **受测与构建源码 SHA**：`bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4`（叠加于 `42975e424`、`43224a1e6`、`5d3076eb7` 之上，分支 `v2.2.4`，本机与 84.99 `/opt/prod/s10/v2.2.4` 工作区均干净）。
- **构建批次时间戳**：`20261117152546`
- **正式构建清单**：`/opt/prod/s10/v2.2.4/builds/legacy-dist/build-manifest-20261117152546.conf`（SHA256: `c463283db21a83a2331e507f46aa70706a64dc58a14a67977d2c58994a766f04`）
- **完整机器核验数据**：[verification.json](verification.json)

## 1. 修复内容与本机 TDD 回归

1. **修复 F2 未绑定模型（`SOURCE_MANAGED`）数据库接入与 API 接入的 `schema == null` 阻断缺陷**：
   - `ApiRawLandingService` 与 `TargetTableProvisioner` 在调用生产注入的 `ModelTargetGuard` 前，对无显式 schema 前缀的 PostgreSQL 目标表统一按 `configuredSchema -> connection.getSchema() -> "public"` 解析实际物理 schema，消除真实运行态触发 `MODEL_INGESTION_TARGET_IDENTITY_REQUIRED` 的必现异常；非 PostgreSQL 目标上对已绑定 `modelTarget` 明确报 `MODEL_INGESTION_TARGET_POSTGRES_REQUIRED`，对未绑定目标按 `ManagedModelWriterGuard` 一致口径跳过 PostgreSQL 专属守卫。
2. **预览动态脱敏原子性收敛与主迁移属性对齐**：
   - `ModelNodePreviewService.get()` 将动态脱敏触发时的 `sourceRows` 清空、`badRows` 样本剥离、`rows` 掩码替换与 `masked=true` 状态翻转收拢至 `synchronized (handle)` 同步块内。
   - `master.xml` 为 `20261117_02_model_index_recovery.xml` 补齐 `relativeToChangelogFile="false"`。
3. **本机开发期验证（先 RED 后 GREEN）**：
   - 新增注入真实 `ModelTargetGuard` 的 `ApiRawLandingServiceTest` 与 `TargetTableProvisionerColumnResolutionTest` 用例，先复现 `MODEL_INGESTION_TARGET_IDENTITY_REQUIRED` 失败后再验证通过；
   - `dts-ingestion` 相关套件 **60 项全部通过**，`dts-platform` 相关单元与临时 `postgres:17.6` 迁移/估算集成测试 **27 项全部通过**，仓库契约检查 **31 项全部通过**。

## 2. 全量 10 项同 SHA 鲲鹏（`linux/arm64`）镜像核对

| `imgversion.conf` 键 | 正式镜像标签 | ARM64 镜像 ID 前缀 | `org.opencontainers.image.revision` | 结果 |
| --- | --- | --- | --- | --- |
| `IMAGE_DTS_ADMIN` | `dts-admin:1.0.0` | `26d0b5c31384` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |
| `IMAGE_DTS_PLATFORM` | `dts-platform:1.0.0` | `2a9e524caa92` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |
| `IMAGE_DTS_INGESTION` | `dts-ingestion:1.0.0` | `18461b6a8c4b` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |
| `IMAGE_DTS_DATASERVICE` | `dts-dataservice:1.0.0` | `ae5fe823c448` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |
| `IMAGE_DTS_ANALYTICS` | `dts-analytics:1.0.0` | `a16586bd4f2b` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |
| `IMAGE_DTS_ADMIN_WEBAPP` | `dts-admin-webapp:1.0.0` | `eef77d760732` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |
| `IMAGE_DTS_PLATFORM_WEBAPP` | `dts-platform-webapp:1.0.0` | `fc5f81f86918` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |
| `IMAGE_AIRFLOW` | `dts-airflow-om:2.9.3-om` | `cc893fd406cf` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |
| `IMAGE_DBT` | `dts-dbt:1.10.0` | `fc1b075185cb` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |
| `IMAGE_ADDAX` | `dts-addax:6.0.8` | `e0c82a304c6a` | `bd0ade128e6bd0d1d0b4c4ed007e4a08dcf89af4` | PASS |

- 直接提取镜像内 `/app/app.jar` 核验字节码与资源通过（包含 `resolveEffectivePostgresSchema`、`resolveEffectiveSchema`、`to_regclass` 就绪表无锁检查、内部输入事实接口、批次列前置估算检查及 6 处索引恢复迁移）。
- 运行文件包：`/tmp/dts-runtime-bd0ade128.tar.gz`（`101584098` 字节，SHA256 `08e5212bcec1ee7d5ec71bd1816c5145ed827af04019af60b535c4ce13edd617`，`--no-images` 模式；完整离线镜像包为 `NOT_RUN`）。
- 只读升级预览：`/tmp/dts-upgrade-plan-bd0ade128/report.html`（PG 17→17 兼容通过，`risk-list.txt` 为空）。

## 3. 部署与验收边界

- **容器部署**：`NOT_RUN`。84.99 `/data/dts-stack` 未执行 `apply`、`init` 或重启，构建前后 21 个运行容器保持不变。
- **真实页面与整栈业务验收**：`NOT_RUN`（待用户确认升级后执行）。
