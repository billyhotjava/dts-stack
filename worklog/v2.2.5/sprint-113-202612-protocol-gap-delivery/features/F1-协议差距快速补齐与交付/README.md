# F1：协议差距快速补齐与交付（Feature / EPIC）

- **稳定标识**：`DTS-V225-PROTOCOL-GAP-DELIVERY`（消化迁移自 `v2.2.4/sprint-109/F1` `DTS-PROTOCOL-UI-REVIEW`）
- **Sprint / 版本**：Sprint 113 / `v2.2.5`
- **建立日期**：2026-12-02（最新刷新：2026-12-03）
- **状态**：**STAGE1_DONE（G2 100% DONE · `origin/v2.2.5 @ 83ef41ca3` · 含 16 份正式交付文档与 Batch R6-1/R6-2 对抗审计加固；G3/G4 PENDING）**。自二轮复核基线 `4f6238c41` 以来，已连续完成 `01d6180f1`、`5f8ee964d`、`0e0df46c8`、`96d1e7b9a`、`8924551d0`、`4cfd63680`、`c6fcc9eab`、`d413da9a8`、`b226dfb35` 全部 9 轮提交以及 Batch R5-2 16 份正式交付文档补齐；S0–S12 共 13 个 Story、52 份 Task 的全部本机可交付代码、UI、Liquibase 迁移、运维/压测/HA 脚本、7 套离线 dbt 模型交付包（含 `pjm` r8 重打包与 `procurement` r1 + 16 条采购域质量规则 + 3 套采购域驾驶舱，`verify-delivery-manifest.sh` `checked=383 missing=0 mismatches=0`）及 16 份正式文档底稿均已 100% 完成并通过本机验证。阶段 2（G3：鲲鹏 `116.204.25.38` ARM64 正式构建）、阶段 3（`/data/dts-stack` 容器部署）与阶段 4（G4：真机页面验收、外部系统与四库联调、500 QPS 实机压测、甲方书面口径确认与第三方安全测评）均严格标注为 **PENDING / 未执行**。
- **核心依据**：
  - 技术协议原件：[docs/req/dts.pdf](../../../../../docs/req/dts.pdf)（18 页扫描件，125 条原文条款）
  - 真实 GAP 对账：[worklog/v2.2.5/req/protocol-gap-review-20261202.xlsx](../../../req/protocol-gap-review-20261202.xlsx)（2026-12-02 复核版，45 条真实 GAP `GAP-01`～`GAP-45` 与 144 项 `PG-001`～`PG-144`）
  - 全套 16 份正式交付文档索引：[docs/delivery-v2.2.5/README.md](../../../../../docs/delivery-v2.2.5/README.md)
  - 历史审计基线：[二轮复核报告（`4f6238c41`）](../../review/20261202-v2-gap-review-4f6238c41.md)｜[历史原型参考（v2.2.4/sprint-109/F1）](../../../../v2.2.4/sprint-109-202611-protocol-ui-review/features/F1-协议差距界面补齐与评审/README.md)
  - 配套工程资产：
    - [144 项全量追溯矩阵（CSV，已刷新至 `b226dfb35` + R5-2）](assets/protocol-gap-task-matrix.csv)
    - [前后端源码核验、状态通信协议与极简复用基线](assets/architecture-and-reuse-baseline.md)

---

## 1. 三大核心工程原则（本 Feature 全局遵循）

1. **大模块不耦合，纯状态通信（State-Pull）**：
   - 每个大模块（标准、接入、填报、建模/加工、元数据/生命周期、安全/备份、质量、数据服务、BI/大屏、运维、工作台门户）**只写入并维护自身状态表**，绝不向其他大模块推送消息、写对方表或注册跨模块强耦合事件总线。
   - 需要跨模块协作的场景一律改为**消费方只读拉取源模块状态**：

