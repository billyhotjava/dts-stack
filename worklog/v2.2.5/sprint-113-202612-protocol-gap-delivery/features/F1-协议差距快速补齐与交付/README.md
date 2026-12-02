# F1：协议差距快速补齐与交付（Feature / EPIC）

- **稳定标识**：`DTS-V225-PROTOCOL-GAP-DELIVERY`（消化迁移自 `v2.2.4/sprint-109/F1` `DTS-PROTOCOL-UI-REVIEW`）
- **Sprint / 版本**：Sprint 113 / `v2.2.5`
- **建立日期**：2026-12-02
- **状态**：**IN_PROGRESS（二轮复核刷新 · `4f6238c41`）**。一轮 S0–S11 编码、18 项缺陷修复与 4 组缺口补齐已完成；二轮全量复核 [protocol-gap-review-20261202.xlsx](../../../req/protocol-gap-review-20261202.xlsx) 核出 **2 项 P0 + 21 项 P1 研发缺口**（含新增 9 份专项 Task），4 项（GAP-09/18/19/20）转待正式验收。详见 [二轮复核报告](../../review/20261202-v2-gap-review-4f6238c41.md)。
- **核心依据**：
  - 技术协议原件：[docs/req/dts.pdf](../../../../../docs/req/dts.pdf)（18 页扫描件，125 条原文条款）
  - 真实 GAP 对账：[worklog/v2.2.5/req/protocol-gap-review-20261202.xlsx](../../../req/protocol-gap-review-20261202.xlsx)（2026-12-02 复核版，原 29 条编号保留，当前 41 条待处理或确认口径，另有 4 条转待正式验收）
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

## 3. Story 与 Task 总览（13 Story / 52 Task，含二轮新增 9 Task）

| Story | 对应真实 GAP 条款 | 二轮核验状态（`4f6238c41`） | 关键增量范围（极简 + 解耦口径） | Task 数 | 二轮波次 |
|---|---|---|---|---:|---|
| [S0 P0 止血修复与安全门禁回收](stories/S0-P0止血修复与安全门禁回收/README.md) | `2.3.2.4-5`（GAP-14）、`2.3.2.10-1`（GAP-23）、`PG-089` | **IN_PROGRESS（P0 复开：T03/T04）** | `T03` 补创建审批消费/维护者分级放行/归档收回授权；`T04` 补 Keycloak 数值与防爆破全项校验且移除读回为空回退 | 5 | **Wave R2-0** |
| [S1 规划标准与文件维护审批](stories/S1-规划标准与文件维护审批/README.md) | `2.3.2.1-2`（GAP-08）、`2.3.2.4-1`（**GAP-35**）；追踪 `GAP-30` | **IN_PROGRESS（P1：T01 复开 + 新增 T02）** | `T01` 补同原件多替换部分唯一索引与锁校验；**新增 `T02`** 补原生 Excel（`.xlsx/.xls`）数据标准模板与直接导入 | 2 | Wave R2-1 / R2-2 |
| [S2 多源接入与实时采集补齐](stories/S2-多源接入与实时采集补齐/README.md) | `2.3.2.2-1`（GAP-09）、`2.3.2.2-2`（GAP-10）；追踪 `GAP-31/34` | **IN_PROGRESS（T01–T03 转待验；T04 P1 复开）** | `T01–T03`（GAP-09）转正式验收；`T04` 修复带主键同水位低主键漏采与无主键 >10,000 行卡批（联动 F4） | 4 | Wave R2-2 |
| [S3 数据填报全链路闭环](stories/S3-数据填报全链路闭环/README.md) | `2.3.2.2-4`（GAP-11） | **IN_PROGRESS（T01–T04 完成；T05 P1 复开）** | `T05` 阻止校验失败导入覆盖草稿、补 `DATE`/`BOOLEAN` 校验与 CSV 导入、修正旧菜单升级脚本序列与元字段 | 5 | Wave R2-1 |
| [S4 图形加工补齐与脚本真实执行](stories/S4-图形加工补齐与脚本真实执行/README.md) | `2.3.2.2-6`（GAP-12）、`2.3.2.2-8`（**GAP-33**）；追踪 `GAP-32` | **IN_PROGRESS（P1：T01–T03 复开 + 新增 T04）** | `T01–T03` 补脚本沙箱隔离执行器与多目标/可编排节点；**新增 `T04`** 接通数据规则匹配清洗模型与受控预览/执行 | 4 | Wave R2-2 |
| [S5 元数据审批发布与生命周期监控](stories/S5-元数据审批发布与生命周期监控/README.md) | `2.3.2.4-4`（GAP-13）、`2.3.2.4-5`（GAP-14）、`2.3.2.4-2`（**GAP-36**）、`2.3.2.4-6`（**GAP-37**） | **IN_PROGRESS（P0：T02；P1 新增 T03/T04/T05）** | `T02` 补常规事件真实 `data_volume`；**新增 `T03`** 元模型定义与维护；**新增 `T04`** 资产目录超 5,000 过滤下推分页；**新增 `T05`** 重复临时销毁防覆写原状态 | 5 | Wave R2-0 / R2-1 / R2-2 |
| [S6 敏感识别脱敏与定时增量备份](stories/S6-敏感识别脱敏与定时增量备份/README.md) | `2.3.2.5-2`（GAP-15）、`2.3.2.5-3`（GAP-16）、`2.3.2.5-1`（**GAP-38**） | **IN_PROGRESS（P1：T01/02/04 复开 + 新增 T05）** | `T01–T02` 绑定源库采样与脱敏目标表写鉴权/增量行数；`T04` 补无时间列表回落、删行跟踪、应用数据备份与 `--restore`；**新增 `T05`** 全通道行列与脱敏策略统一 | 5 | Wave R2-2 |
| [S7 标准联动质量规则与预警通知](stories/S7-标准联动质量规则与预警通知/README.md) | `2.3.2.6-1`（GAP-17）、`2.3.2.6-2`（GAP-18）、`2.3.2.6-3`（**GAP-39**）、`2.3.2.6-4`（**GAP-40**） | **IN_PROGRESS（T02 转待验；T01 复开 + 新增 T03）** | `T01` 剥离标准规则 SQL 硬编码 `LIMIT 1000` 恢复精确计数与报告通过率；`T02` 转待验；**新增 `T03`** 自动派单至责任人并放通被指派人处理权限 | 3 | Wave R2-1 |
| [S8 开放数据服务扩展与CSV交换](stories/S8-开放数据服务扩展与CSV交换/README.md) | `2.3.2.7-2`（GAP-19） | **STAGE1_DONE（GAP-19 转待正式验收）** | 已有实现，待真实第三方消费方验收 JSON/XML/CSV、拒绝零写入与调用日志（行列一致性由 `S6/T05` 收口） | 4 | 转阶段 4 验收 |
| [S9 可视化交互扩展与Word报表](stories/S9-可视化交互扩展与Word报表/README.md) | `2.3.2.8-3`（GAP-20）、`2.3.2.8-6`（GAP-21）、`2.3.2.8-2`（**GAP-42**）、`2.3.2.8-4`（**GAP-43**）；追踪 `GAP-41/44` | **IN_PROGRESS（T02–T03 转待验；T01 复开 + 新增 T04/T05）** | `T01` 补自建报表/报告工厂 PDF 导出与大屏 PDF 实图/地图渲染；**新增 `T04`** 预设地图离线 GeoJSON 内置化；**新增 `T05`** 多页模板完整复制保存与设计者素材库 | 5 | Wave R2-1 / R2-2 |
| [S10 系统自定义告警监控与日志要素](stories/S10-系统自定义告警监控与日志要素/README.md) | `2.3.2.9-1`（GAP-22） | **IN_PROGRESS（P1：T01–T03 复开）** | 修正 `ingestion`/`dataservice` 探测端口与 `admin` metrics 认证；按规则 ID 全量恢复告警并补对象过滤/窗口统计；三处审计过滤器 `try/finally` 防绕过 | 3 | Wave R2-1 |
| [S11 门户需求收集报表通知与待办集成](stories/S11-门户需求收集报表通知与待办集成/README.md) | `2.1.1-2`（GAP-02） | **IN_PROGRESS（T01/T03 完成；T02 P1 复开）** | `T02` 为 `bi_report_link` 补 `published_at`/`publish_seq`，按实际发布时间与版本化 `sourceId` 推新增报表通知 | 3 | Wave R2-1 |
| [S12 实施缺口非功能口径与外部事项承接](stories/S12-实施缺口非功能口径与外部事项承接/README.md) | 8 项实施联调 + 10 项口径确认 + **GAP-45** + **T059** | **IN_PROGRESS（P1 工程脚本 + 现场材料）** | `T03` 扩充 6 项新增 P2 口径确认；`T04` 补齐 `benchmark-dts-api.sh` 500 QPS 混合 5 分钟稳态门禁（GAP-45）与交付手册主机地址校正（`116.204.25.38`，T059） | 4 | Wave R2-1 / R2-3 |

