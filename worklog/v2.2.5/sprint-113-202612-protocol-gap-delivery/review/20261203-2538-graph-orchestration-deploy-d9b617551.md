# 25.38 图形编排部署与验证记录

2026-12-03 在 `116.204.25.38`（`linux/arm64`、Docker 18.09、Compose 1.29.2）验证。构建目录 `/opt/s10-stack/v2.2.5` 与 `origin/v2.2.5` 同步至 `d9b617551bdc5ed7d5534f03556e0a8bbd206f0f`，构建前工作区干净。部署目录为 `/data/dts-stack`。

## 源码与本机测试

- `3d01ef44c` 提交图形编排运行持久化、续跑和状态查询。部署预检在现场发现既有 `modeling_pipeline_run` 台账，`668182004` 将新台账独立为 `modeling_graph_orchestration_run`。
- `668182004` 首次执行升级时，Liquibase 已完成新增表迁移，平台随后因两个权限 Bean 产生注入歧义。通过正式补丁回滚四个应用镜像并验证恢复，增量迁移保留。修复提交 `d9b617551` 固定由 `ModelSpecAccessService` 提供模型操作权限判定。
- 本机 25 项平台测试通过，覆盖 PostgreSQL 新旧台账共存、运行续跑、目标组写入和接口校验。启动修复追加验证 3 项测试，包含两个候选权限 Bean 同时存在的 Spring 装配测试。采集和前端定向回归通过，前端完成 Chrome 95 目标构建。

## ARM64 构建、补丁与回滚点

- `builds/dts-build.sh --image dts-ingestion dts-platform dts-platform-webapp dts-analytics --legacy` 通过 35 项仓库契约检查。构建清单位于 `builds/legacy-dist/build-manifest-20261203180721.conf`。
- 补丁基线为 `95239480138c5b3cbecb8dc5a950f0917bfedf86`。正式压缩包为 `/opt/s10-stack/v2.2.5/builds/patch-dist/dts-patch-20261203-v225-orchestration-d9b617551.tar.gz`，SHA-256 为 `d376c319cbbae34afce248cabaf59dd7315710f1dfcd28f5653f524a79d2c71e`。
- 从已验证的历史镜像归档恢复四个旧标签，再执行 `upgrade.sh plan/apply/check`，确保正式升级脚本备份运行中的旧镜像。回滚点为 `/data/dtsbackup/stack/20261203/patch-20261203-v225-orchestration-d9b617551-20261203-181353.nKwF`，四个旧镜像 ID 与升级前现场一致。
- 升级前数据库和应用数据备份位于 `/data/dtsbackup/preflight-orchestration-20261203/20261203-175332`。9 个数据库的逻辑备份、PostgreSQL 物理备份和应用数据已归档，15 个文件通过校验和检查。

运行镜像的标签、镜像 ID、ARM64 架构及 OCI 源码修订标签与正式构建一致。

| 镜像 | 运行镜像 ID | 容器状态 |
| --- | --- | --- |
| `dts-ingestion:1.0.0` | `sha256:8d2ca9e4efdc10302b2e38063c38606ffb8eb840653cadcff9457b283862fa8c` | `running/healthy` |
| `dts-platform:1.0.0` | `sha256:59e4dc936d7d1f1d66409c11a9a130ebd5a127df1bc889091bc032a2b4632847` | `running/healthy` |
| `dts-platform-webapp:1.0.0` | `sha256:2630440090e58eb0199ad17a5c315bd8c6f66eb7f6d5909385e3b6de37a227bd` | `running` |
| `dts-analytics:1.0.0` | `sha256:769c1b9acddda9f3699cbf935e218094523ca9c9ed3229380fa7d461916bfd2a` | `running/healthy` |

## 部署运行态

- 正式 `check` 通过。三个后端健康接口均为 `UP`，其他 14 个在运行的容器 ID 与升级前一致。部署目录的 `.env`、`imgversion.conf`、`docker-compose.legacy.yml`、`docker-compose-app.yml` 校验和与升级前一致。
- Liquibase 记录 `20261203-02-model-pipeline-run` 已执行且迁移锁已释放。新表和续跑索引已建成，旧台账仍有 139 条记录，原 `airflow_run_id` 列保留。认证预演未产生新台账记录。
- HTTPS 首页与管理入口返回 `200`，SSO 入口返回 `302`。编排编译、执行和运行查询的未登录请求均返回 `401`。现场返回的前端编排资源 `modelTransformationSettings-BvpcqsUJ.js` 与运行镜像文件一致，SHA-256 为 `88577e336596e69142afde43c493d9bb187db172c92a5fd97a64e1e1b79b135d`。
- 平台启动日志未出现此前的 Bean 注入和迁移错误。启动期的 `JdbcCatalogSyncService` 外部目录连接探测有一条 PostgreSQL 认证失败记录，平台本身及 Liquibase 正常。

## 认证后的编排实测

通过现场 HTTPS 和现有建模测试账号请求运行中的系统。

| 验证项 | 实测结果 |
| --- | --- |
| 登录、模型列表及模型详情 | `200` |
| 含批量加载、查询、脚本及双输出的编排编译 | `200`，5 个阶段、2 个输出，`NOT_EXECUTED` |
| 同一编排预演 | `200`，5 个阶段均为 `DRY_RUN`，无运行 ID |
| 提交不匹配的版本绑定 | `409 MODEL_SPEC_REVISION_CONFLICT` |
| 缺少模型版本绑定的实际执行请求 | `428 MODEL_SPEC_REVISION_REQUIRED` |
| 查询不存在的运行记录 | `404 MODEL_PIPELINE_RUN_NOT_FOUND` |

现场缺少已指定的隔离写入夹具。脚本实际运行、采集调度和双目标表落库本轮未执行。浏览器连接不可用，Chrome 95 真实页面交互待验收。