| 消费方模块 | 读取的源模块状态（只读查询，零反向写入） | 业务效果 |
|---|---|---|
| **工作台待办（`S11/T03`）** | 读取：数据访问申请 `PENDING`、生命周期 `PENDING`、标准附件 `PENDING_*`、元数据暂存 `PENDING`、填报派发 `PENDING`、质量预警 `OPEN`、运维告警 `OPEN`、外部待办 `OPEN` | 全平台统一待办汇总，各源模块完全无需感知工作台 |
| **站内通知中心（`S11/T02`）** | 读取：近 30 天已发布报表/大屏（`bi_report_link.published_at`/`publish_seq`）、质量预警 `OPEN`（含转派责任人）、运维告警 `OPEN`、需求回复状态、填报/审批 `PENDING`，结合自身唯一轻量表 `platform_notification_read`（用户已读回执）计算未读 | 新增报表通知与各类提醒零推送、零 Outbox、零重复消息 |
| **数据质量规则（`S7/T01`）** | 读取：`DataStandard` 当前版本号与字段约束（对比 `gov_rule.synced_standard_version`），发现版本推进时由质量模块自身自动同步规则 | 数据标准模块完全不感知质量模块，零循环依赖 |
| **规则匹配清洗（`S4/T04`）** | `QualityRuleCleansingService` 按需读取质量规则与模型定义，在授权范围内预览并受控清洗 `ods_*` 数据并写 `GovDataEditLog` | 建模与质量模块松耦合，清洗可审计可回溯 |
| **运维告警评估（`S10/T01`）** | 读取：`infra_external_run_log`、`gov_quality_run`、`security_backup_run` 与 JVM/OS 实时指标，更新自身 `ops_alert_event` 状态 | 采集/质量/备份模块无需调用运维告警接口 |
| **生命周期统计（`S0/T01–02`、`S5/T02`）** | 读取：`catalog_dataset`、`catalog_classification_access_binding`、`catalog_destruction_proof`（`SUCCEEDED`）并经 `CatalogDatasetVolumeResolver` 实时聚合真实 `data_volume` | 各阶段只维护自身状态，监控面板统一按状态汇总 |
| **敏感分类与脱敏（`S6/T01–02/05`）** | 敏感扫描维护自身 `security_sensitive_finding`（`PENDING/CONFIRMED/IGNORED`），批量脱敏与统一 `DatasetRowColumnPolicyEvaluator`（含 `dts-analytics` `/policy`）按需消费策略 | 模块内自闭环，6 通道行列脱敏口径一致 |

2. **功能先简单，满足协议要求即可**：
   - 不做重型低代码表单 IDE、不引入 Debezium/Flink/Airbyte/Spark 新集群、不破坏单 `TARGET` 模型契约、不造复杂 Outbox 重试或独立审批流引擎；
   - 每项能力用**最少的新表、最简的 UI 嵌入、最直观的闭环**精准覆盖 `docs/req/dts.pdf` 条款。

3. **做完一个 Feature 才统一测试**：
   - 编码阶段按波次连续推进，待每个波次/Feature 编码收口后一次性集中执行编译、单元测试、PG 17.6 集成测试、契约测试与 Chrome 95 `LEGACY_BROWSER_BUILD=1` 生产构建验证。

---

## 2. 已确认并落地的极简工程决策（D-01～D-06）

