# S14：三类接入目标表规则统一与去阻断重构

归属：[F2 数据集成完善与稳定性治理](../../README.md)；唯一引用：`F2/S14`；状态：**DRAFT（设计已对齐定稿，待开发实施）**；优先级：P1；制定日期：2026-11-22。共 3 个 Task，原 F2 的 `S0`～`S13` 编号与状态保持不变。

---

## 1. 核心架构原则（2026-11-22 Review 确认定稿）

1. **先入湖、ODS 不依赖建模绑定**：数据湖遵循“先入湖、后治理/建模”原则。ODS 层默认面向数据湖物理表直接入湖（`SOURCE_MANAGED`），支持直接新建表或写入任意已有湖表；关联数据建模表（`modelTarget`）仅作为可选能力保留，绝不作为入湖或多任务写同表的前置条件。
2. **彻底废弃保存期硬阻断与跨模块阻塞耦合**：操作入湖的用户本身具备底座维护权限（`INFRA_MAINTAINERS`）。全面取消保存/生效期跨任务 `409` 硬封锁、草稿占坑锁表及对建模服务的阻塞式准入依赖；对已有物理表/多任务同表改为**非阻塞知情提示**（涉及整表 `TRUNCATE` 清空或 `DROP` 重建时，经用户页面显式确认即放行）。
3. **严控运行期“同一时刻操作同一张物理表”**：真正的并发风险在运行时刻。当同一物理表 `(dataSourceId, schema, table)` 正有其他执行处于 `preparing / running` 时，手动触发明确提示当前正在操作该表的任务信息，定时调度支持自动进入等待队列接续执行。
4. **冲突信息透明化 + 三类向导对齐**：仅保留密码/Token/连接串敏感脱敏底线，彻底取消抹除表名与任务名的“盲盒报错”，明文展示具体 `schema.table`、关联任务名称（`#ID`）与状态；同步打通文件选任意已有湖表、API 目标表名可见可改、数据库目标表映射预览及列表按表名搜索。

---

## 2. 现状病灶与需拆除的硬阻断清单

| 位置 | 现状硬阻断 / 漏洞行为 | 定稿处置方案 |
|---|---|---|
| [ManagedFileLandingGuard.java](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ManagedFileLandingGuard.java) | 保存期全表扫描非 `deleted` 任务（含 `draft` 草稿、跨数据源空值），报 `一张落地表只能由一个任务写入`；`create_new` 遇到已有表直接 `409` 封死 | **拆除跨任务与物理表硬阻断**；仅保留单任务自身的字段标识符格式校验与 `append + recreate_existing` 自相矛盾参数校验 |
| [TargetTableProvisioner.java](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/TargetTableProvisioner.java) | ① 文件 `create_new` 执行期遇到非本任务快照创建的已有表抛异常；② 未绑定任务遇到曾登记模型的表报 `MODEL_INGESTION_MANAGED_TARGET_REQUIRES_BINDING` | **打通已有湖表兼容写入**：物理表已存在且非 `recreate_existing` 时，统一走兼容列核验/补齐（`ensureColumns` + [ManagedFileTargetBinding.java](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ManagedFileTargetBinding.java) 按 `_dts_task_id` 隔离原子提交），建模策略查询降级为非阻塞/仅校验物理列兼容 |
| [ManagedModelWriterGuard.java](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ManagedModelWriterGuard.java) & [ApiRawLandingService.java](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiRawLandingService.java) | 未绑定模型时跨服务强调 `requireUnmanagedModelTargets`，平台不可达或表曾登记模型即硬阻断入湖 | **解除跨模块阻塞耦合**：未绑定 `modelTarget` 的入湖任务直接基于目标库真实物理表结构做兼容写入，不因未绑模型或建模服务状态阻断入湖 |
| [IngestionResourceAdmission.java](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionResourceAdmission.java) | 仅 `BACKFILL_RANGE` 标记了 `exclusive = true`；普通数据库全量刷新、文件落地、API 落库在同一秒并发操作同一物理表时**未互斥** | **补齐运行期同物理表并发控制**：所有指向同一 `(dataSourceId, schema, table)` 的活动执行（`preparing / running`）统一纳入物理表并发检测，手动触发透明提示、定时调度排队等待 |
| [ApiExceptionHandler.java](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/web/rest/ApiExceptionHandler.java) & [IngestionServiceClient.java](../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/ingestion/IngestionServiceClient.java) | 抹除具体冲突表名、任务名与 ID，且诱导用户去选“追加写入已有模型表” | **移除盲盒抹除逻辑与旧诱导文案**：仅对敏感凭据脱敏，透明透传目标表名、关联任务名 `#ID` 与状态 |

