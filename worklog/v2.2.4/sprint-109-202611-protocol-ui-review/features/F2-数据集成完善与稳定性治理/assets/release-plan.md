# F2 发布与回滚计划（2026-11-17）

当前 G3 为 GAP：开发期验证不代替正式 ARM64 产物核验、整栈部署和真实业务验收。MQ、JSON、日志接入依用户指令后续实现。F3 编译器、表达式、脚本执行器仍由 F3 唯一维护。

## 变更和消费方

| 范围 | 消费方与证据 | 发布处置 |
| --- | --- | --- |
| 准入、取消、运行身份、原批次恢复 | `IngestionTaskService`、执行仓库、调度/取消观察器、API 批次回执 | 先完成 ingestion 元数据迁移，再启动新执行器 |
| 文件来源、运行文件预览与回收 | ingestion REST、`IngestionServiceClient`、platform 代理、运行历史组件 | 后端先于前端；保持原入口与维护员权限，核对历史文件自身密级和摘要 |
| 原值和严格目标类型 | Addax Excel/CSV reader、PostgreSQL writer、文件批次发布 | 同 SHA 构建 Addax 与 ingestion；任务使用新的固定版本及停止协议 |
| 审计字典 | admin Liquibase、platform HTTP 审计目录 | 同批更新后端字典与分类；不以 UI 事件代替服务端执行审计 |
| 生命周期投影 | `IngestionAccessContractService.applyTaskSnapshot` | 修订覆盖配置，任务的暂停/删除等生命周期仍由任务事实维护 |

`applyTaskSnapshot` 预编辑影响分析为 LOW，20 个上游影响项、1 个流程；`IngestionTaskService` 为 MEDIUM，92 个上游影响项。旧索引缺少新 `dispatchPreparation` 符号，已确认实际由提交回调和等待队列分发调用，未把 UNKNOWN 当作无影响。最终提交图检查单独归档。

## 元数据升级

本次为 Expand：新增可空的准入/文件来源/运行文件/父调度身份快照和版本分发标记，并发创建三个索引。无存量业务数据回填，无旧列或业务表删除。

唯一父调度索引只约束两项父身份均非空的记录；历史空身份可保留。索引迁移先清理由当前 schema、当前执行表拥有的同名无效索引，再并发创建。清理无效索引的锁等待上限为 2 秒；失败向迁移边界传播，保留现场供下次重试。有效索引使用 `IF NOT EXISTS` 保留。

`IngestionResourceAdmissionMigrationPostgresIT` 在独立 PostgreSQL 内实测：可空列升级、唯一性、四个 changeSet 回滚、重新应用，以及三个实际失败的并发建索引分别恢复。没有对运行环境执行 Liquibase rollback。

## 发布顺序与正式产物

1. 本机完成开发验证和图检查，明确暂缓项，显式提交本会话文件并 push。
2. 84.99 的 `/opt/prod/s10/v2.2.4` 保持干净，fetch 后仅快进到本机同一 SHA；不在远程修源码。
3. 使用正式 `builds/dts-build.sh`，仅采用该 SHA 的 `imgversion.conf`：`dts-admin:1.0.0`、`dts-platform:1.0.0`、`dts-ingestion:1.0.0`、`dts-platform-webapp:1.0.0`、`dts-addax:6.0.8`、`dts-airflow-om:2.9.3-om`。记录实际 ARM64 架构、镜像 ID、源码 SHA 与构建清单；标签不能自行增加后缀。
4. 需要部署时，通过正式交付和部署目录配置执行；保留现场独立配置、业务数据和旧镜像 ID。部署、升级、重跑 init 均须用户确认。
5. 先验证迁移与就绪，再验证新提交、父调度、取消停止证明、原批次恢复、文件范围覆盖、权限与原值回查；通过后再开放更大并发。

本批运行文件自动回收默认关闭。人工回收须先预览、确认清单摘要、留存期和其他引用，并具备真实停止证明；原上传文件、日志和业务表不在回收范围。

## 回滚边界

默认回滚先停止新提交、核对所有已发布运行和目标提交回执，再按旧镜像 ID 恢复应用。新增可空元数据可保留，避免丢失新的运行身份和审计证据。

测试中的 schema rollback 只证明迁移可逆；已有新执行数据时，不能直接把演练中的四个 changeSet rollback 用于现场。须先保全快照、父运行身份、回执和运行文件清单，再评估前向修复或经确认的迁移回滚。不能通过硬回退源码、手工替换 JAR/静态文件、热修容器或重打标签代替发布流程。

已回收的临时运行文件无法靠代码回滚恢复；原文件和数据保留。正式镜像回滚及真实页面验收仍待受控部署后演练，不标 PASS。
