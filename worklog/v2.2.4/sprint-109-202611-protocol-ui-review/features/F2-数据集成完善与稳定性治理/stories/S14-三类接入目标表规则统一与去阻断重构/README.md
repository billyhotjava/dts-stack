# S14：三类接入目标表规则统一与去阻断重构

归属：[F2 数据集成完善与稳定性治理](../../README.md)；唯一引用：`F2/S14`；状态：**DRAFT（2026-11-22 二次评审后修订，待开发实施）**；优先级：P1；制定日期：2026-11-22。共 4 个 Task，原 F2 的 `S0`～`S13` 编号与状态保持不变。建模侧配套改造见 [F3/S16 ODS模板化与建模只读引用](../../../F3-数据建模完善与模块解耦/stories/S16-ODS模板化与建模只读引用/README.md)。

---

## 1. 核心原则（2026-11-22 用户确认）

1. **先入湖，ODS 表由接入维护**：数据库、API、离线文件三类接入落地的 ODS 表都由接入维护（`SOURCE_MANAGED`）。建表、补列、放宽类型都由接入在页面上完成，现场实施不到服务器手工执行 ODS 建表语句。
2. **模型包里的 ODS 定义只作建表参考（ODS 模板）**：可以按模板建表，并按模板的字段名和中文名自动对齐 Excel 字段（见 T04）。表建好以后与模型构建无关，接入保存和运行都不再依赖建模服务的状态。
3. **新任务不再绑定模型表（`modelTarget`）**：存量绑定在升级时通过幂等步骤转换为普通写入同一张表（[F3/S16/T03](../../../F3-数据建模完善与模块解耦/stories/S16-ODS模板化与建模只读引用/T03-存量ODS模型与绑定任务一次性迁移.md)）；本版本新建与编辑入口立即禁止保存 `modelTarget`，后端在升级过渡期保留对未迁移存量任务的只读兼容兜底，待现场升级对账核验完成后物理删除绑定相关代码。
4. **保存时不硬拦**：目标表已存在、多个任务写同一张表，只做知情提示；会清掉其他任务数据或删表重建的操作，需要用户在页面上确认。
5. **运行时管住"同一时刻写同一张表"**：同一物理表 `(目标数据源, schema, 表)` 上已有执行处于 `preparing / running` 时，手动触发明确提示对方任务和执行号，定时触发进入排队，前一个结束后接着跑。
6. **提示写清楚**：显示具体 `schema.table`、任务名、`#任务号`、`#执行号` 和状态，只隐去密码、Token、连接串。看不到对方部门数据的用户，只显示"其他部门任务 #ID"。

## 2. 本次决定与对原规则的调整

| 原规则 | 2026-11-22 决定 |
|---|---|
| 2026-11-12：ODS 字段以平台模型为准，平台生成 `dts_columns`，接入不能改 ODS 结构 | ODS 字段以接入实际建出的表为准；模板只在建表和"按模板补齐"时作参考；仍然只放宽、不收窄 |
| 2026-11-19：接入任务自动跟随模型构建（[S12/T02](../S12-接入独立与跨模块状态协作/T02-按已部署物理版本维护接入目标绑定.md)、F3/S4） | 对 ODS 不再适用。ODS 没有构建版本，接入不跟随；DWD/DWS/ADS 的调度自动跟随不变 |
| 模型维护 ODS 结构（`modeling_ods_target` 归属、ODS 认领、ODS 有损改表备份） | 取消，由 F3/S16 清理 |
| 一张表只能由一个任务写入 | 可以多个任务写同一张表，表结构只由接入维护 |
| 模型包 | **不改**。导入时把 `dts_ods_landing=True` 的 `dts_schema_only` 定义识别为 ODS 模板（F3/S16/T01） |
| 冲突提示中的其他部门任务（2026-11-22 用户确认） | 无权限看到对方部门数据时只显示"其他部门任务 #ID"，有权限时显示任务名 |
| 多任务共用一张表的全量刷新（2026-11-22 用户确认） | 只删除本任务写入的数据（按 `_dts_task_id`），不整表清空（第 3 节） |