---

## 3. 统一目标表规则与全链路设计

### 3.1 全生命周期决策流

```mermaid
flowchart TD
    Config["1. 向导配置目标表 (Database / API / File)"] --> Inspect["轻量目标预检 API (/api/ingestion/targets/inspect)<br/>检查物理表是否存在、关联生效任务、是否有运行中执行"]
    Inspect --> SafeCase{"目标表状态与写入模式?"}

    SafeCase -- "目标物理表不存在" --> SaveDirect["直接保存并生效 (无阻断)"]
    SafeCase -- "物理表已存在 / 有其他任务关联<br/>且为追加 / 增量 / 按 _dts_task_id 隔离写入" --> InfoNotice["展示非阻塞知情提示条<br/>(列出已存在表名及关联任务 #ID)<br/>直接允许保存并生效"]
    SafeCase -- "物理表已存在 / 有其他任务关联<br/>且为整表清空 (full_refresh TRUNCATE) 或删表重建 (DROP)" --> ConfirmPrompt["前端展示覆盖/重建影响确认提示<br/>(用户勾选/点击确认继续即放行保存)"]

    SaveDirect --> Runtime["2. 运行触发阶段 (手动执行 / 定时调度)"]
    InfoNotice --> Runtime
    ConfirmPrompt --> Runtime

    Runtime --> ConcurrentCheck{"同一时刻同一物理表<br/>(dataSourceId + schema + table)<br/>是否有其他 preparing / running 执行?"}
    ConcurrentCheck -- "无并发执行" --> Execute["正常获取运行槽位并执行落库"]
    ConcurrentCheck -- "存在并发执行 (手动触发)" --> ManualWarn["返回透明并发提示 (409 INGESTION_SHARED_TARGET_ACTIVE)<br/>“物理表 schema.table 正由任务‘XX’(#ID, 执行 #EID) 操作中，<br/>请等待完成后重试或选择排队执行”"]
    ConcurrentCheck -- "存在并发执行 (定时调度 / 显式排队)" --> QueueWait["进入有界资源队列 (QUEUE)<br/>前序执行释放该物理表后自动接续运行"]
```

### 3.2 三类接入在数据湖目标表上的写入语义对齐

| 接入类型 | 新表入湖（物理表不存在） | 写入已有湖表（保留他方数据，支持多任务合写） | 覆盖/重建已有湖表（需页面显式知情确认） |
|---|---|---|---|
| **离线文件 (`file`)** | 自动按解析字段 + `_dts_*` 技术列建表并落库 | 直接搜索/填入已有湖表，自动兼容补齐缺失可空列，支持：<br/>• `replace`（通过 `ManagedFileTargetBinding` 仅按 `_dts_task_id` 原子替换本任务批次，不动其他任务数据）<br/>• `replace_scope`（按业务范围与期次替换）<br/>• `append`（追加新文件批次） | 显式选择 `recreate_existing`（全量重建原表）并确认：执行无 `CASCADE` 的 `DROP TABLE` 后重建（若下游有视图依赖由 PG 原生安全拒绝） |
| **数据库 (`database`)** | 按源表结构 + `ODS 表前缀` 自动建表并落库 | 增量采集（`append_only` 追加 / `bounded_replay` 按主键回看更新）：自动 `ensureColumns` 兼容补齐列后安全写入，不清空已有数据 | 全量采集（`full_refresh`）：因执行 `TRUNCATE` 清空整表，预检发现目标表已存在或关联其他生效任务时弹出确认提示，用户确认后放行 |
| **API (`api`)** | 按 `targetTable` 自动创建标准 JSONB 原始落地表 | 填入已有 API 原始表名：按 `(_dts_source_resource, _dts_record_hash) DO NOTHING` 天然支持多 API 任务幂等合写同一张原始表 | 若目标表已存在但非 API 原始表结构（缺少 `_dts_raw_record` 等核心列），预检即时给出字段不兼容提示引导换表名 |

