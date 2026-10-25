# F2 旧 PJM 数仓数据与新模型重建：复核记录（2026-10-25）

范围：sprint107 F2 第三条线（T13–T17）的设计依据。只读核对，未改库、未构建、未部署。

## 1. 结论

1. 84.99 用旧库（20261023 备份恢复）导入 PJM 包 `pjm-dbt-model-20261020-r2-integrated.zip`（SHA256 `6870a523…1395`）后构建，10 个 ODS 模型全部报 `MODEL_SCHEMA_STRUCTURE_MISMATCH`，下游全部 SKIPPED。原因是 06patch 留下的同名 ODS 的 `_dts_*` 追踪字段与 v2.2.3 规范不一致；业务字段完全一致。
2. 现场模型基线为 v4（用户 2026-10-25 确认）。v4 与新包相比，dim/dwd/dws/ads 共 53 个模型业务逻辑完全相同，10 个 stg 只有两处机械改动；旧库 46 个 PJM 对象用新包 SQL 重算后逐行一致，只有 `etl_time` 不同。
3. 因此只要原始 Excel 不变，旧 ODS 不必复用：按新包建空 ODS、每份 Excel 导入一次、再构建下游，大屏读取的**业务内容**与升级前一致；导入时间、来源行 id 及由它拼接的 ID 会按预期变化（C72）。需要防的是：构建在 ODS 为空时覆盖大屏表、同一份 Excel 重复导入、旧 ODS 结构阻断新建表、备份到删除之间仍有写入、各步半途失败。
4. 第 2 点的“逐行一致”是同一份数据下的模型逻辑一致，不能直接证明重新导入后全行一致；后者按 D28 分业务内容与技术字段两部分核对（§6 RV-F2-02）。
5. EQP（v2.2.3 新增，现场无数据）和财务（现场重建）不在范围（用户 2026-10-25 确认）。

## 2. 证据（2026-10-25 已并入 sprint README §5 Context Ledger）

