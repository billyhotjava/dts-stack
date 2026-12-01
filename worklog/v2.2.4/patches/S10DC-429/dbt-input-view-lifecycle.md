# 调度任务的 dbt 视图依赖

## 84.99 上的故障

质量目标的部门汇总和层级汇总都引用 `model.quality_ncr_analytics.biz_dwd_quality_goal_period`。该视图的模型定义和实现均为第 1 版，指定环境和目标的结构构建已有视图核验证据。原任务包 `b8901423f8d358a31ef59add95d336205596566e1b7dba6c2d09cde87e530ae3` 将它登记为外部数据依赖。运行计划在固定输入时查找它的独立数据回执，由于视图没有产生该回执，计划无法继续。

## 修复后的生命周期

1. 部署任务时，从 DWS 的固定模型版本解析上游。通过模型校验和、实现校验和、dbt 标识和当前环境的构建观测确认托管视图。对于旧配置，从其历史构建证据解析确切版本。
2. 将视图定义、原导入版本的技术节点及其消费者写入任务依赖包。共用视图的下游可以独立选择。显式指定的外部结果和物理上游表继续使用数据回执。
3. 创建运行计划时，从该包恢复 SQL 依赖，沿 DWS、DWD、STG 追溯到 ODS。选择批次时只读指定批次，选择经确认的全表快照时按该快照执行。
4. 准备及恢复运行时校验计划绑定的依赖包。被引用的 DWD 和 STG 作为 dbt 的 `ephemeral` 节点展开。选中的 DWS 执行物化并产生自己的数据回执。重算沿相同的固定依赖归属输入批次。

## 源码和本机验证

修复提交为 `6339234dc7d36cb7d501350f3eb00d49dc7da9db`。17 个平台测试类共 156 项通过，包括 PostgreSQL 上的视图准入、物理表回执、任务选择、调度恢复和重算。GitNexus 识别 11 条受影响执行流程，评为高风险。

从 84.99 只读取得两个 DWS、DWD 和 STG 的已存 SQL 定义，并逐份核对 SQL 校验和。使用本地 dbt 1.10.22 解析两个运行工程，确认 DWD、STG、ODS 桥接节点均为 `ephemeral`，只有所选 DWS 配置了写入回执的钩子。用 PostgreSQL 17.6 的两条合成记录分别模拟 2025、2026 年两个批次。两条汇总在指定批次时只返回 2025 年，在全表快照时均返回两个年份。

## 鲲鹏正式构建

84.99 构建目录为 `/opt/prod/s10/v2.2.4`。核对分支、干净工作区及快进后的源码 SHA，使用 `builds/dts-build.sh --image dts-platform --legacy --no-cache --opmanager-output` 构建。35 项交付契约检查通过。已核对正式版本配置、构建清单、包内版本配置、发布清单、包内文件及镜像归档校验和。只读核对了现场部署目录的 `.env`、`imgversion.conf` 和 Compose 最终解析的 `dts-platform` 镜像，三者均为 `dts-platform:1.0.0`。

| 项目 | 结果 |
| --- | --- |
| 架构及镜像 | `linux/arm64`，`dts-platform:1.0.0` |
| 镜像 ID | `sha256:aabacf62c5f0c4c1704dff2a5851000c979f5b0b9259e64b48dc6816e26448ea` |
| 构建清单 | `/opt/prod/s10/v2.2.4/builds/legacy-dist/build-manifest-20261201080434.conf` |
| 镜像归档 | `dts-platform_1.0.0-20261201080434.tar` |
| 镜像归档 SHA-256 | `38b902d1333408daf97c39a6fcf76df917e239493c48b48e0ed1dcdb9e8b9ec4` |
| 交付包 | `/opt/prod/s10/dts-view-inputs-6339234dc.uTxKW0/dts-platform-view-inputs.tar.gz` |
| 交付包 SHA-256 | `a4b3282fb9c6f01bb4f2869ad656f86cf616fda1ef45b30e5c09cd15cda05307` |
| 构建前运行镜像 | `sha256:9301f35af8c2ad3a2eb325f2d62ae64cbb987726894bec902830a7ffdc13de85`，源码 `53465094ce163716ebc70fdd346e663733df5403` |

## 部署和页面验收

2026-12-01 经用户授权，在 84.99 从上述交付包加载平台镜像，使用 `/data/dts-stack/docker-compose.legacy.yml` 定向重建 `dts-platform`。容器 `82a3db65b523` 于北京时间 08:08:43 启动，运行镜像 ID 与发布清单一致，健康状态为 `healthy`，重启次数为 0，直接请求 `/management/health` 返回 `UP`。升级前镜像归档位于 84.99 的 `/tmp/dts-platform-pre-view-fix.hpgft6/dts-platform.tar`，SHA-256 为 `8150209cce8ab0be1ef25584088c7a9b6f216934228f02da9f52ce183c5c1636`。

任务同步与真实页面重算由用户操作。按截图路径，在构建页选择这 13 个模型后确认同步默认加工任务（编号尾号 `481fde5b`），使其绑定新的依赖包。重算预览选择刚同步的任务并生成新计划，核对部门和层级两张汇总表的结果。同步范围展示 11 个写入目标，引用的业务视图随依赖包解析。原报错任务编号尾号为 `465e7f19`，若在该任务验收，须先更新该任务的部署。