- **可选模型绑定（`modelTarget`）兼容保留**：若用户在特定场景下主动选择可选的“关联已有模型表”，既有 [ModelTargetGuard.java](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ModelTargetGuard.java)（零 DDL、按模型版本自动跟随、物理列兼容校验）继续工作；未选模型绑定时，全流程纯数据湖独立运行，零跨模块阻塞。

---

## 4. 前后端改造要点

### 4.1 后端改造（`dts-ingestion` & `dts-platform`）
1. **新增统一目标解析器 `IngestionTargetResolver` 与预检接口 `POST /api/ingestion/targets/inspect`**：
   - 统一解析 Database、API、File 三类任务的 `(effectiveDataSourceId, effectiveSchema, tableName)` 集合；历史任务缺省 `targetDataSourceId` 时自动归一为平台默认数据湖 ID，PostgreSQL 未加引号标识符统一按小写 + 默认 `public` 归一化。
   - 只读预检接口批量检查（最多 1000 张表）：目标库已存在物理表（含技术列特征）、指向同物理表的非 `deleted` 任务列表（明文返回 `{ taskId, taskName, status, sourceKind, syncMode }`）及当前活动执行 `{ taskId, taskName, executionId, status, startTime }`；目标库暂时不可达时返回 `inspectionSkipped: true` 而不阻塞草稿保存。
2. **清理保存期与执行期硬阻断**：
   - 精简 `ManagedFileLandingGuard`：移除跨任务扫描抛错与 `findForeignCreateNewTarget` 抛错；
   - `TargetTableProvisioner` 在默认托管模式下遇到已存在物理表时走非破坏性 `ensureColumns` + `ManagedFileTargetBinding` 隔离写入；
   - 未绑定 `modelTarget` 的任务不再跨服务强制调用 `requireUnmanagedModelTargets` 抛硬阻断。
3. **补齐运行期同物理表并发控制（`IngestionResourceAdmission`）**：
   - 所有指向同一 `(connection, schema.table)` 的活动执行（`preparing / running`）统一纳入并发检测；
   - 手动触发返回 `INGESTION_SHARED_TARGET_ACTIVE`（HTTP 409）并明文提示占用任务名、`#taskId` 与 `#executionId`；定时调度（或 `QUEUE` 策略）自动进入等待队列，待前序释放后自动派发。
4. **透明错误透传与列表按表名搜索**：
   - `ApiExceptionHandler` 与 `IngestionServiceClient` 移除盲盒抹除逻辑，经 `IngestionSensitiveConfigSupport.sanitizeText` 过滤敏感凭据后透传明确提示；
   - [IngestionTaskQueryService.java](../../../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionTaskQueryService.java) 的 `buildFilters` 扩展 `query` 覆盖 `tableMapping`、`destinationConfig` 与 `sourceConfig._fileLanding.targetTable`。

### 4.2 前端向导改造（`dts-platform-webapp`）
保持现有菜单层级与三步向导骨架（`来源连接 → 资源定义 → 落地策略`）不变：
1. **离线文件接入（[FileAccessStep.tsx](../../../../../../source/dts-platform-webapp/src/pages/foundation/access/FileAccessStep.tsx) & [LandingScheduleStep.tsx](../../../../../../source/dts-platform-webapp/src/pages/foundation/access/LandingScheduleStep.tsx)）**：
   - 去掉二元对立的 `新建目标表 | 写入已有模型表` 必选分叉：主界面直接面向数据湖配置目标数据源与目标表名（支持输入新表名，或下拉搜索已有任意 ODS 表并加载列模板对齐字段），模型绑定降级为可选关联项；
   - 纯中文文件名无词典建议时生成带短哈希后缀（如 `file_a3f8`），不再全部退化为必撞车的固定 `ods_file`。