| 决策 ID | 涉及范围 | 确认并落地执行方案 | 状态 |
|---|---|---|---|
| **D-01** | 数据填报菜单位置（`S3` / `PG-011～015`） | 在 `portal-menu-seed.json`「数据集成」下新增「数据填报」二级入口（`/foundation/data-sources/filling`），4 个简洁页签（表单/任务/填报/汇总导入导出）+ 存量库幂等迁移 | **已落地（`0e0df46c8`）** |
| **D-02** | 实时采集实现方式（`S2/T04` / `PG-008`） | 极简方案：在 `dts-ingestion` 用轻量后台轮询微批（秒级消费内置 `dts-kafka` 实时流 + 数据库 PK 有界回看 Upsert / PG `ctid` 排空，位点落库可断点恢复），**不引入 Debezium/Airbyte/Flink** | **已落地（`96d1e7b9a` / `d413da9a8`）** |
| **D-03** | 图形拆分 `SPLIT` 语义（`S4/T02` / `PG-022`） | 保持既有单 `TARGET` dbt 架构兼容并增补轻编排层，`SPLIT` 支持按分隔符拆列与条件分支输出及多目标编排 | **已落地（`8924551d0` / `4cfd63680`）** |
| **D-04** | 默认放行开关回收与审批流（`S0/T03`、`S1/T01`、`S5/T01`） | 生产默认回收 `relaxed=false`、`quality-bypass=false`，强制创建审批消费/维护者分级放行/归档收回；标准附件与元数据暂存各自维护极简 `approval_status` + 部分唯一索引防双活 | **已落地（`5f8ee964d` / `c6fcc9eab`）** |
| **D-05** | 脚本真实执行（`S4/T03` / `PG-028`） | `SQL` 走受控 `PgStatementExecutor` 限时真实执行；`PYTHON`/`SHELL` 经受控沙箱执行器/Airflow 实跑并回传真实 stdout/stderr 与退出码，不引入独立 Spark 集群 | **已落地（`8924551d0` / `4cfd63680`）** |
| **D-06** | Keycloak 安全默认基线（`S0/T04` / `PG-061～062`） | 在 `realm-dts.json`、`dts-keycloak-realm.sh` 与 `bin/dts-keycloak-apply-security-policy.sh` 固化口令复杂度（≥10、大小写+数字+特殊字符、历史 5 次）与防爆破（5 次锁 15 分钟），管理端数值正则全项校验且 fail-closed | **已落地（`4f6238c41` / `5f8ee964d`）** |

---

## 3. Story 与 Task 总览（13 Story / 52 Task — 阶段 1 100% DONE）

