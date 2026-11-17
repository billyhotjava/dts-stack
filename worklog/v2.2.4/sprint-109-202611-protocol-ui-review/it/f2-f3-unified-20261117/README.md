# F2/F3 统一交付与待验收状态

2026-11-17 用户将 F2、F3 及迁移工作统一交由当前 session 维护。产品代码提交为 `43224a1e60072f8bec86b86a631c2a91e45100af`，包含 `42975e424` 的迁移/事实权限修复及后续 API 发布锁、批次字段检查修复；本记录后续单独提交，不改变受测代码。Feature 和 Task 的未完成验收状态保留，MQ/JSON/日志接入继续延后。

## 源码与验证

- ingestion 完整 verify：907 项单元/组件、156 项 PostgreSQL 集成及公共模块 45 项全部通过，无跳过。
- platform 本批整合验证：24 项单元及 9 项 PostgreSQL 集成通过，覆盖旧迁移校验和、索引恢复及批次结构检查。这是定向验证，未将历史全仓失败改记为通过。
- 六条已发布迁移的 SQL/原校验和保留，仅接纳已知中间版本的六个精确校验和；独立恢复步骤处理已登记及中断未登记的索引。真实 Liquibase 升级、重复执行和恢复通过。
- 已就绪 API 表发布不执行 DDL；新表及旧表补齐仍保留整批事务。缺少任务/批次标识的模型表在批次选择和估算阶段明确拒绝，由模型部署维护结构。

详见 [本批修复和测试](../../features/F2-数据集成完善与稳定性治理/assets/publication-and-batch-columns-fix-20261117.md)、[本机结果](../f2-data-integration/publication-and-batch-columns-fix-20261117/verification.json) 及 [前序事实权限/迁移修复](../f3-modeling/review-fixes-20261117/README.md)。

## 同 SHA ARM64 产物

84.99 `/opt/prod/s10/v2.2.4` 从干净 `v2.2.4` 工作区 fetch 并快进到同一代码 SHA。通过正式 `builds/dts-build.sh --legacy --image ... --no-save` 分三批构建，分别通过原磁盘预算和每批 31 项仓库契约；没有调整版本配置、绕过预算或清理镜像。

| 正式标签 | image ID 前缀 | 分组 |
| --- | --- | --- |
| `dts-admin:1.0.0` | `f3631f3a3c17` | F2/F3 应用 |
| `dts-platform:1.0.0` | `0a63f1d86447` | F2/F3 应用 |
| `dts-ingestion:1.0.0` | `aa7c1feaa293` | F2/F3 应用 |
| `dts-platform-webapp:1.0.0` | `4e5e0675eefa` | F2/F3 应用 |
| `dts-addax:6.0.8` | `cdc205a20261` | 执行运行时 |
| `dts-dbt:1.10.0` | `068294585da7` | 执行运行时 |
| `dts-airflow-om:2.9.3-om` | `82192269033e` | 执行运行时 |
| `dts-dataservice:1.0.0` | `77baa1eb8d1a` | 整栈重建配套 |
| `dts-analytics:1.0.0` | `81f7fc523e93` | 整栈重建配套 |
| `dts-admin-webapp:1.0.0` | `311173e7c939` | 整栈重建配套 |

10 个标签逐字匹配本提交 imgversion.conf，均为 linux/arm64、源码 label 均为完整 `43224a1e6…`。三个原始正式清单为 `build-manifest-20261117142253.conf`（4 应用）、`build-manifest-20261117142833.conf`（3 运行时）、`build-manifest-20261117144257.conf`（3 配套），未手写合并或重打标签。完整 ID、清单原文和编译产物检查见 [images.json](images.json)。

正式 JAR 已核对：接入旧重建/定时登记方法和建模旧构建入口类均不存在；新字段检查、内部事实接口及三份迁移文件已进入产物，迁移文件与源码逐字节相同。前端正式构建启用既有 legacy 兼容路径；容器和真实页面验收仍未执行。

## 升级范围与包

现有正式升级器会停止并重建整个 Compose 测试栈，包括 PostgreSQL 等持久化服务。预检发现另外三项配套服务的同名标签已被此前构建移动，直接重建会隐式切换镜像，因此将其纳入本 SHA 正式构建与此次待确认的维护范围。三个业务模块及 Dockerfile 与各自运行版本相同；analytics 的共享 common/pom 依赖随当前仓库更新，并非声称全部依赖字节不变，见 [源码对照](stack-dependency-source-equivalence.json)。第三方服务未发现标签与当前运行 image ID 的漂移。

运行文件包位于 84.99 `/tmp/f2-f3-runtime-43224a1e6.tar.gz`，101584011 字节，SHA256 `e1acc995d8cb42f9eaa6e2e9a9fe172bc165b99808bca68b34c606db42cd560d`。正式入口按第一批清单生成包，三个原始构建清单在本记录共同证明十项产物。包不含镜像 tar，十项镜像已在 84.99 预加载；完整离线镜像交付仍为 NOT_RUN。

正式只读升级预览：`/tmp/f2-f3-unified-upgrade-plan-43224a1e6/report.html`。运行文件摘要、PG 17→17 兼容检查通过，风险列表为空；十项 IMAGE_* 的前后标签与正式配置一致。同标签 image ID 的核对另由本记录完成，不能仅依赖预览风险列表。

三份产品运行文件需要随镜像一起备份并更新：`ingestion_operator.py`、`dbt_task_factory.py`、`run-model-build.sh`。`run-with-plan.py`、平台运行宏及版本配置也已逐项核对包与源码一致。业务模型、业务 DAG、连接和现场配置按正式升级策略保留。包、挂载文件摘要和升级计划见 [package-and-plan.json](package-and-plan.json)。

## 运行状态与下一步

本轮未 apply、重启、init 或执行现场迁移。11 个相关 DTS 容器仍使用原运行镜像；构建前后已核对运行身份与启动时间。只读观察中，70 个相关 DAG 均无周期调度、无 queued/running，模型活跃占用为 0，接入无非终态执行。这些是观察时点结果，升级前仍需再次核对，详见 [readiness.json](readiness.json)。

需用户确认后，才可从该正式包执行 84.99 `/data/dts-stack` 的整栈升级：再次确认任务停止，按原项目名停止测试栈，冷备数据库和配置，更新产品运行文件，按正式 Compose 重建并核验实际 image ID、源码 SHA 与挂载摘要。保留原运行 image ID 作为回退依据，不能使用已被新构建移动的同名标签代表旧版本。

随后以独立合成数据执行：数据库手动/定时增量与取消恢复；API 整批发布、普通读取并发及服务身份；Excel 多 Sheet/覆盖/追加与原值回查；模型定义、结构、运行计划独立操作；节点预览、固定批次和审计；新 writer 的真实镜像身份与停止回执。验收须由新流程产生新的执行 ID 与回执，不沿用历史成功结果。完整页面、现场规模、整栈功能、完整离线交付和回退演练未执行，F2/F3 不标记整体验收完成。

[AGENTS.md](../../../../../AGENTS.md) 明确要求“部署、升级或重跑 init 前须经用户确认”；目前仅准备交付和维护计划，没有操作 25.38 现场基线或清理业务数据。
