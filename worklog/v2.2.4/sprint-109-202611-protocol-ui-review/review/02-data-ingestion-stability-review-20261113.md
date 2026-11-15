# 数据集成（`dts-ingestion`）并发与稳定性源码扫描报告（2026-11-13）

## 一、总体诊断结论

对 `source/dts-ingestion` 全量核心服务及 `services/dts-airflow/runner` 执行器扫描后确认：当前数据接入在多任务并发、大体积/脏格式 Excel 上传、外部源库响应慢或 Airflow 短暂抖动时表现不稳定，根因集中在 **4 类结构性缺陷的叠加放大**：

1. **数据库长事务包裹阻塞 I/O**：异步触发线程与定时同步线程在持有本地 PostgreSQL 事务（及行锁）期间，执行长达 30~135 秒的 `Thread.sleep`、HTTP 轮询、50MB Excel 解密解析与远程建表 DDL，极易耗尽默认仅 10 个连接的 HikariCP 连接池。
2. **单线程调度器饥饿**：全模块 7 个 `@Scheduled` 任务共用 Spring Boot 默认的唯一 1 根调度线程（`scheduling-1`），任一外部慢查询或 HTTP 重试都会冻住全系统状态同步、超时回收与自动重试。
3. **多线程取消与超时锁释放竞态（TOCTOU）**：准备中/运行中取消及 API 超时未真正隔离底层写进程，易产生“幽灵写表作业”与新触发任务并发踩踏同一目标表。
4. **Excel 重复全量 DOM 解析导致堆内存倍增（OOM）**：单次上传与执行前预检对同一文件连续调用 4~5 次 `WorkbookFactory.create` 全量建树，叠加 15~25 倍 POI 内存放大，多用户并发传表极易引发 Full GC 卡顿或容器 OOM 重启。

---

## 二、分级缺陷清单（含精确代码定位）

### P0 级：直接导致服务假死、连接池枯竭或跨库重复提交

#### P0-1 后台触发阶段在单一数据库事务内阻塞等待长达 75~135 秒，耗尽 HikariCP 连接池
- **代码位置**：
  - [IngestionTaskService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionTaskService.java) 第 `1066-1068` 行（`txTemplate.executeWithoutResult -> doExecuteAirflowTriggerPhase`）及第 `1232-1337` 行
  - [AirflowAdapter.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AirflowAdapter.java) 第 `99-140` 行
  - [application.yml](../../../../source/dts-ingestion/src/main/resources/application.yml) 第 `7-10` 行 + [AsyncExecutionConfig.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/config/AsyncExecutionConfig.java) 第 `14-16` 行
- **问题机理**：
  - `doExecuteAirflowTriggerPhase` 全程处于同一个未提交的本地 DB 事务中，依次执行：
    1. `waitForGovernanceSlot`：`Thread.sleep(2000)` 轮询最多 **30s**，随后执行 `entityManager.refresh(canonicalTask, LockModeType.PESSIMISTIC_WRITE)` 锁死 `ingestion_task` 行直至方法结束；
    2. 读取解密 `.enc` 文件并在内存中全量解析 Excel 校验公式与表头（第 `1243, 1256-1257` 行）；
    3. 连接外部目标库执行建表/删表 DDL（第 `1266, 1270` 行）；
    4. `airflowAdapter.triggerIfRequested`：在事务内 `Thread.sleep(3000)` 等待 Airflow 发现新生成的 DAG（默认 `dagReadyWaitSeconds=60s` + 404 重试 `dagNotFoundRetryWaitSeconds=60s` + `dagTriggerRetrySeconds=15s` = **最高 135s**）。
  - `application.yml` 未配置 `spring.datasource.hikari.maximum-pool-size`（默认仅 **10**），而 `ingestionTaskExecutor` 最大线程数为 **8**。一旦并发触发 6~8 个任务，连接池被 `Thread.sleep` 占满 1~2 分钟，所有前端请求与内部回调全部等待连接超时（30s）报 500。