> **统计核对**：共 **13 Story、52 Task**（`S0–S11` 编码实现 Task **48 个**，`S12` 治理承接 Task **4 个**；二轮相对原 43 Task 净增 9 份专项 Task，全量 144 项 `PG-001～PG-144` / `S10DC-247～S10DC-390` 及全部 45 条 `GAP-01～GAP-45` 均精确映射在 `assets/protocol-gap-task-matrix.csv`）。

---

## 4. Feature 统一测试与四阶段验收标准（遵循原则三）

- **编码阶段**：按 Wave R2-0 → Wave R2-1 → Wave R2-2 连续完成模块编码，**不在每个小 Task 后反复运行耗时测试套件**。
- **阶段一（波次/Feature 编码完成后集中测试）**：整个波次/Feature 编码全部收口后，一次性统一执行：
  1. 涉及后端模块集中执行编译、`modernizer`、单元测试与 PostgreSQL 17.6 集成测试；
  2. 双前端集中执行 `tsc --noEmit`、`vitest` 与 Chrome 95 `LEGACY_BROWSER_BUILD=1` 生产构建及脚本语法检查。
- **阶段二（ARM64 正式构建与交付包）**：在旧鲲鹏 `116.204.25.38`（`/opt/s10-stack/v2.2.5`）从干净 `v2.2.5` 按 `imgversion.conf` 构建并核对校验和。
- **阶段三（容器部署）**：经用户确认后，在 `116.204.25.38:/data/dts-stack` 通过正式升级入口部署与健康检查。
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

按 [二轮复核报告](../../review/20261202-v2-gap-review-4f6238c41.md) 与 [Sprint 113 补齐计划](../../remaining-work.md#2-f1-协议补齐剩余清单按-story-映射-45-条-gap) 依次收口 Wave R2-0（P0：GAP-14/23）、Wave R2-1（P1 低成本修补）与 Wave R2-2（P1 深度功能闭环），完成后统一测试并在旧鲲鹏 `116.204.25.38` 走正式构建、部署与真实验收。