---

## 3. 现状问题与处置

| 位置 | 现状 | 处置 |
|---|---|---|
| [ManagedFileLandingGuard.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ManagedFileLandingGuard.java) | 保存时扫描所有未删除任务（含草稿、目标数据源为空的任务），同名表报 `一张落地表只能由一个任务写入`；`create_new` 遇到已有表直接报错 | 删除跨任务检查和 `findForeignCreateNewTarget` 检查；只保留本任务的字段名格式和"追加 + 全量重建原表"互相矛盾的校验 |
| [TargetTableProvisioner.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/TargetTableProvisioner.java) | ① `create_new` 遇到不是本任务建的表就报错；② 写模型 ODS 表时要求平台把本任务登记为老任务（`compatibleWriteObjectId` 依赖 `existingSourceTaskIds`），否则报 `MODEL_INGESTION_MANAGED_TARGET_REQUIRES_BINDING` | 已有表（模型产出表除外，见第 4 节）一律走 `ensureColumns` 兼容补列后写入；文件按 `_dts_task_id` 隔离替换（[ManagedFileTargetBinding.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ManagedFileTargetBinding.java)、`ModelFileBatch`）；不再调用平台的 ODS 结构归属判断 |
| [ModelTargetGuard.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ModelTargetGuard.java)（由 [ManagedModelWriterGuard.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ManagedModelWriterGuard.java)、[ApiRawLandingService.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiRawLandingService.java) 调用）及 `PlatformInfraClient.requireUnmanagedModelTargets / compatibleWriteObjectId` | 平台判定为模型 ODS 表就拦；平台不可达也拦（`MODEL_INGESTION_TARGET_POLICY_UNAVAILABLE`） | 改为只问平台"这张表是不是模型产出表"。平台不可达时：已有表只写数据、不改结构，新表照常创建，不阻断入湖 |
| [AddaxJobService.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AddaxJobService.java) `applyFullRefreshPreSql` 与 [AtomicModelRefreshService.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AtomicModelRefreshService.java) | 数据库非绑定 `full_refresh` 在 `preSql` 执行 `ALTER COLUMN "_dts_execution_id" SET DEFAULT`（抢排他锁且中途失败留半截脏数据），`postSql` 执行 `DELETE WHERE "_dts_execution_id" <> ?` 清掉其他任务数据；绑定路径 `DELETE FROM` 整表 | 共用表的全量刷新统一改为复用独立暂存表（[AtomicModelRefreshPlan.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AtomicModelRefreshPlan.java)）先灌入 `_dts_model_refresh_<executionId>`，核对行数完整后在单事务内 `DELETE FROM target WHERE "_dts_task_id" = ?` 并显式注入 `_dts_task_id` / `_dts_execution_id` 写入；只有单任务独占表才整表替换 |
| [IngestionResourceAdmission.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionResourceAdmission.java) | `recreate_existing`、非文件的 `full_refresh`、`BACKFILL_RANGE` 已经互斥；追加、增量、文件按任务替换、API 落库之间不互斥。冲突提示 `SHARED_TARGET_CONFLICT` 不带对方任务；定时触发走 `requireScheduledSlot`，冲突时直接失败、不排队；排队最多等 `max-wait-seconds`（默认 30 秒） | 同一物理表上的执行一律互斥；提示带对方任务名、`#taskId`、`#executionId`；定时触发排队；同表等待有健康运行中的前序执行时使用独立上限 `target-wait-max-seconds`（不受 30 秒限制），无前序阻塞的孤儿 `preparing` 记录仍保留 30 秒短超时快速回收 |
| [ApiExceptionHandler.java](../../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/web/rest/ApiExceptionHandler.java)、[IngestionServiceClient.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/ingestion/IngestionServiceClient.java)、`useAccessPlanWizard.ts` | 隐去冲突表名和任务名，并引导用户选择"追加写入已有模型表" | 删除隐去逻辑和旧文案；经 `IngestionSensitiveConfigSupport.sanitizeText` 去掉凭据后原样显示；按第 1 节第 6 条处理部门范围 |

