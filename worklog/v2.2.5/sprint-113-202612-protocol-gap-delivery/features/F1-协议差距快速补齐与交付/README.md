# F1：协议差距快速补齐与交付（Feature / EPIC）

- **稳定标识**：`DTS-V225-PROTOCOL-GAP-DELIVERY`（消化迁移自 `v2.2.4/sprint-109/F1` `DTS-PROTOCOL-UI-REVIEW`）
- **Sprint / 版本**：Sprint 113 / `v2.2.5`
- **建立日期**：2026-12-02
- **状态**：**IN_PROGRESS**。已提交 S0–S11 实现和 S12 工程资产，源码仍有缺口。按 [当前代码与协议复核](../../review/20261202-feature-and-protocol-review.md) 跟进。
- **核心依据**：
  - 技术协议原件：[docs/req/dts.pdf](../../../../../docs/req/dts.pdf)（18 页扫描件，125 条原文条款）
  - 真实 GAP 对账：[worklog/v2.2.5/req/protocol-gap-review-20261110.xlsx](../../../req/protocol-gap-review-20261110.xlsx)（2026-12-01 对齐版，29 条真实 GAP + 144 项 Jira 跟踪）
  - 历史原型参考：[worklog/v2.2.4/sprint-109/F1](../../../../v2.2.4/sprint-109-202611-protocol-ui-review/features/F1-协议差距界面补齐与评审/README.md)
  - 配套工程资产：
    - [144 项全量追溯矩阵（CSV）](assets/protocol-gap-task-matrix.csv)
    - [前后端源码核验、状态通信协议与极简复用基线](assets/architecture-and-reuse-baseline.md)

---

## 1. 三大核心工程原则（本 Feature 全局遵循）

1. **大模块不耦合，纯状态通信（State-Pull）**：
   - 每个大模块（标准、接入、填报、建模/加工、元数据/生命周期、安全/备份、质量、数据服务、BI/大屏、运维、工作台门户）**只写入并维护自身状态表**，绝不向其他大模块推送消息、写对方表或注册跨模块强耦合事件总线。
   - 需要跨模块协作的场景一律改为**消费方只读拉取源模块状态**：

| 消费方模块 | 读取的源模块状态（只读查询，零反向写入） | 业务效果 |
|---|---|---|
| **工作台待办（`S11/T03`）** | 读取：数据访问申请 `PENDING`、生命周期 `PENDING`、标准附件 `PENDING_*`、元数据暂存 `PENDING`、填报派发 `PENDING`、质量预警 `OPEN`、运维告警 `OPEN`、外部待办 `OPEN` | 全平台统一待办汇总，各源模块完全无需感知工作台 |
| **站内通知中心（`S11/T02`）** | 读取：近 30 天已发布报表/大屏（`bi_report_link.published_at`）、质量预警 `OPEN`、运维告警 `OPEN`、需求回复状态、填报/审批 `PENDING`，结合自身唯一轻量表 `platform_notification_read`（用户已读回执）计算未读 | 新增报表通知与各类提醒零推送、零 Outbox、零重复消息 |
| **数据质量规则（`S7/T01`）** | 读取：`DataStandard` 当前版本号与字段约束（对比 `gov_rule.synced_standard_version`），发现版本推进时由质量模块自身自动同步规则 | 数据标准模块完全不感知质量模块，零循环依赖 |
| **运维告警评估（`S10/T01`）** | 读取：`infra_external_run_log`、`gov_quality_run`、`security_backup_run` 与 JVM/OS 实时指标，更新自身 `ops_alert_event` 状态 | 采集/质量/备份模块无需调用运维告警接口 |
| **生命周期统计（`S0/T01–02`、`S5/T02`）** | 读取：`catalog_dataset`、`catalog_classification_access_binding`、`catalog_destruction_proof`（`SUCCEEDED`）实时聚合 | 各阶段只维护自身状态，监控面板统一按状态汇总 |
| **敏感分类与脱敏（`S6/T01–02`）** | 敏感扫描维护自身 `security_sensitive_finding`（`PENDING/CONFIRMED/IGNORED`），批量脱敏与监控按需读取已确认敏感字段与脱敏规则 | 模块内自闭环，不侵入业务表与建模模块 |

2. **功能先简单，满足协议要求即可**：
   - 不做重型低代码表单 IDE、不引入 Debezium/Flink/Airbyte/Spark 新集群、不破坏单 `TARGET` 模型契约、不造复杂 Outbox 重试或独立审批流引擎；
   - 每项能力用**最少的新表、最简的 UI 嵌入、最直观的闭环**精准覆盖 `docs/req/dts.pdf` 条款。