| ID | 类型 | 事实 | 证据 | 消费方 |
|---|---|---|---|---|
| C59 | 复现事实 | 两次构建（candidate `7aba8df1…`、`ae8854da…`）中 `ods_*_v2` 共 10 个模型在 `dts_schema_only` 宏报 `MODEL_SCHEMA_STRUCTURE_MISMATCH: column count` 或 `: _dts_source_system`，stg/dwd/dws/ads 全部 SKIPPED；platform 记 `MODEL_DBT_BUILD_RESULT_FAILED` | 84.99 `dts-dbt:/opt/dbt/.dts-scoped-runs/<candidate>/target/run_results.json`；platform 日志 2026-10-24 11:21、18:21 | T15 |
| C60 | 复现事实 | `biadmin.public` 中 10 张旧 ODS：业务字段的名称、顺序、类型与新包声明完全一致。budget、risk_info、risk_measure、tech_state_measure 4 张没有任何 `_dts_*` 字段，且 0 行；其余 6 张 `_dts_*` 全是 `varchar(500)` 并带 06patch 写入的常量默认值，各 10–50 行，最大值长度 64。宏要求复用表时结构完全一致（`services/dts-dbt/macros/dts_schema_only.sql:47-85`），规范见 `DtsOdsTechnicalColumns.java:79-97` | `biadmin` 只读查询；新包 `target/catalog.json` | T15 |
| C61 | 复现事实 | 6 个 06patch 旧视图 `stg_pm__*_v2` 引用旧 ODS 的 `_dts_source_system`、`_dts_import_time`、`_dts_source_table`；改列类型或删表前须先处理这 6 个视图。没有其他对象依赖这 10 张表 | `pg_depend` 只读查询 | T15 |
| C62 | 对比事实 | v4（`s10/v4/pjm/dbt_model`）对新包（`s10/it/pjm/models/current`），去掉 config 与注释：53 个 dim/dwd/dws/ads 完全相同；10 个 stg 只把 `source('pm_ods_v2', …)` 改为 `ref('ods_*')`、`parse_date_safe` 改名为 `pjm_parse_date`（宏体逐字节相同）；物化/alias/schema 配置 0 差异；其他宏相同；`dbt_project.yml` 只是 YAML 写法不同；yml 只有测试统一为 WARN。新增 10 个 ODS 模型（`dts_schema_only`） | 本地逐文件归一化比对 | T14 |
| C63 | 复现事实 | 旧库 46 个 PJM 对象的列名、顺序、类型与新包 catalog 完全一致（旧库是 v4 构建）。用新包 manifest 中的编译 SQL 在旧库上逐层重算（每层读旧库现有上游，`BEGIN READ ONLY`），与旧表逐行比对：6 stg、18 dim、6 dwd、6 dws、10 ads 行数与内容全部一致，唯一差异是 dwd 的 `etl_time`；另 17 个模型旧库没有 | 84.99 只读对账（临时脚本，未入库；T14 正式化） | T14/T16 |
| C64 | 复现事实 | 旧库从未构建出 budget、risk_info、risk_measure、tech_state_measure 四条链（stg 起全无），原因同 C60：旧 ODS 缺追踪字段且为空。“项目总览”大屏引用 `biz_dwd_budget_v2`、`biz_dws_risk_monthly_v2`，所用列在新模型中都存在；这些组件在旧版本里一直为空 | `dts_analytics.analytics_screen.components_json` 只读解析 | T16 |
| C65 | 源码事实 | 8 张大屏只读 16 张 `biz_*` 表，不读 ODS/stg；dwd/dws/ads 全部 `materialized='table'`，每次构建从 ODS 全量重算并替换同名表；月份来自 Excel 业务日期（如 `plan_date`、`snapshot_date`），模型不按导入批次去重；10 个 dwd 用 `current_date` | 新包模型 SQL；大屏 JSON | T16/T17 |
| C66 | 源码事实 | 文件接入只支持 `full_refresh`；但目标绑定模型时写入方式为 `append_existing_model`（`IngestionTaskService.java:1411-1416`），禁止自定义 `preSql`/`postSql`（`AddaxJobService.java:1465-1476`），全量刷新的旧批次清理被跳过（`AddaxJobService.java:152-153`）。同一份 Excel 导两次，行数翻倍。接入回滚第一级会清空任务目标表（`DataRollbackService.java:149-172`，`POST /api/ingestion/rollback/execute`） | 源码 | T16 |
| C67 | 源码事实 | 平台目录 JDBC 同步扫描除系统 schema 外的全部 schema（`JdbcCatalogSyncService.java:1652-1676`）；旧 ODS 在 `dts_platform.catalog_dataset` 已有 51 条登记（`public` 34、`source` 17） | 源码；`dts_platform` 只读查询 | T15 |
| C68 | 复现事实 | 构建规划只依据平台自己记录的关系证据（`ModelMaterializationPlanRelationPort`），不识别 06patch 留下的同名物理表；“缺失上游一并构建”会在 ODS 为空时把下游一起算出并替换 | 源码 `ModelMaterializationPlanService.java:92-140` | T17 |
| C69 | 复现事实 | analytics 中 06patch 手工导入的“数据仓库 (biadmin)”（id 1，租户为空，`details_json` 带 `platformDataSourceId`，无数据湖标记）使数据湖初始化、语义发布目标与导入分析都报 `ANALYSIS_LEGACY_SOURCE_UNRESOLVED` | 84.99 analytics 日志与 `dts_analytics` 只读查询 | T13 |
| C70 | 用户决定 | 现场是 v4，v3 不考虑；只处理 PJM；EQP 是 v2.2.3 新增且现场无数据，忽略；财务等现场重建 | 用户 2026-10-25 | D26 |
| C71 | 数据事实 | 仓库 `s10/it/pjm/testdata/project-management/` 的 10 份 Excel 即旧库导入用的文件：抽查 3 份，SHA256 前 12 位与旧 ODS `_dts_file_hash` 一致（`e4ec4c15f7de`、`e9c3a98d2f08`、`5cf1c044a9dc`） | `sha256sum`；`biadmin` 只读查询 | T16 演练 |
| C72 | 源码/数据事实 | 新包 stg 把 ODS 自增 `id` 映射为 `source_row_id`、`_dts_import_time` 映射为 `imported_at`；dwd 输出 `source_row_id`、`source_imported_at`、`source_system`、`source_table`，其中 `node_id`、`issue_id`、`risk_id`、`tech_state_id` 是“前缀 + `source_row_id`”（如 `biz_dwd_project_node_v2.sql:44`），其余 ID 由业务字段 md5 生成；dws/ads 不含这些列。重新导入后这些列必然变化；接入回滚第一级用普通 `TRUNCATE`，不重置自增序列。84.99 上大屏、卡片及 `biadmin`/`dts_analytics`/`dts_platform` 中 PJM 模型以外没有任何表或内容引用这些 ID；旧 ODS 的 `_dts_row_number` 全部有值 | 新包模型 SQL；三库只读查询 | T14/T16，D31 |
| C73 | 源码/数据事实 | 只有 9 个 dwd 使用 `current_date`（预算 dwd 不用），10 个 dwd 都以 `now() AS etl_time` 记录构建时间；stg/dws/ads 不用日期函数。84.99 旧 dwd 的 `etl_time` 全部是 2026-10-23，库时区 `Asia/Shanghai` | 新包模型 SQL；`biadmin` 只读查询 | T14/T16，D28 |
| C74 | 用户确认 | 现场没有外部系统引用 PJM 明细 ID（`node_id`、`issue_id`、`risk_id`、`tech_state_id` 等），重建后取新值可接受 | 用户 2026-10-25 | D31 |

