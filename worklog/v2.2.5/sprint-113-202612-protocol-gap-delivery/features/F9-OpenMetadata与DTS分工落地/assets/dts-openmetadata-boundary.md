# DTS 与 OpenMetadata 分工界面

编制日期 2026-12-05。源码事实核对版本为本机 `v2.2.5 @ ecfa3806a`。OpenMetadata（下称 OM）部署版本为 `openmetadata/server:1.11.5`。OM 自身能力的描述来自产品通用认识，未在 DTS 部署实例上逐项验证，落地前由 `V225-F9/S1/T02` 核对。

## 1. 结论

OM 做后台的采集和解析引擎，DTS 做唯一的用户界面和治理决策方。每类信息只认一个主，数据以 OM 流向 DTS 为主。

本分工沿用既有决策，不新开方向：

- `worklog/v2.2.3/archi/sprint-23-202605/README.md:18-33`：OM 是技术资产主目录，DTS 是治理扩展层和权限、审计、业务血缘覆盖层；页面不直接依赖实时 OM 接口；不双写同一事实。
- `worklog/v2.2.3/archi/sprint-85-202608-data-asset-experience-convergence/README.md:27`（ADR-85-04）：血缘以 DTS 本地影响链为唯一展示引擎，OM 血缘缓存只作同步证据。
- `worklog/v2.2.3/archi/sprint-90-202608-data-lineage-governance-closure/README.md:23-30`（ADR-90-01/04/08）：`catalog_dataset_lineage` 与 `catalog_column_lineage` 是血缘唯一事实源；采集写入不覆盖人工核验结论；字段血缘解析器升级顺延。

## 2. 分工表

| 信息或能力 | 以谁为准 | OM 负责 | DTS 负责 | 本 Feature 是否涉及 |
| --- | --- | --- | --- | --- |
| 技术元数据（库、表、字段、类型） | OM | 定期扫描数仓并存储 | 定时同步到本地缓存，经审批后生效，按权限过滤展示 | S2 |
| 数据探查（行数、空值、唯一值） | OM | 运行探查并存储计数类结果 | 同步并在资产详情展示 | S3 |
| 字段级血缘解析 | DTS 血缘表 | 解析 dbt 和视图 SQL，产出候选关系 | 评估后导入自己的血缘表，统一展示 | S4 |
| 业务血缘（接入任务、指标、报表） | DTS | 不参与 | 全部 | 否 |
| 业务术语 | DTS | 不参与 | 定义、版本、审核 | S1/T04 只处理失效入口 |
| 质量规则、运行、工单、上线前检查 | DTS | 只接收 dbt 测试结果作佐证 | 全部 | 否 |
| 密级、归属部门、负责人、主题域、生命周期 | DTS | 不参与，也不回写 | 全部 | 否 |
| 数据接入、加工、调度、BI、数据服务 | DTS | 不参与 | 全部 | 否 |
| 数据权限、脱敏、审计、备份、三员管理 | DTS | 不参与 | 全部 | 否 |
| 达梦等信创库的元数据 | DTS | 没有对应连接器 | 用平台自带的 JDBC 结构采集 | 否，见 F7 |

## 3. 边界规则

| 编号 | 规则 | 验证方式 |
| --- | --- | --- |
| R1 | 用户只进 DTS 界面。OM 界面只给管理员运维排查。 | 页面无跳转 OM 的业务入口 |
| R2 | 页面读 DTS 本地缓存，不实时调 OM。OM 停止时页面可用，只是数据不更新。 | 停掉 OM 容器后走查资产目录、详情、血缘 |
| R3 | 谁能看由 DTS 决定。同步来的数据经 DTS 聚合接口按权限过滤。 | 无权限账号看不到未授权资产的字段、探查结果和血缘 |
| R4 | DTS 写 OM 只保留一处：创建采集任务时登记源表到目标表的血缘并创建元数据采集流水线。治理属性不回写。 | 修改密级、负责人后核对 OM 无对应变更 |
| R5 | 血缘只有一张图。OM 血缘是输入来源之一，不单独渲染。 | 资产详情与血缘页不出现第二张图 |
| R6 | OM 里有、DTS 未认领的表进入待治理状态，不隐藏。 | 沿用现有待治理入口 |
| R7 | 元数据采集审批已开启的现场，自动同步同样先进入待审批，不绕过审批。 | 定时同步后出现待审批批次而非直接生效 |
| R8 | 数据内容不进 OM。探查只保留计数和比例，关闭样例数据。 | 核对 OM 中无样例行和取值类统计 |