3. **做完一个 Feature 才统一测试**：
   - 编码阶段连续推进，不在每个小 Task 后反复运行耗时测试；
   - 待整个 Feature 全部编码完成后，一次性集中执行后端编译与单元测试、PG 集成测试、前端 `tsc --noEmit` / `biome check` / `vitest` / Chrome 95 `pnpm build` 及 GitNexus `detect-changes` 回归验证。

---

## 2. 已确认的极简工程决策（D-01～D-06，2026-12-02 确认）

| 决策 ID | 涉及范围 | 确认执行方案 | 状态 |
|---|---|---|---|
| **D-01** | 数据填报菜单位置（`S3` / `PG-011～015`） | 在 `portal-menu-seed.json`「数据集成」下新增「数据填报」二级入口（`/foundation/data-sources/filling`），4 个简洁页签（表单/任务/填报/汇总导入导出） | **已确认** |
| **D-02** | 实时采集实现方式（`S2/T04` / `PG-008`） | 极简方案：在 `dts-ingestion` 用轻量后台轮询微批（秒级如 5s 消费内置 `dts-kafka` 实时流 + 数据库水位准实时拉取，位点落库可断点恢复），**不引入 Debezium/Airbyte/Flink** | **已确认** |
| **D-03** | 图形拆分 `SPLIT` 语义（`S4/T02` / `PG-022`） | 极简方案：保持现有单 `TARGET` dbt 架构不变，`SPLIT` 节点支持「按分隔符拆列 (`split_part`)」与「按条件规则拆分输出选定分支（支持逐分支预览）」，零破坏 | **已确认** |
| **D-04** | 默认放行开关回收与审批流（`S0/T03`、`S1/T01`、`S5/T01`） | 生产默认回收 `relaxed=false`、`quality-bypass=false`；标准附件与元数据暂存各自维护极简 `approval_status`（非提交人本人的所级/部门数据管理员可一键通过/驳回），不另造复杂多级审批引擎 | **已确认** |
| **D-05** | 脚本真实执行（`S4/T03` / `PG-028`） | `SQL` 走受控 `PgStatementExecutor` 限时真实执行；`PYTHON`/`SHELL` 经受控执行器/Airflow 实跑并回传真实 stdout/stderr 与退出码，不引入独立 Spark 集群 | **已确认** |
| **D-06** | Keycloak 安全默认基线（`S0/T04` / `PG-061～062`） | 先在 `realm-dts.json` 与 `dts-keycloak-realm.sh` 配置可调参数基线（长度 ≥10、大小写+数字+特殊字符、历史口令 5 次、连续失败 5 次锁 15 分钟），管理端仅补最简状态展示/解锁 | **已确认** |

---

## 3. Story 与 Task 总览（13 Story / 43 Task）