## 3. 测试条件（2026-10-25 已并入 it/README §6）

| ID | 级别 | 需求 | 场景 | 期望 | Task |
|---|---|---|---|---|---|
| TC84 | P0 | R34 | 84.99 旧库运行 `pjm-legacy.sh check`；替身：篡改一行、改某 dwd 的 `etl_time` 日期、去掉日期替换、制造超时、构造外部表引用 `node_id` | 旧库：链式重算按旧构建日期 46 个 SAME、17 个 MISSING、0 DIFF，PASS，冻结清单与缺失清单 SHA256 入证据；篡改 → DIFF 列出列名，STOP；改日期后固定日期仍 SAME、去掉替换出现 DIFF；超时 → ERROR；外部引用 → STOP；全程只读 | T14 |
| TC85 | P0 | R33 | 旧库副本运行 `pjm-legacy.sh preview`；替身：多一个依赖视图、业务字段不同、check 之后删掉一张冻结清单中的 ads 表、缺少缺失清单确认 | 列出 10 张表的行数、字段类别与 6 个依赖视图；多出依赖、字段不同、清单漂移 → STOP；retire 缺 `--confirm-missing` 或 SHA 不符 → 拒绝；只读 | T15 |
| TC86 | P0 | R33 | 隔离 PG 副本：存在运行中的接入执行或进行中的构建派发时运行 `retire`；另一会话持续写一张 ODS 时运行；停写后再运行，然后 `restore --ods` | 前两种 STOP 且库内无变化；第三次成功：持锁期间的指纹、备份恢复到临时库后的指纹三者一致，10 张表与 6 个视图删除，`biz_*`/`dim_*`/EQP/财务指纹前后相同；restore 后结构与数据与退役前一致 | T15 |
| TC87 | P0 | R32/R33 | 84.99 完整演练：check → 冻结写入 → retire → 只构建 10 个 ODS → 10 份原始 Excel 各导入一次 → verify-import → 构建下游 → verify-build → 大屏页面 | ODS 由 `dts_schema_only` 新建且无 MISMATCH；verify-import：6 张有数据的表业务 SAME、文件哈希相同、`(sheet,row_number)` 一一对应并生成 id 映射，4 张原为空的表为 NEW_CONTENT；verify-build：冻结清单中对象按 2026-10-23 重算业务内容 SAME、按新构建日期构建忠实度 SAME、技术列与新 ODS 对应，17 个新模型有行数；旧目录登记不导致新 ODS 发布或目录冲突；8 张大屏数字与演练前截图一致 | T16 |
| TC88 | P0 | R34 | 演练中同一份 Excel 导入两次，再用接入回滚第一级清空后重导 | verify-import 报 DUPLICATED 并 STOP；回滚第一级对绑定模型的 ODS 可用；重导后 SAME | T16 |
| TC89 | P1 | R34 | 演练中在 ODS 为空时构建下游 | verify-build STOP，列出原来有数据、现在 0 行的表；`restore --marts` 恢复这些表后大屏恢复显示 | T15/T16 |
| TC90 | P0 | R35 | analytics 启动时存在唯一一条手工导入的旧数仓登记；替身：同一数据源两条旧登记 | 数据湖初始化成功，原 id 保留，名称变为“数据湖 (数仓)”并带数据湖标记，绑定它的大屏与卡片照常查询；两条时仍报 `ANALYSIS_LEGACY_SOURCE_UNRESOLVED` | T13 |
| TC91 | P1 | R21/R32 | 重建完成后运行 v3 diagnose 第 7 段 | 无 STOP；大屏快照只升不降 | T16/T12 |
| TC92 | P0 | R33/R34 | 隔离副本逐一制造：retire 提交后杀掉脚本（回执未写）；部分表 KEEP、部分 RETIRE；只建出部分新 ODS；只导入部分 Excel；只构建部分下游；分别执行 `status` 与三种 `restore` | `status` 分别给出 RETIRED_NO_RECEIPT、KEEP/RETIRED、REBUILT_EMPTY/RETIRED、NOT_IMPORTED、EMPTY_AFTER_BUILD 及允许的下一步；重跑 retire 只补写回执、不重复备份或删除；`restore --ods` 只恢复仍为 RETIRED 的表，对已重建的表拒绝并提示 `--to-scratch`；`restore --marts --tables` 只恢复指定表 | T15/T16 |