| Story | 对应真实 GAP 条款 | 当前状态（`b226dfb35` + R5-2） | 阶段 1 最终落地提交与核心成果 | Task 数 | 阶段 2–4 待办 |
|---|---|---|---|---:|---|
| [S0 P0 止血修复与安全门禁回收](stories/S0-P0止血修复与安全门禁回收/README.md) | `GAP-14`、`GAP-23`、`PG-089` | **STAGE1_DONE（G2 PASS）** | `5f8ee964d`、`c6fcc9eab`、`b226dfb35`：生命周期六阶段审批/销毁与共享真实量、Keycloak 全项 fail-closed 校验与加固脚本、`verify-delivery-manifest.sh`（`checked=383 missing=0 mismatches=0`） | 5 | 阶段 3 加固 `S10` realm + 阶段 4 实机复核 |
| [S1 规划标准与文件维护审批](stories/S1-规划标准与文件维护审批/README.md) | `GAP-08`、`GAP-35`、`GAP-30` | **STAGE1_DONE（G2 PASS）** | `5f8ee964d`、`96d1e7b9a`、`c6fcc9eab`、`d413da9a8`、`b226dfb35`：标准附件部分唯一索引防双活、原生 `.xlsx/.xls/.csv` 数据与元数据标准直导、多层级主题域（`20261202_18`） | 2 | 阶段 4 实机验收与甲方分类口径确认 |
| [S2 多源接入与实时采集补齐](stories/S2-多源接入与实时采集补齐/README.md) | `GAP-09`、`GAP-10`、`GAP-31`、`GAP-34` | **STAGE1_DONE（G2 PASS）** | `96d1e7b9a`、`4cfd63680`、`d413da9a8`：PK 回看 Upsert + PG `ctid` 排空、API 业务键 Upsert、Kafka Upsert/SSL、结构化/JSONB/非结构化文件资产库（`20261202_19`）与策略能力矩阵 | 4 | 阶段 4 真实源断线续采与范围确认 |
| [S3 数据填报全链路闭环](stories/S3-数据填报全链路闭环/README.md) | `GAP-11` | **STAGE1_DONE（G2 PASS）** | `e14a6bb25`、`0e0df46c8`：表单/任务/填报/汇总全闭环、校验失败禁覆写草稿、`DATE`/`BOOLEAN` 校验、CSV 导入、存量库 `portal_menu` 幂等迁移 | 5 | 阶段 4 存量升级与 Chrome 95 实机验收 |
| [S4 图形加工补齐与脚本真实执行](stories/S4-图形加工补齐与脚本真实执行/README.md) | `GAP-12`、`GAP-33`、`GAP-32` | **STAGE1_DONE（G2 PASS）** | `96d1e7b9a`、`8924551d0`、`4cfd63680`、`d413da9a8`、`b226dfb35`：沙箱脚本执行、多目标/`SCRIPT`/`QUERY`/`BULK_LOAD` 轻编排、规则匹配清洗、多源融合引导与护栏 | 4 | 阶段 4 真实多库融合与脚本执行验收 |
| [S5 元数据审批发布与生命周期监控](stories/S5-元数据审批发布与生命周期监控/README.md) | `GAP-13`、`GAP-14`、`GAP-36`、`GAP-37` | **STAGE1_DONE（G2 PASS）** | `5f8ee964d`、`0e0df46c8`、`96d1e7b9a`、`c6fcc9eab`：元模型 5 表（`20261202_14`）与维护 UI、目录 SQL 下推分页突破 5,000 上限、防重复临时销毁覆写、真实 `data_volume` | 5 | 阶段 4 严格模式生命周期实机验收 |
| [S6 敏感识别脱敏与定时增量备份](stories/S6-敏感识别脱敏与定时增量备份/README.md) | `GAP-15`、`GAP-16`、`GAP-38` | **STAGE1_DONE（G2 PASS）** | `4f6238c41`、`8924551d0`、`4cfd63680`、`c6fcc9eab`、`b226dfb35`：源库采样与脱敏写鉴权、JDBC 增量回落+删行跟踪、`bin/dts-backup` `app-data.tar.gz` + `--restore`、6 通道统一行列脱敏含 `dts-analytics` `/policy` | 5 | 阶段 4 跨通道越权实测与隔离恢复演练 |
| [S7 标准联动质量规则与预警通知](stories/S7-标准联动质量规则与预警通知/README.md) | `GAP-17`、`GAP-18`、`GAP-39`、`GAP-40` | **STAGE1_DONE（G2 PASS）** | `5f8ee964d`、`4cfd63680`、`d413da9a8`：剥离 `LIMIT 1000` 恢复精确统计与报告通过率、自动派单与被指派人处理、质量预警恢复时间戳与转派通知 | 3 | 阶段 4 违规/恢复样本实机闭环 |
| [S8 开放数据服务扩展与CSV交换](stories/S8-开放数据服务扩展与CSV交换/README.md) | `GAP-19` | **STAGE1_DONE（G2 PASS）** | `4cfd63680`：开放元数据/字典/受控写入接线、JSON/XML/CSV 三格式交换与统一行列脱敏单测全过 | 4 | 阶段 4 真实第三方消费方联调验收 |
| [S9 可视化交互扩展与Word报表](stories/S9-可视化交互扩展与Word报表/README.md) | `GAP-20`、`GAP-21`、`GAP-41`、`GAP-42`、`GAP-43`、`GAP-44` | **STAGE1_DONE（G2 PASS）** | `0e0df46c8`、`8924551d0`、`c6fcc9eab`、`d413da9a8`：36 套离线 GeoJSON 地图、多页模板持久化与素材库、报告/卡片/语义卡片/大屏 PDF 与 Word 导出、指标扩展属性（`20261202_17`）、公开屏缩放与 6 类交互 | 5 | 阶段 4 多终端与 Chrome 95 实机验收 |
| [S10 系统自定义告警监控与日志要素](stories/S10-系统自定义告警监控与日志要素/README.md) | `GAP-22` | **STAGE1_DONE（G2 PASS）** | `0e0df46c8`、`4cfd63680`、`c6fcc9eab`：修复探测端口与内部令牌、按规则 ID 全量告警恢复与时间窗口、三处审计过滤器防绕过 | 3 | 阶段 4 异常/拒访审计样本抽查验收 |
| [S11 门户需求收集报表通知与待办集成](stories/S11-门户需求收集报表通知与待办集成/README.md) | `GAP-02`、`PG-077`（`T067`） | **STAGE1_DONE（G2 PASS）** | `4f6238c41`、`5f8ee964d`、`c6fcc9eab`、`b226dfb35`：需求反馈、外部待办聚合、`bi_report_link` `published_at`/`publish_seq` 新增报表通知、在线帮助中心全量更新至 v2.2.5 | 3 | 阶段 4 多系统 SSO/外部待办实机联调 |
| [S12 实施缺口非功能口径与外部事项承接](stories/S12-实施缺口非功能口径与外部事项承接/README.md) | `GAP-01/03/04/05/06/07/24～29/45` + 外部履约 | **STAGE1_DONE（工程/包/16 文档底稿就绪；G3/G4 PENDING）** | `4cfd63680`、`c6fcc9eab`、`d413da9a8`、`b226dfb35` + R5-2：7 套离线 dbt 包（含 `pjm` r8、`procurement` r1 + 16 质量规则 + 3 大屏）、多库方言、`docker-compose.ha.yml` + `bin/dts-ha-check.sh`、`dts-mdm` 容器化、`benchmark-dts-api.sh` 500 QPS 门禁及全套 16 份正式交付文档底稿 | 4 | **仅剩 G3 构建出包 + G4 现场联调/压测/甲方签收/第三方测评** |