## 4. 现状事实

以下是实施前（`ecfa3806a`）的现状。第 1、2、5 条已由提交 `c4f9a375e` 改变，见 S2 各任务的实际结果。

| # | 事实 | 证据位置 | 影响任务 |
| --- | --- | --- | --- |
| 1 | 表同步只请求一页，条数上限 500，默认 200，没有翻页。 | `OpenMetadataAssetSyncService.java:43,117`、`OpenMetadataClient.java:129-158` | S2/T01 |
| 2 | 表同步和血缘同步只有手工接口入口，没有定时调用。 | `CatalogAssetPortalResource.java:533,553` | S2/T02 |
| 3 | 平台已有按 cron 触发的结构采集定时任务，覆盖 JDBC 和 Inceptor，不含 OM。默认 cron 为每天 03:00。 | `CatalogAutoSyncJob.java:40-63`、`CatalogFeatureProperties.java:38` | S2/T02 |
| 4 | 审批开启时同步结果进入待审批批次，提交人取当前用户，无用户时为 `system`；审批人不能与提交人相同。批次没有按来源去重。 | `OpenMetadataAssetSyncService.java:135-174`、`MetadataStagingApprovalService.java:83-108,198` | S2/T02 |
| 5 | 同步只新增和更新缓存，OM 中已删除的表不会在 DTS 标记。 | `OpenMetadataAssetSyncService.java:220-256,329-358` | S2/T01 |
| 6 | 平台多副本时定时任务会重复执行，方案待决策（R3-08）。代码里已有 `pg_try_advisory_xact_lock` 用法。 | `review/20261204-v3-architecture-gap-review-9bb2c8bf4.md` A3、`OdsPreparationRepository.java:260` | S2/T02 |
| 7 | 元数据管理页定位是资产治理，页面契约测试禁止它出现采集任务、采集历史和手工同步入口。采集任务、触发、运行历史和诊断在数据源结构采集页，已覆盖 JDBC 和 Inceptor，运行记录存 `infra_catalog_sync_run`。 | `MetadataManagementPage.source-contract.test.ts:29-50`、`MetadataPage.tsx`、`CatalogSyncResource.java` | S2/T02、S2/T03 |
| 8 | 表和字段缓存都有探查结果字段。审批路径按七个计数类字段的白名单保留；未开启审批的直接同步路径原样保存 OM 返回的完整探查结果和原始 JSON，没有过滤。 | `OpenMetadataColumnCache.java:42`、`OpenMetadataAssetSyncService.java:52-54,199-207,352-353,398-399` | S3/T03 |
| 9 | 资产详情只展示表级行数和最近采样时间，字段级结果只在原始 JSON 块里。 | `DatasetDetailPage.tsx:491-550`、`DatasetSchemaContractTab.tsx:133` | S3/T03 |
| 10 | OM 采集配置只有结构采集和 dbt 结果导入，没有探查配置。采集容器是一次性运行。 | `services/dts-openmetadata/ingestion/postgres.yml`、`dbt.yml`、`docker-compose-app.yml` 的 `dts-openmetadata-ingestion` 段 | S3/T02 |
| 11 | 采集服务创建采集任务时会在 OM 建数据库服务和类型为 `metadata` 的采集流水线，默认每小时一次。 | `OpenMetadataAdapter.java:173-258`、`IngestionTaskResource.java:711,727`、`init.sh:951` | S1/T02、S3/T02 |
| 12 | OM 血缘按单个资产手工同步到缓存表，资产详情只显示条数。 | `OpenMetadataAssetSyncService.java:259-316`、`DatasetDetailSupportTabs.tsx:196-258` | S4/T02、T03 |
| 13 | DTS 自己的字段血缘来自 dbt 结果：按输出表达式匹配上游字段名记为 `PARSED`，同名字段记为 `INFERRED`。匹配用正则，能识别带表别名的引用。 | `DbtAssetSyncService.java:455-540`、`DbtSqlProjectionParser.java:42-64` | S4/T01 |
| 14 | 表级血缘当前有效记录按上游、下游、关系类型唯一。 | `20260501_04_catalog_lineage_time_travel.xml:40-41` | S4/T01、T02 |
| 15 | 血缘导入页现有两个来源：同步 Addax 血缘、导入 dbt manifest。 | `LineageImportPage.tsx:12-53` | S4/T03 |
| 16 | 术语页的“同步至 OpenMetadata”按钮永久禁用。DTS 术语已有别名、版本和审核。 | `GlossaryPage.tsx:385-387`、`ModelingGlossaryTerm`、`ModelingGlossaryTermVersion`、`ModelingGlossaryTermReview` | S1/T04 |
| 17 | OM 服务名默认值是 `hive`，服务类型默认 `Postgres`。访问令牌默认为空，由现场注入。 | `init.sh:925-926,944`、`application.yml:390-400`、`docker-compose-app.yml:273-275` | S1/T03 |
| 18 | Elasticsearch 只被 OM 的两个容器依赖。 | `docker-compose-app.yml:850-856,1061,1175` | 记录成本，不在本期处理 |
| 19 | OM 没有配置统一认证，使用自带账号，入口前置平台转发鉴权。 | `docker-compose-app.yml` 的 `dts-openmetadata` 段 | R1 |
| 20 | 平台侧的禁止采集库清单没有配置项，同步时不会按库过滤；禁止清单只在 OM 采集脚本里生效。 | `OpenMetadataProperties.java` 的 `forbiddenDatabases`、`application.yml:390-403`、`run-postgres-ingestion.sh` | S3/T01 |