| Story | 对应真实 GAP 条款 | 编码波次 | 可验证业务结果（极简 + 解耦口径） | Task 数 | 原交付记录 |
|---|---|---|---|---:|---|
| [S0 P0 止血修复与安全门禁回收](stories/S0-P0止血修复与安全门禁回收/README.md) | `2.3.2.4-5`、`2.3.2.10-1`、`PG-089` | Wave 0 | 修复销毁/共享统计缺陷；收回 `relaxed`/`quality-bypass`；落地 Keycloak 口令与防爆破；刷新清单哈希 | 5 | STAGE1_DONE |
| [S1 规划标准与文件维护审批](stories/S1-规划标准与文件维护审批/README.md) | `2.3.2.1-2`（GAP-08） | Wave 1 | 制度文件表新增极简审批态，上传/替换/删除审批通过才生效或删除，原生效文件不受影响 | 1 | STAGE1_DONE |
| [S2 多源接入与实时采集补齐](stories/S2-多源接入与实时采集补齐/README.md) | `2.3.2.2-1`、`2.3.2.2-2`（GAP-09、10） | Wave 2 / 3 | 补齐 JSON、日志、Kafka MQ 及轻量位点可恢复实时微批采集直落受管 ODS | 4 | STAGE1_DONE |
| [S3 数据填报全链路闭环](stories/S3-数据填报全链路闭环/README.md) | `2.3.2.2-4`（GAP-11 ★未实现） | Wave 3 | 极简 3 表闭环：表单字段定义、任务下发、在线填报入 ODS、汇总统计查询、EasyExcel/POI 模板导入导出 | 5 | STAGE1_DONE |
| [S4 图形加工补齐与脚本真实执行](stories/S4-图形加工补齐与脚本真实执行/README.md) | `2.3.2.2-6`（GAP-12） | Wave 1 / 2 | 图形管道补齐 `SORT` 与 `SPLIT`（不破单 `TARGET`）；脚本替换模拟为 SQL/Python/Shell 真实执行 | 3 | STAGE1_DONE |
| [S5 元数据审批发布与生命周期监控](stories/S5-元数据审批发布与生命周期监控/README.md) | `2.3.2.4-4`、`2.3.2.4-5`（GAP-13、14） | Wave 1 | 单张暂存批次表实现采集先暂存→审批→发布生效；资产概览页补全局生命周期统计卡 | 2 | STAGE1_DONE |
| [S6 敏感识别脱敏与定时增量备份](stories/S6-敏感识别脱敏与定时增量备份/README.md) | `2.3.2.5-2`、`2.3.2.5-3`（GAP-15、16） | Wave 2 | 敏感规则库与抽样扫描监控、批量静态脱敏任务、备份计划定时联动与 PG17 增量备份脚本 | 4 | STAGE1_DONE |
| [S7 标准联动质量规则与预警通知](stories/S7-标准联动质量规则与预警通知/README.md) | `2.3.2.6-1`、`2.3.2.6-2`（GAP-17、18） | Wave 2 | 按标准一键生成质量规则、质量侧拉取标准版本号自动同步；失败更新自身预警状态供工作台/铃铛读取 | 2 | STAGE1_DONE |
| [S8 开放数据服务扩展与CSV交换](stories/S8-开放数据服务扩展与CSV交换/README.md) | `2.3.2.7-2`（GAP-19） | Wave 1 / 2 | 在 `dts-dataservice` 补齐 CSV 交换、元数据查询、数据字典查询及白名单受控单表更新接口 | 4 | STAGE1_DONE |
| [S9 可视化交互扩展与Word报表](stories/S9-可视化交互扩展与Word报表/README.md) | `2.3.2.8-3`、`2.3.2.8-6`（GAP-20、21） | Wave 1 / 3 | 基于内置 `poi-ooxml` 补齐 Word（`.docx`）导出；大屏补齐高亮/选中、显隐、切页、触发器、无 `eval` 转换器、定时器 | 3 | STAGE1_DONE |
| [S10 系统自定义告警监控与日志要素](stories/S10-系统自定义告警监控与日志要素/README.md) | `2.3.2.9-1`（GAP-22） | Wave 2 | 读源状态评估的自定义告警规则与处置、运行概览新增资源/性能监控 Tab、审计日志补齐协议六要素 | 3 | STAGE1_DONE |
| [S11 门户需求收集报表通知与待办集成](stories/S11-门户需求收集报表通知与待办集成/README.md) | `2.1.1-2`（GAP-02） | Wave 1 / 3 | 用户需求反馈单表闭环、纯读状态站内通知中心与顶栏铃铛（新增报表通知）、全量读态待办聚合与外部待办表 | 3 | STAGE1_DONE |
| [S12 实施缺口非功能口径与外部事项承接](stories/S12-实施缺口非功能口径与外部事项承接/README.md) | 其余 12 条实施/联调/非功能 GAP + 原 S12 49 项 | 并行线 | 承接采购域指标/大屏、外部系统联调、信创运行库/集群口径决策、14 份正式文档与外部材料归档 | 4 | STAGE1_ASSETS_DONE |

> **统计核对**：共 **13 Story、43 Task**（`S0–S11` 编码实现 Task **39 个**，`S12` 治理承接 Task **4 个**；全量 144 项 `PG-001～PG-144` / `S10DC-247～S10DC-390` 均映射在 `assets/protocol-gap-task-matrix.csv`）。

---

## 4. Feature 统一测试与四阶段验收标准（遵循原则三）

- **编码阶段**：按 Wave 0 → Wave 1 → Wave 2 → Wave 3 连续完成模块编码（修改既有类/方法前仍须执行 GitNexus `impact`），**不在每个小 Task 后反复运行耗时测试套件**。
- **阶段一（Feature 编码完成后集中测试）**：整个 Feature 编码全部收口后，一次性统一执行：
  1. GitNexus `detect-changes --scope all` 回归影响检查；
  2. 涉及后端模块集中执行编译、单元测试与 PostgreSQL 集成测试；
  3. 前端集中执行 `tsc --noEmit`、`biome check`、`vitest` 与 Chrome 95 `pnpm build`（`LEGACY_BROWSER_BUILD=1`）。
