# Sprint 113 三轮架构与 GAP 复核（`v2.2.5 @ 9bb2c8bf4`）

复核日期为 2026-12-04。依据 [真实 GAP 清单](../../req/protocol-gap-review-20261202.xlsx) 的 45 条 GAP、Sprint 113 台账和 `9bb2c8bf4` 源码，从架构设计、模块功能与耦合三个方面判断代码与 GAP 的差距。本轮只读代码与文档，未执行测试，也未登录远程环境；现场结论引用 [25.38 现场复测](20261204-2538-site-retest-190af3ddd.md) 和 [Chrome 95 页面验收](20261204-2538-chrome95-ui-retest.md)。

## 1. 结论

多数 P0/P1 执行缺口已在源码收口。台账中“阶段 1 100% DONE、45 条 GAP 全部就绪”的表述偏乐观，以下问题不能由本机测试发现：

1. 部分能力在交付环境中缺运行条件，无法实际使用。
2. 现场发现的两项缺陷在 `9bb2c8bf4` 尚未修复。
3. 多副本方案与平台内定时任务冲突。
4. 新增执行链路偏离原分层设计。
5. 台账基线与阶段状态互相矛盾（已于本轮校准）。

## 2. 台账与交付一致性问题

| # | 问题 | 处理 |
|---|---|---|
| D1 | Sprint `README.md` 写最新基线 `ab2ab9163`、G3/G4 未执行、主机 SSH 不可达；`remaining-work.md` 记录 `8e2337879` 整批构建部署及 `190af3ddd` 补丁已部署；F6 README 引用 `83ef41ca3` | 本轮统一校准为 `9bb2c8bf4` 与实际部署记录 |
| D2 | 宣称阶段 1 完成后，`7421d6df9`、`25125ed51`、`190af3ddd` 仍在修现场问题，且第 4 节两项现场缺陷未修 | 阶段 1 改为“主体完成，存在未闭合项”，以本文第 4 节为准 |
| D3 | 25.38 运行镜像来自三个提交：`dts-platform`、`dts-analytics` 为 `190af3ddd`；`dts-ingestion`、`dts-platform-webapp` 为 `7421d6df9`；`dts-admin`、`dts-admin-webapp`、`dts-dataservice` 为 `8e2337879` | 只能记为开发环境补丁验证。G3 须按同一 SHA 构建全部镜像和整套交付包 |

## 3. 架构与耦合差距

| # | 问题 | 证据 | 影响 |
|---|---|---|---|
| A1 | `dts-platform` 单体化 | `4f6238c41..9bb2c8bf4` 源码新增约 70k 行，其中 `dts-platform` 约 37k 行；该服务约 1870 个 Java 文件，承载清洗、元模型、行列权限、编排、填报、告警、通知、备份等 | 模块边界只停留在包层面，发布和故障影响面集中在一个服务 |
| A2 | 第二套数据执行引擎 | `ModelPipelineRunService` 以 `@Scheduled` 推进运行；`ModelPipelineDataStageExecutor`、`ModelPipelineWarehouseWriter` 在平台进程内逐行 `insert` 写数仓，并写入 dbt 控制 schema `__dts_control` | 与 dbt + Airflow 并行，调度、重跑、血缘、性能需双套维护（关联 GAP-12/32） |
| A3 | 多副本与定时任务冲突 | `docker-compose.ha.yml` 将 `dts-platform` 作为无状态服务扩为 2 副本；平台 39 个含 `@Scheduled` 的类中约 28 个无行锁、advisory lock 或抢占逻辑，如 `SecurityBackupScheduler`、`QualityTaskScheduler`、`OpsSystemMonitorService`、`CatalogAutoSyncJob` | 启用多副本后备份、质检、告警评估、目录同步会重复执行；`bin/dts-ha-check.sh` 不覆盖此问题（关联 GAP-26/27） |
| A4 | 状态拉取退化为跨模块读表 | `PlatformNotificationQueryService` 以原生 SQL 读取 `bi_report_link`、`gov_quality_run`、`gov_issue_ticket`、`ops_alert_event`、`fill_task`、`data_standard_attachment`、`catalog_metadata_staging`、`workbench_requirement_feedback` 等表 | 与“模块提供只读状态查询”的约定不符，各模块改表会静默影响通知 |
| A5 | 清洗原地改写 ODS | `QualityRuleCleansingService` 在受管 `ods_*` 表内执行事务清洗 | 治理模块写入采集模块拥有的数据，下一次全量采集可能覆盖清洗结果；宜输出到加工层（关联 GAP-33） |