#### P0-2 Airflow 状态轮询（`syncRunningExecutions`）大事务包裹 50 个外部 I/O，且乐观锁捕获失效，存在整批连坐回滚与跨库重复提交风险
- **代码位置**：[AirflowExecutionSyncService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AirflowExecutionSyncService.java) 第 `195-277` 行、第 `390-463` 行
- **问题机理**：
  1. **方法级 `@Transactional` 包裹慢批处理**：每 15s 执行一次，先跑 `reconcileAdmissionDags()`（内部 [AirflowClient.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AirflowClient.java) `setDagPausedStrict` 第 `189-207` 行最多 `sleep` `15 × 2s = 30s`），再对最多 50 条运行记录串行调 Airflow API（失败时 `resolveAirflowFailureMessage` 与 `resolveAddaxStatistics` 重复拉取两次任务实例与数 MB 日志）、调目标库 JDBC 提交、调 `dts-platform` HTTP 同步血缘、调源库 JDBC 查 `SELECT MAX(watermark)`。
  2. **`catch (jakarta.persistence.OptimisticLockException)` 完全失效（第 `171, 314, 425` 行）**：
     - `executionRepository.save(execution)` 未 `flush`，版本冲突延迟到整个批处理方法返回 commit 时才爆发；
     - Spring Data JPA 实际抛出的是 `ObjectOptimisticLockingFailureException`（并非 `jakarta.persistence.OptimisticLockException` 子类，catch 块抓不住）；
     - Hibernate 会话一旦发生异常即标记 `rollback-only`，导致同批次其余 49 条正常同步结果全部被连坐回滚。
  3. **跨库非原子双写**：第 `392` 行 [AtomicModelRefreshService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AtomicModelRefreshService.java) 已在外部目标库独立 `commit()`，若本地事务在 `424` 行因并发操作回滚，本地状态仍停留在 `running`，下一轮轮询会重复触发后续结算逻辑。

#### P0-3 全局 7 个 `@Scheduled` 定时任务共用默认单线程（`scheduling-1`），任一慢 I/O 冻住全部后台自愈能力
- **代码位置**：[DtsIngestionApp.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/DtsIngestionApp.java) 第 `14` 行（`@EnableScheduling` 未配置 `TaskScheduler` 或 `spring.task.scheduling.pool.size`）
- **受影响定时任务**：
  - `AirflowExecutionSyncService.syncRunningExecutions`（15s）
  - `AirflowExecutionSyncService.sweepStalePreparingExecutions`（60s）
  - [IngestionRetryService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/IngestionRetryService.java) `processRetryQueue`（30s）
  - [PostIngestionQualityWorkflowRetryScheduler.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/PostIngestionQualityWorkflowRetryScheduler.java)（30s）
  - `IngestionSecretRestoreAuditDispatcher`（5s）
  - `RollbackExecutionWatchdogService` / `RollbackCompletionOutboxService`
  - [StagingTableService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/StagingTableService.java) `cleanupExpired`（1h）
- **问题机理**：Spring 默认单线程串行执行所有 `@Scheduled`。只要某次源库 `SELECT MAX(watermark)` 慢查或 Airflow 超时卡住几分钟，全系统的状态同步、失败重试、卡死回收、回滚看门狗全部停摆。

---

### P1 级：多线程竞态、幽灵作业踩踏、OOM 与外部连接挂死

#### P1-1 “准备中 / 运行中”取消存在 TOCTOU 竞态，产生后台“幽灵写表进程”踩踏新任务
- **代码位置**：
  - [IngestionExecutionCommandService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionExecutionCommandService.java) 第 `44-69` 行
  - [IngestionTaskService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionTaskService.java) 第 `1206-1374` 行
- **问题机理**：
  1. **`preparing` 阶段取消竞态**：后台线程通过第 `1211` 行检查后，进入耗时数十秒的建表与 Airflow 触发；此时用户点“取消”，`cancel()` 在第 `45` 行直接将 DB 改为 `cancelled` 并释放任务并发门禁（用户可立即再次点击“执行”）。随后原后台线程触发 Airflow 成功（`airflowTriggered = true`），保存时遇到乐观锁冲突在 `1367` 行静默返回——留下脱离管控的 Airflow/Addax 进程与新启动的执行同时 `DROP/DELETE/INSERT` 同一张目标表。
  2. **`running` 阶段取消未确认进程退出**：`cancel()` 仅调 Airflow REST API 将 DAGRun 标为 `failed` 即立刻把本地记录标为 `cancelled`，而容器/子进程内的 [AddaxEnvRunner.java](../../../../services/dts-airflow/runner/src/main/java/com/yuzhi/dts/addax/AddaxEnvRunner.java) 可能仍在向数据库批量写入。