---

## 4. 目标表分类

预检接口和执行前检查都按以下三类处理目标表：

| 类别 | 怎么认定 | 接入能做什么 |
|---|---|---|
| 接入维护的表（含按模板建的 ODS 表） | 不属于下一类及系统黑名单的 PostgreSQL 表 | 建表、补列、放宽类型、多任务合写；确认后可整表清空或删表重建 |
| 模型产出的表与系统内部表 | 平台构建记录中的 DWD/DWS/ADS/dim 表、stg 等视图（只读查询平台），以及系统 Schema（`pg_catalog`、`information_schema`、平台/Airflow/OM 元数据 schema）和 `_dts_*` / `dbt_*` 内部暂存备份表 | **禁止作为接入目标**，提示"该表由模型构建产生或属系统内部表，不能作为接入落地目标" |
| 外部未登记的表 | 平台和接入都没有记录且非系统/内部表 | 按接入维护的表处理 |

迁移完成后已不存在"模型维护的 ODS 表"这一类（F3/S16/T03）。

## 5. 处理流程

```mermaid
flowchart TD
    Config["1. 向导配置目标表（数据库 / API / 文件；可按模板建表）"] --> Inspect["目标预检 POST /api/ingestion/targets/inspect<br/>表是否存在、属于哪一类、哪些任务在写、有没有运行中的执行"]
    Inspect --> Kind{"目标表类别"}
    Kind -- "模型产出的表" --> Reject["不允许选用，说明原因"]
    Kind -- "不存在" --> SaveDirect["直接保存"]
    Kind -- "接入维护 / 外部表，追加、增量、按任务替换" --> InfoNotice["知情提示：列出表名和其他写入任务<br/>直接保存"]
    Kind -- "接入维护 / 外部表，整表清空或删表重建" --> ConfirmPrompt["确认弹窗：列出会被清掉数据的其他任务<br/>和使用这张表的下游模型，确认后保存"]
    SaveDirect --> Runtime["2. 运行（手动 / 定时）"]
    InfoNotice --> Runtime
    ConfirmPrompt --> Runtime
    Runtime --> Busy{"同一物理表上有其他<br/>preparing / running 执行？"}
    Busy -- "没有" --> Execute["正常执行落库"]
    Busy -- "有，手动触发" --> ManualWarn["409 INGESTION_SHARED_TARGET_ACTIVE<br/>表 schema.table 正由任务“XX”（#ID，执行 #EID）写入，请稍后重试或选择排队"]
    Busy -- "有，定时触发或选择排队" --> QueueWait["排队，前一个结束后接着执行"]
```

目标库暂时连不上时，预检返回 `inspectionSkipped: true`，不阻止保存；运行时仍按第 3、4 节检查。

## 6. 三类接入的写入方式

| 接入类型 | 表不存在 | 写入已有表（保留其他任务数据） | 整表清空 / 删表重建（需确认） |
|---|---|---|---|
| **离线文件** | 按文件字段（或所选模板）加 `_dts_*` 技术列建表 | 选已有表或填表名，自动补齐缺少的可空列；`replace` 按 `_dts_task_id` 只替换本任务批次，`replace_scope` 按业务范围和期次替换，`append` 追加 | 选"全量重建原表"并确认：`DROP TABLE`（不加 `CASCADE`）后重建，确认框列出其他写入任务和下游模型 |
| **数据库** | 按源表结构加 `ODS 表前缀` 建表 | 增量（`append_only` / `bounded_replay`）补列后写入；全量刷新在共用表上只删本任务数据 | 只有本任务写的表，全量刷新才整表清空；其他任务也在写时按左列处理，不整表清空 |
| **API** | 按 `targetTable` 建标准 JSONB 原始表 | 填已有 API 原始表名，按 `(_dts_source_resource, _dts_record_hash)` 去重合写 | 已有表缺少 `_dts_raw_record` 等核心列时，预检提示字段不兼容，请换表名 |