## 4. 能力不可用或现场缺陷未修复

| 编号 | GAP | 问题 | 证据 |
|---|---|---|---|
| R3-01 | GAP-09 | 新建日志文件采集计划生效返回 422 `TARGET_ASSET_UNRESOLVED` | `IngestionFlowProjectionService.FILE_SOURCE_TYPES` 缺 `logfilereader`，新文件目标进不了首次落地校验例外 |
| R3-02 | GAP-21 | 大屏导出重试已打开新窗口，编辑器仍提示“请允许弹窗后重试导出” | `useScreenExportActions.ts` 以带 `noopener` 的 `window.open` 返回值判断，按标准该返回值恒为 `null` |
| R3-03 | GAP-21 | 现有账号打开 `/bi/report-factory` 返回 403，报表工厂无法验收 | 待排查权限或菜单配置 |
| R3-04 | GAP-12 | Python/Shell 在正式部署下返回 `ENGINE_UNAVAILABLE` | `SandboxedScriptExecutionRunner` 需要 `dts.development.script.sandbox-image` 与容器运行时；`dts-platform` 未挂容器运行时，`imgversion.conf` 无沙箱镜像。给平台挂 `docker.sock` 等同宿主 root，须另行决策 |
| R3-05 | GAP-10 | 带主键模式靠回看窗口重扫，默认窗口 5 秒 | `RealtimeIngestionRunner.DEFAULT_TIMESTAMP_LOOKBACK_SECONDS = 5`；晚于窗口到达的记录仍会漏采，验收须明确窗口口径 |
| R3-06 | GAP-02 | 外部待办只有入站接口，缺平台待办外推与状态回写 | 仅 `/api/internal/workbench/external-todos` |
| R3-07 | GAP-07 / F6 | `dts-mdm` 不在 `imgversion.conf`，无法走正式交付 | 合入须用户确认 |

## 5. 45 条 GAP 判断

| 类别 | GAP | 判断 |
|---|---|---|
| 代码已闭合（本轮抽查） | 08、13、14、17/39、22（单实例）、23（代码侧）、36、38、40、42、43、02（通知部分） | 待正式包与页面验收 |
| 有提交，本轮未逐行复核 | 11、15、16、30、31、34、35、37、41、44 | 以提交记录为准；16 的隔离恢复须实地演练 |
| 不可用或现场缺陷未修 | 09、12、21、10（残留风险）、02（外推缺失） | 回本机修复或补交付件 |
| 架构风险 | 26/27、32/12、33 | 需设计决策 |
| 外部联调、实施或待甲方口径 | 01、03、04、05、06、07、18、19、20、24、25、28、29、45（实测） | 依赖甲方环境与书面确认 |

## 6. 处理顺序

1. P0：修复 R3-01、R3-02，排查 R3-03。
2. P0：G3 按同一 SHA 构建全部镜像与整套交付包，不以补丁包替代。
3. P1：确定 R3-04 方案：提供受控沙箱运行时与镜像，或改由 Airflow 既有执行环境运行 Python/Shell，再登记 `imgversion.conf`。
4. P1：确定 GAP-26/27 是否纳入本期。不纳入则在 HA 文档写明 `dts-platform` 仅单实例；纳入则先为定时任务加分布式锁。
5. P2：清洗改为输出加工层；通知改用各模块只读查询；评估编排执行与 dbt/Airflow 收敛。