> **统计核对**：共 **13 Story、52 Task**（`S0–S11` 编码实现 Task **48 个**，`S12` 治理承接 Task **4 个**；全量 144 项 `PG-001～PG-144` / `S10DC-247～S10DC-390` 及全部 45 条 `GAP-01～GAP-45` 均精确映射在 [assets/protocol-gap-task-matrix.csv](assets/protocol-gap-task-matrix.csv)）。

---

## 4. 四阶段验收状态（严格分阶段报告）

| 阶段 | 状态 | 说明 |
|---|---|---|
| **阶段 1（本机源码、测试、离线包与 16 份文档底稿 — G2）** | **100% DONE（PASS）** | `01d6180f1` → `b226dfb35` + R5-2 全部完成并通过后端单测/PG 17.6 集成测试/契约测试、双前端 `tsc`/`vitest`/Chrome 95 `LEGACY_BROWSER_BUILD=1` 生产构建、脚本校验及 `bin/verify-delivery-manifest.sh`（`checked=383 missing=0 mismatches=0`）。 |
| **阶段 2（远程鲲鹏 `116.204.25.38` ARM64 正式构建与出包 — G3）** | **PENDING（未执行）** | 待旧鲲鹏 `116.204.25.38` SSH 恢复后，在 `/opt/s10-stack/v2.2.5` 干净工作区按正式 `imgversion.conf` 构建全量 ARM64 镜像与两套软件安装介质。 |
| **阶段 3（纯部署目录 `116.204.25.38:/data/dts-stack` 容器部署 — G4 前置）** | **PENDING（未执行，须经用户确认）** | 待阶段 2 正式出包并经用户确认后升级部署、执行 Keycloak `S10` realm 安全加固与升级健康检查。 |
| **阶段 4（真实页面验收、实机压测、外部联调、甲方确认与第三方测评 — G4）** | **PENDING（未执行）** | 按 144 项 Jira/PG 与 [08-acceptance-test-and-external-signoff-ledger.md](../../../../../docs/delivery-v2.2.5/08-acceptance-test-and-external-signoff-ledger.md) 逐项在真实环境与客户现场取证签收。 |

---

## 5. 阶段一（本机源码/测试/清单）累计验证摘要（`01d6180f1` → `b226dfb35`）