#### P1-2 `afterCommit()` 异步投递未捕获拒绝异常，失败后孤儿 `preparing` 记录锁死任务长达 60 分钟
- **代码位置**：[IngestionTaskService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionTaskService.java) 第 `1023-1034` 行、[AirflowExecutionSyncService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AirflowExecutionSyncService.java) 第 `292-295` 行
- **问题机理**：`CompletableFuture.runAsync(..., ingestionTaskExecutor)` 外部未包 `try/catch`。当队列满或停机抛出 `RejectedExecutionException`（或后台线程 OOM 崩溃）时，已提交的 `preparing` 执行记录要等默认 **60 分钟**（`staleExecutionThresholdMinutes`）才被清理，期间该任务持续报错“任务仍在运行中”。

#### P1-3 API 采集执行器每次新建无池化线程、超时提前释放互斥锁，且全量分页攒内存易 OOM
- **代码位置**：[ApiIngestionExecutor.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiIngestionExecutor.java) 第 `94-149` 行、第 `180-203` 行
- **问题机理**：
  1. 忽略了配置的 `pool-size: 4`，每次调用 `Executors.newSingleThreadExecutor()` 新建线程；
  2. 超时 `future.cancel(true)` 后未等待工作线程实际终止，就在 `finally` 中调用 `lock.unlock()` 释放 `taskLocks`（第 `114` 行），导致超时未退出的旧线程与新进入的同任务线程并发写目标表；
  3. `httpEngine.execute(...)` 先把最多 `1000 页 × 32MB` 的全部响应攒在内存 `List<ApiHttpResult>` 中，最后才调用 [ApiRawLandingService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiRawLandingService.java) 落库，拉取大分页接口极易堆内存溢出。

#### P1-4 Excel 上传与执行前校验对同一文件连续执行 4~5 次全量 POI DOM 解析，内存放大 15~25 倍易致 OOM
- **代码位置**：
  - [FileUploadService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/FileUploadService.java) 第 `401, 644-648, 801-849` 行
  - [ExcelParseService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/ExcelParseService.java) 第 `45, 68, 98, 205` 行
- **问题机理**：
  1. 单次上传中，`resolveRequestedExcelSheetIndex`、`listExcelSheets`、`parseExcelPreview` 连续 **3 次** 对同一 `byte[] plain` 调用 `WorkbookFactory.create` 构建完整 POI DOM；执行阶段 `verifyManagedUpload` + `validateExcelFormulaOrFail` + `validateUploadedFileColumnsOrFail` 又重复解密并构建 `Workbook` **2~3 次**，且 `ExcelParseService` 将最多 10 万行全部装入内存 `ArrayList`。
  2. `.xlsx` 在 `XSSFWorkbook` 下内存膨胀 15~25 倍（20MB 文件占 400MB+ 堆），2~3 人并发传表即触发严重 GC 停顿或 OOMKilled。
  3. 大小阈值矛盾：`application.yml` 允许上传 `50MB`，而 `ExcelParseService` 第 `45` 行硬编码拒绝超过 `20MB` 的文件。

#### P1-5 外部 JDBC 直连缺少连接/读写超时，且受 JDK 全局 `DriverManager` 同步锁传染
- **代码位置**：[JdbcMetadataService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/JdbcMetadataService.java) 第 `281-315` 行、[IncrementalSyncService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/IncrementalSyncService.java) 第 `467-475` 行
- **问题机理**：`openConnection` 直接调用 `DriverManager.getConnection` 未设置默认 `connectTimeout / socketTimeout / loginTimeout`，且源表 `SELECT MAX(col)` 无 `queryTimeout`。当任一外部数据库网络丢包挂死时，不仅阻塞当前线程，还会通过 `DriverManager` 类级 `synchronized` 锁拖慢整个 JVM 内所有 JDBC 连接建立。

---

### P2 级：并发门禁漏检、增量漏数与长期运行退化

#### P2-1 任务执行并发门禁仅检查“最新创建的 1 条记录”，可被失败/取消的中间记录绕过
- **代码位置**：[IngestionTaskService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionTaskService.java) 第 `1953-1959` 行
- **问题机理**：`loadExecutableTask` 使用 `findFirstByTaskIdOrderByCreatedAtDesc` 判断是否运行中。若执行 #1 仍在长跑，期间产生的执行 #2 快速失败/取消成为最新记录，后续执行 #3 将绕过门禁直接启动，与 #1 并发写表（应统一改为 `countByTaskIdAndStatusesIgnoreCase(taskId, IN_PROGRESS_STATUSES) > 0`）。