## 4. 复核时发现的更正

- 2026-10-25 讨论中曾说“保留历史月份需要回灌旧 ODS”，不对：月份来自 Excel 的业务日期，不来自导入批次（C65）；只要 Excel 包含这些行，重新导入即可重算。仅“期间快照型”Excel（每份只有当期，如带 `snapshot_date` 的预算）需要保留旧数据；本库预算旧 ODS 为 0 行，不受影响。
- 曾说“40 个对象一致”，实际是 46 个（C63）。

## 6. 外部评审意见与处理（2026-10-25）

| ID | 级别 | 意见 | 核实 | 处理 |
|---|---|---|---|---|
| RV-F2-01 | P0 | T15 按“备份→指纹→删除”顺序执行，期间没有暂停接入、自动重试与模型调度，也没有删除前的漂移校验；`pg_dump` 的一致性快照不阻止其他会话写入 | 成立 | D27、T15：前置条件检查（无运行/排队/待重试的接入执行、调度已停、无进行中的构建派发）；一个会话持 `EXCLUSIVE` 锁跨越“复核清单→指纹→备份→删除”，期间所有写入被阻止；备份恢复到临时库重算指纹，与持锁时指纹一致才删除；TC86 |
| RV-F2-02 | P1 | “只排除 `etl_time`，其余逐行一致”不能用于重新导入：模型保留 `source_imported_at` 和由来源行 id 派生的业务 ID；重导会改变导入时间，回滚用的 `TRUNCATE` 也不重置自增序列；旧库上的同数据重算不能证明重导后全行一致 | 成立（C72） | D28 改为业务内容与技术字段分两部分严格核对；D31 不保留来源行 id 派生的 ID，以 `(sheet,row_number)` 生成旧→新映射，check 发现外部引用即 STOP；T14 明确只证明逻辑一致；T16 verify-import/verify-build 重写 |
| RV-F2-03 | P1 | 恢复路径要求 10 个表名都不存在，未覆盖 KEEP/RETIRE 混合、建表一半、导入一半、删除提交后回执未写等状态，“先在平台处理”无明确步骤 | 成立 | D32 分级回退；T15 增加日志、`status` 状态表和逐表 `restore`，已重建的 ODS 不回退、改用 `--to-scratch`；提交前写 `DROP_COMMITTING`，回执丢失可补写；T16 增加失败与恢复表；TC92 |
| RV-F2-04 | P1 | 使用 `current_date` 的模型差异降为 WARN 范围过宽，会放过金额、项目编号等错误 | 成立（C73） | 去掉 `DIFF_TIME_DEPENDENT`；链式 SQL 把 `current_date` 固定为旧表构建日期，任何差异 STOP；另以新构建日期核对构建忠实度 |
| RV-F2-05 | P1 | 缺表一律 INFO，原有 ADS 丢失也可能不阻止退役 | 成立 | T14 冻结对象清单（行数、字段、指纹 SHA256），缺失模型清单须以 SHA256 显式确认后 retire 才执行；T15 持锁复核清单，漂移即 STOP；T16 只允许已确认的缺失模型不存在，清单内对象丢失为 LOST/STOP |

## 7. 未执行

T13–T17 的实现、正式构建、隔离演练、84.99 部署与页面验收均 NOT_RUN。对账使用的是会话临时脚本，不作为交付物；T14 以仓库内生成器重新产出。