| 验证模块 | 执行命令与范围 | 结果 | 说明 |
|---|---|---|---|
| **Shell 脚本 / HA / 交付清单** | `bash -n bin/dts-backup bin/dts-ha-check.sh bin/dts-keycloak-apply-security-policy.sh docs/delivery-v2.2.5/scripts/benchmark-dts-api.sh` + `bin/dts-ha-check.sh --config-only` + `bash bin/verify-delivery-manifest.sh` | **PASS** | 脚本语法与 HA 配置静态核验通过；交付清单校验 **`checked=383 missing=0 mismatches=0`**（7 套离线 dbt 包 + 16 条采购域质量规则 + 3 套采购大屏） |
| **`dts-platform`** | 累计 `mvn -f source/dts-platform/pom.xml -B test`（含 PG 17.6 Liquibase `20261202_01`～`20261202_19` 迁移、`SubjectDomainHierarchyTest`、`UnstructuredAssetServiceTest`、`ConnectorRegistryServiceTest`、`ModelSpecSourceValidationAdapterTest`、`PjmR8DeliveryPackageContractTest`、`ProcurementDeliveryPackageContractTest`、`ProcurementGovernanceAssetsContractTest`、`PlatformNotificationAndQualityAlertConvergenceTest` 等） | **PASS** | 编译、`modernizer`、单测、PG 17.6 实库迁移与 7 套包/采购域契约测试全通过 |
| **`dts-dataservice`** | `mvn -f source/dts-dataservice/pom.xml -B test` | **PASS** | 全量通过（含 JSON/XML/CSV、开放元数据/字典/受控写入、6 通道行列脱敏与 MDM 隔离约束） |
| **`dts-analytics`** | 累计定向与权限导出单测（含 `MbqlToSqlServiceTest`、`QueryPermissionServiceTest`、`GovernedBiUpgradeContractTest`、`ReportWordRendererTest`、`AnalysisResourceExportTest`、卡片/大屏 PDF 与 `/policy` 接入） | **PASS** | 全部新增与回归测试通过 |
| **`dts-ingestion`** | 累计单测与 PG 17.6 实库测试（含 `RealtimeIngestionRunner`、`ConnectorCapabilityServiceTest`、`ApiBusinessKeyUpsertTest`、`KafkaIngestionServiceUnitTest`、文件/JSON/日志/JSONB 接入） | **PASS** | 全部通过（含断点防漏采、API/Kafka Upsert+SSL） |
| **`dts-admin`** | `PortalMenuSeedDefaultsContractTest`、`*Audit*`、`*Keycloak*`、`PlatformAuditObservedCatalogPostgresTest` | **PASS** | 全通过（含 `portal-menu-seed.json` 菜单契约、Keycloak 全项 fail-closed 校验与审计六要素 PG 17.6 迁移） |
| **`dts-platform-webapp`** | `pnpm exec tsc --noEmit` + Vitest（含 `HelpCenter.test.tsx`、`helpTopics.test.ts`、`MetadataStandardImportModal.test.tsx`、`SuggestedIngestionActionButton.test.tsx`、`SubjectDomainHierarchy.test.tsx` 及源码契约测试）+ `LEGACY_BROWSER_BUILD=1 pnpm build` | **PASS** | `tsc` 0 错误；Vitest 与契约测试全通过；Chrome 95 兼容生产构建通过 |
| **`dts-admin-webapp`** | `pnpm exec tsc --noEmit` + `LEGACY_BROWSER_BUILD=1 pnpm build` | **PASS** | `tsc` 0 错误；Chrome 95 兼容生产构建通过 |

> 完整后续 G3/G4 退出清单详见 [remaining-work.md](../../remaining-work.md) 与 [docs/delivery-v2.2.5/08-acceptance-test-and-external-signoff-ledger.md](../../../../../docs/delivery-v2.2.5/08-acceptance-test-and-external-signoff-ledger.md)。