## 5. 待确认事项与结论

2026-12-05 用户确认按建议执行，记为 `V225-F9/S1/T01` 的结论。D5、D6 的原则已确认，具体数值仍由对应任务实测后给出。

| 编号 | 事项 | 结论 | 落地情况 |
| --- | --- | --- | --- |
| D1 | 定时同步默认是否开启、执行周期 | 默认关闭，由部署配置 `DTS_PLATFORM_OPENMETADATA_AUTO_SYNC_ENABLED` 开启；周期与结构采集共用同一个 Cron，默认每天 03:00；同时受结构采集页“自动采集”总开关控制 | S2/T02 已实现 |
| D2 | 审批开启的现场，自动产生的待审批批次由谁审批 | 沿用现有元数据审批角色；定时同步发现已有同来源待审批批次时不再新增 | S2/T02 已实现 |
| D3 | 多副本下的防重复 | R3-08 未决策前使用数据库事务级锁，拿不到锁的实例跳过且不留运行记录 | S2/T02 已实现 |
| D4 | OM 中已删除的表在 DTS 如何处理 | 只标记“源端已不存在”，不进审批、不下线、不删除，治理属性保留；表重新出现时自动恢复 | S2/T01 已实现 |
| D5 | 探查范围、采样比例、执行窗口 | 只探查数仓库，避开加工调度窗口；具体值按现场数据量实测 | 待 S3/T01 |
| D6 | OM 字段血缘是否接入 | 不预设，由对比评估结论决定；判定阈值在评估出数据后确认 | 待 S4/T01 |
| D7 | 服务名 `hive` 是否改名 | 存量现场不改，只在文档中说明 | 待 S1/T03 |
| D8 | 术语页禁用按钮是否移除 | 移除，术语由 DTS 自管 | S1/T04 已实现 |

## 6. 不做的事

- 不开放 OM 界面给业务用户，不把权限、脱敏、审计迁到 OM。
- 不把质量规则、术语、密级、负责人写入 OM。
- 不替换 DTS 现有血缘图和字段血缘解析，只增加一个输入来源。
- 不把 OM 改成可选组件。是否精简部署另行评估。
- 不处理达梦结果库的元数据，由平台 JDBC 结构采集承担，见 [F7](../../F7-PostgreSQL结果同步达梦/README.md)。