## 7. 按模板建表与批量对齐 Excel（T04）

1. **模板来源**：F3/S16/T01 提供的只读模板查询，包括模板编码、表名、字段、类型、中文名、技术列和模板版本。接入只读取模板，不调用建模的构建或状态接口。
2. **批量配对**：一次选择多个模板和多份 Excel，按文件名、工作表名匹配模板，按表头与模板字段的中文名、字段名配对字段。没配上的字段和工作表标出来，由用户改或忽略；确认后一次生成多个接入任务。
3. **建表**：表名默认用模板表名（与下游模型引用的表名一致，见 F3/S16/T02），字段类型取模板。Excel 比模板多出的列需要用户选择：忽略，或作为新增可空列。
4. **任务记录**：任务上只记"参考的模板编码和版本"，作为说明使用，不是绑定。之后运行不再查询模板。
5. **模板升级**：同一模板有新版本时，在接入详情中提示差异（新增列、放宽的类型），用户点"按模板补齐"后由接入补列或放宽类型；删列和收窄不自动执行。
6. **表已存在**：按第 4 节处理，接入维护的表兼容写入，不重建。

---

## 8. 前后端改造要点

### 8.1 后端（`dts-ingestion`、`dts-platform`）
1. 新增 `IngestionTargetResolver`：统一取出三类任务的 `(目标数据源ID, schema, 表)`；缺少 `targetDataSourceId` 的历史任务归到平台默认数据湖，PostgreSQL 不加引号的标识符统一转小写，默认 schema 为 `public`。
2. 新增 `POST /api/ingestion/targets/inspect`（`dts-platform` 转发）：每次最多 1000 张表，返回表是否存在、类别、技术列、同表的未删除任务 `{ taskId, taskName, status, sourceKind, syncMode }`、运行中执行 `{ taskId, taskName, executionId, status, startTime }`；整表清空或重建时，同时返回使用这张表的下游模型（向平台只读查询，查询失败时注明"下游未核实"）。
3. 按第 3、4 节删除保存和执行时的硬拦截，平台只提供"是否模型产出表"的只读判断。
4. 共用表全量刷新按 `_dts_task_id` 删除（数据库、文件统一）。
5. `IngestionResourceAdmission`：同表互斥、提示带任务和执行号、定时触发排队、同表等待单独上限。
6. 错误提示按第 3 节显示；`IngestionTaskQueryService.buildFilters` 的 `query` 增加按 `tableMapping`、`destinationConfig`、`sourceConfig._fileLanding.targetTable` 搜索目标表名。
7. 绑定路径删除（在 F3/S16/T03 迁移完成后）：`ModelTargetGuard`、`ManagedModelWriterGuard` 的绑定分支、`AtomicModelRefreshService` 的模型绑定分支、执行启动时拉取模型最新构建版本的逻辑、`MODEL_INGESTION_*` 绑定相关错误码。