2. **API 接入（[ApiAccessStep.tsx](../../../../../../source/dts-platform-webapp/src/pages/foundation/access/ApiAccessStep.tsx) & [accessPlanPayload.ts](../../../../../../source/dts-platform-webapp/src/pages/foundation/access/accessPlanPayload.ts)）**：
   - 显式开放 `目标表名` 输入框（默认自动联动预填 `ods_api_<system>_<resource>`，允许手动改名或填已有 API 原始表合写）。
3. **数据库接入（[DatabaseAccessStep.tsx](../../../../../../source/dts-platform-webapp/src/pages/foundation/access/DatabaseAccessStep.tsx) & [AccessPlanReviewStep.tsx](../../../../../../source/dts-platform-webapp/src/pages/foundation/access/AccessPlanReviewStep.tsx)）**：
   - 实时展示已选源表应用 `ODS 表前缀` 后的目标表名预览；
   - 提交前调用预检：增量模式展示非阻塞知情提示并直接提交；全量刷新（`full_refresh`）命中已有表或关联任务时弹出确认框列出影响范围，用户确认即保存生效。
4. **全局清理旧硬阻断文案**：清除前后端残余的 `一张落地表只能由一个任务写入`、`追加写入已有模型表` 等旧提示并同步更新单测与契约测试。

---

## 5. Task 与依赖

| Task | 目标与工程产出 | 输入依赖 | 状态 |
|---|---|---|---|
| [T01 拆除目标表硬阻断并补齐非阻塞预检与表名检索](T01-拆除目标表硬阻断并补齐非阻塞预检与表名检索.md) | 移除保存/执行期跨任务与跨模块硬阻断，新增 `IngestionTargetResolver`、`/targets/inspect` 预检、透明错误透传及列表按表名搜索 | F2/S0/T02 | DRAFT |
| [T02 补齐运行期同物理表并发互斥提示与调度排队](T02-补齐运行期同物理表并发互斥提示与调度排队.md) | 升级 `IngestionResourceAdmission` 覆盖三类接入同一时刻同物理表并发检测，手动触发透明提示占用任务/执行号、定时调度自动排队 | F2/S2/T03, F2/S14/T01 | DRAFT |
| [T03 统一三类接入向导目标表配置与覆盖确认体验](T03-统一三类接入向导目标表配置与覆盖确认体验.md) | 离线文件直选任意已有湖表与模型可选化、API 目标表显式编辑、数据库映射预览与全量覆盖确认提示、默认表名防撞车及前端回归 | F2/S14/T01, F2/S14/T02 | DRAFT |

---

## 6. Story 完成标准

1. 数据库、API、离线文件三类接入均无需绑定数据建模即可新建 ODS 表或合写已有 ODS 湖表，保存与生效阶段不再因草稿、其他任务同表或建模未绑定返回硬阻断报错。
2. 针对已有物理表的全量清空（`TRUNCATE`）或删表重建（`DROP TABLE`）提供清晰的影响表名与关联任务提示，用户显式确认后正常保存与运行。
3. 同一时刻两个任务操作同一张物理表时，手动触发清晰返回正在运行的任务名、`#taskId` 与 `#executionId`（不含任何敏感凭据），定时调度可排队接续执行，目标表数据零串批、零锁死。
4. 接入概览支持按目标表名搜索出全部关联任务；本机单元/组件/契约测试通过后，按 AGENTS 边界完成远程鲲鹏（ARM64）正式构建、经授权部署及真实页面验收。当前产品实现、正式构建、部署与页面验收均为 `NOT_RUN`。