- **阶段二（ARM64 正式构建与交付包）**：在 `116.204.84.99` 从干净 `v2.2.5` 按 `imgversion.conf` 构建并核对校验和。
- **阶段三（容器部署）**：经用户确认后，在 `84.99` / `25.38` 通过正式升级入口部署与健康检查。
- **阶段四（真实页面与业务验收）**：在真实部署环境按协议条款与 144 项 Jira 条件逐项留证。

---

## 5. 原阶段一（本机源码/测试）验证记录（2026-12-02）

| 验证模块 | 执行命令 | 结果 | 说明 |
|---|---|---|---|
| **Shell / 交付清单** | `bash -n bin/dts-backup bin/lib/dts-keycloak-realm.sh bin/verify-delivery-manifest.sh services/dts-pg/init/20-enable-incremental-backup.sh && bash bin/verify-delivery-manifest.sh` | **PASS** | `checked=344 mismatches=0` |
| **`dts-platform`** | `mvn -f source/dts-platform/pom.xml -B test-compile` + 新增与关联单测 + `QueryDatasetVersionJsonbPostgresIT`（PG 17.6 实库） | **PASS** | 1,833 主源码编译通过；单测 56/56 通过；PG 17.6 全量 `master.xml` Liquibase（含 `20261202_01`～`20261202_10`）与完整 Spring Context 启动通过（1/1） |
| **`dts-dataservice`** | `mvn -f source/dts-dataservice/pom.xml -B test` | **PASS** | 全量 85/85 通过（含 CSV/XML、元数据/字典公开接口、受控写入与隔离约束测试） |
| **`dts-analytics`** | `mvn -f source/dts-analytics/pom.xml -B test -Dtest=ReportWordRendererTest,AnalysisResourceExportTest,AnalysisExportPermissionContractTest,AnalysisExportSourceContractTest` | **PASS** | Word（`.docx`）渲染、权限与导出测试 8/8 通过（全量套件中 5 例基线既有失败与本轮改动无关） |
| **`dts-ingestion`** | `TESTCONTAINERS_RYUK_DISABLED=true mvn -f source/dts-ingestion/pom.xml -B test -Dtest="IngestionPreCheckResourceTest,FileUpload*Test,ConnectorCapability*Test,IngestionTask*Test"` | **PASS** | 241/241 通过（含 PG 17.6 实库 `20261202_01_mq_and_realtime_state.xml` Liquibase 迁移与 `.csv.enc` 回归修复） |
| **`dts-admin`** | `TESTCONTAINERS_RYUK_DISABLED=true mvn -f source/dts-admin/pom.xml -B test -Dtest='PortalMenuSeedDefaultsContractTest,*Audit*,*Keycloak*'` + `PlatformAuditObservedCatalogPostgresTest` | **PASS** | 224/224 全通过（含 `portal-menu-seed.json` 菜单契约 25/25、PG 17.6 审计六要素 Liquibase 迁移） |
| **`dts-platform-webapp`** | `pnpm exec tsc --noEmit` + 7 组关联 Vitest + 5 组源码契约测试 + `LEGACY_BROWSER_BUILD=1 pnpm build` | **PASS** | `tsc` 0 错误；Vitest 33/33 通过；源码契约 37/37 通过；Chrome 95 兼容生产构建通过（2m 24s） |
| **`dts-admin-webapp`** | `pnpm exec tsc --noEmit` + `LEGACY_BROWSER_BUILD=1 pnpm build` | **PASS** | `tsc` 0 错误；Chrome 95 兼容生产构建通过（28.25s） |

> 注：本机独立克隆工作区 `/opt/prod/s10/v2.2.5` 未初始化 `.gitnexus/` 索引目录，已通过人工全量符号/调用方检索与跨模块单测、实库迁移及生产构建完成回归核对；阶段二（ARM64 正式构建/交付包）、阶段三（容器部署）、阶段四（真实页面验收）**尚未执行**，待确认后按正式流程推进。

## 剩余工作与验收

先恢复平台启动。采集、填报、规则、通知、监控及对外服务按对应任务的正反样例验收。 [Sprint 113 补齐计划](../../remaining-work.md#f1-协议补齐)