### 8.2 前端（`dts-platform-webapp`）
保持现有菜单和三步向导（`来源连接 → 资源定义 → 落地策略`）不变：
1. **离线文件**（[FileAccessStep.tsx](../../../../../../../source/dts-platform-webapp/src/pages/foundation/access/FileAccessStep.tsx)、[LandingScheduleStep.tsx](../../../../../../../source/dts-platform-webapp/src/pages/foundation/access/LandingScheduleStep.tsx)）：去掉 `新建目标表 | 写入已有模型表` 二选一，改为直接填表名或搜索已有 ODS 表（加载其字段对齐）；"写入已有模型表"入口（`ModelTargetBindingPicker`）改为"按模板建表"；纯中文文件名没有词典建议时，默认表名加短哈希后缀（如 `file_a3f8`），不再统一用 `ods_file`。
2. **API**（[ApiAccessStep.tsx](../../../../../../../source/dts-platform-webapp/src/pages/foundation/access/ApiAccessStep.tsx)、[accessPlanPayload.ts](../../../../../../../source/dts-platform-webapp/src/pages/foundation/access/accessPlanPayload.ts)）：显示可修改的 `目标表名`，未手动修改前按 `ods_api_<system>_<resource>` 自动填写。
3. **数据库**（[DatabaseAccessStep.tsx](../../../../../../../source/dts-platform-webapp/src/pages/foundation/access/DatabaseAccessStep.tsx)、[AccessPlanReviewStep.tsx](../../../../../../../source/dts-platform-webapp/src/pages/foundation/access/AccessPlanReviewStep.tsx)）：实时显示加前缀后的目标表名；提交前调用预检，按第 5 节显示提示或确认框。
4. **按模板批量建接入**（T04）：在接入工作台提供批量入口，按第 7 节完成配对、确认和生成。
5. 删除 `一张落地表只能由一个任务写入`、`追加写入已有模型表` 等旧文案，同步更新单测和 `*.source-contract.test.ts`。

---

## 9. Task 与依赖

| Task | 目标与产出 | 输入依赖 | 状态 |
|---|---|---|---|
| [T01 拆除目标表硬阻断并补齐非阻塞预检与表名检索](T01-拆除目标表硬阻断并补齐非阻塞预检与表名检索.md) | 删除保存和执行时的硬拦截，目标表三类判断，`IngestionTargetResolver`、`/targets/inspect`，共用表全量刷新只删本任务数据，提示原样显示，按表名搜索，迁移后删除绑定路径 | F2/S0/T02；删除绑定路径依赖 F3/S16/T03 | DRAFT |
| [T02 补齐运行期同物理表并发互斥提示与调度排队](T02-补齐运行期同物理表并发互斥提示与调度排队.md) | 同表互斥、提示带任务和执行号、定时触发排队、同表等待上限 | F2/S2/T03、F2/S14/T01 | DRAFT |
| [T03 统一三类接入向导目标表配置与覆盖确认体验](T03-统一三类接入向导目标表配置与覆盖确认体验.md) | 三类向导目标表填写、已有表选择、确认弹窗、旧文案清理 | F2/S14/T01、F2/S14/T02 | DRAFT |
| [T04 按模板建表与批量对齐Excel字段](T04-按模板建表与批量对齐Excel字段.md) | 读取 ODS 模板，批量配对 Excel 并生成接入任务，按模板建表，模板升级时按模板补齐 | F3/S16/T01、F2/S14/T01、F2/S14/T03 | DRAFT |

---

## 10. Story 完成标准

1. 三类接入都不需要绑定模型，就能新建 ODS 表或写入已有的接入维护表；保存和生效不再因为草稿、其他任务同表、模型未绑定或建模服务不可用而被拦。
2. 模型产出的表不能被选为接入目标；整表清空或删表重建前，确认框列出受影响的其他任务和下游模型。共用表全量刷新后，其他任务的数据保持不变。
3. 同一时刻两个任务写同一张表时，手动触发返回对方任务名、`#taskId`、`#executionId`（不含凭据）；定时触发排队后正常接着执行，数据不串批、不锁死。
4. 用一个模型包的 ODS 模板和一批 Excel，可以在页面上一次生成接入任务并建表落库，不到服务器手工执行建表语句；下游模型能按表名读到这些表（与 F3/S16 联合验收）。
5. 接入列表可以按目标表名搜到所有相关任务。本机单元、组件、契约测试通过后，按 AGENTS 边界完成鲲鹏（ARM64）正式构建、经授权部署和真实页面验收。当前产品实现、正式构建、部署和页面验收均为 `NOT_RUN`。