#### P2-2 增量同步水位的三大丢数/时区隐患
- **代码位置**：[IncrementalSyncService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/IncrementalSyncService.java) 第 `94, 164-165, 214, 469` 行
- **问题机理**：
  1. 抽取完成后才去源表查 `SELECT MAX(col)` 作为水位（第 `214/469` 行），抽取期间源库新写入但未被本次 Addax 读到的记录永久漏采；
  2. 条件固定为严格大于 `>`，同一时间戳内后提交的记录永久漏采；
  3. 补数窗口直接使用 `Instant.toString()`（UTC `Z` 格式）拼接 SQL 字面量，对无时区 `DATETIME/TIMESTAMP` 源库存在 8 小时偏移或格式报错。

#### P2-3 每次任务执行均在共享 `/opt/airflow/dags` 生成新的一次性 `.py` DAG 与拆表 `.json` 文件且未自动回收
- **代码位置**：[IngestionTaskService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionTaskService.java) 第 `2108-2125` 行、[AddaxJobService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/AddaxJobService.java)
- **问题机理**：每次执行生成 `ingestion_revision_{rev}_execution_{execId}.py`。长期运行后目录下堆积数千个一次性 DAG 文件，导致 Airflow Scheduler 目录扫描解析耗时飙升，进而导致新任务 `waitForDag` 60s 超时率越来越高。

#### P2-4 查询执行历史 `GET` 请求内嵌同步 Airflow HTTP 回填与写库
- **代码位置**：[IngestionTaskService.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionTaskService.java) 第 `2591-2626, 3397-3405` 行
- **问题机理**：当任务尚无本地执行记录时，`getExecutions` / `getLatestExecution` 会在读写事务中遍历历史 Revision 同步请求 Airflow `listDagRuns`，Airflow 慢时直接拖慢前端详情页打开速度。

---

## 三、分批根治路线图（不破坏现有对外 API 契约）

### 第一批：立竿见影止血（消除卡死、连接池耗尽、幽灵并发与 Excel OOM）

1. **拆分两个核心长事务**：
   - `doExecuteAirflowTriggerPhase` 拆为：**短事务 1（加锁校验并认领执行）→ 无事务阶段（文件校验、外部建表 DDL、Airflow 等待与触发，触发前二次核验未取消）→ 短事务 2（回写 `dagRunId` 与 `running`；若期间被取消则立即终止刚触发的 Airflow Run）**；
   - `syncRunningExecutions` 去除方法级 `@Transactional`，先在事务外批量拉取 Airflow 状态与单次合并日志，再按单条 `executionId` 通过 [IngestionRequiresNewExecutor.java](../../../../source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/IngestionRequiresNewExecutor.java) 独立短事务落库，并改为捕获 `ObjectOptimisticLockingFailureException` / `OptimisticLockException`。
2. **线程池与连接池隔离**：
   - 新增独立 `ThreadPoolTaskScheduler`（如 `poolSize = 6`），避免单个 `@Scheduled` 阻塞全局；显式配置 HikariCP 连接池与超时参数；
   - `afterCommit()` 的 `CompletableFuture.runAsync` 外层捕获 `RejectedExecutionException`，一旦拒绝立即用独立短事务将该执行标为 `failed`，并将 `preparing` 孤儿超时从 60 分钟收敛至 5~10 分钟；
   - 将 `loadExecutableTask` 并发检查改为 `countByTaskIdAndStatusesIgnoreCase > 0`。
3. **外部 JDBC 超时与无锁连接**：
   - `JdbcMetadataService.openConnection` 改为直接通过缓存的 `Driver` 实例调用 `driver.connect(url, props)`（绕开全局 `DriverManager` 同步锁），并为 PG/MySQL/Oracle/达梦/SQLServer 默认注入连接超时（10s）与 Socket 超时（60s），所有元数据与水位 `Statement` 统一设置 `queryTimeout`。
4. **Excel 单次解析与一次性 DAG 回收**：
   - `FileUploadService` 重构为单次打开 `Workbook` 同时提取 `sheets + columns + preview`，对齐 50MB 流式/安全边界；
   - 执行进入终态（`success/failed/cancelled`）并完成日志统计采集后，延迟清理一次性 `ingestion_revision_*_execution_*.py` 及临时拆表作业文件。

### 第二批：数据准确性与吞吐硬化

1. **增量水位一致性修复**：启动前先查询并冻结源表 `upperBound`，本次抽取固定读取 `(lastWatermark, upperBound]`（或配合主键去重使用 `>=`），成功后仅将水位推进至 `upperBound`，并按源库时区格式化时间字面量。
2. **API 流式分页落库与锁安全**：`ApiIngestionExecutor` 改用有界共享线程池，每拉取一页（或固定行数批次）即流式写入 `ApiRawLandingService`，且在超时取消时确保底层连接关闭、工作线程退出后再释放任务级互斥锁。
