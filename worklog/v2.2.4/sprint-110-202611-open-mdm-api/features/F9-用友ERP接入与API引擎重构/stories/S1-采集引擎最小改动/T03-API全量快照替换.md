# F9/S1/T03：API 全量快照替换（视用友答复）

归属：[F9](../../README.md) / [S1](README.md) · 类型：后端（`dts-ingestion`） · 状态：**DRAFT**（视 F9 §6 第 7 项） · 对应问题：H08

## 0. 是否实施

本任务按 [F9 §6](../../README.md#6-待用友确认联调前) 第 7 项的答复决定（ADR-F9-06）：

- **用友能在每行补充主键、`ts`、`dr`**：不实施。沿用现有追加去重，由下游模型按主键取 `ts` 最新的一行，并过滤 `dr=1`。入库逻辑不改，本任务关闭。
- **用友不能提供**：按以下方案实施。

## 1. 问题

现在的落库方式按“资源 + 内容哈希”去重追加（`ApiRawLandingService.java:274,464`）。全量接口每天重拉会出现三个问题：

- 旧版本的行一直留在表里，删除也体现不出来。
- 两行内容完全相同的合法记录只会保留一行。
- 下游模型无法区分哪些行属于“当前全量”。

## 2. 方案

资源 `landing` 增加：

```json
"landing": { "writeMode": "replace_snapshot", "allowEmptySnapshot": false }
```

`writeMode` 默认 `append_dedup`，即现状，存量任务不受影响。

1. **使用条件**，在 `ApiHttpSourceConnector.validate` 和发布前各检查一次：
   - 运行条件：`syncMode=full_refresh`，且不是回补窗口执行。
   - 目标表必须独占：发布事务内执行 `SELECT 1 FROM 目标表 WHERE _dts_task_id IS DISTINCT FROM ? OR _dts_source_resource <> ? LIMIT 1`。有结果即报 `API_SNAPSHOT_TARGET_SHARED`，不删任何数据。没有 `_dts_task_id` 的历史行也算“不归本任务”。
   - 只要有一项不满足，就报 `API_SNAPSHOT_MODE_INVALID`，不回退成追加。
2. **暂存时保留重复行**：
   - `insertResourceRecords` 的去重唯一约束现在作用在暂存表（194-198 行）和目标表上。
   - 快照模式下，暂存器为每个资源记录“内容哈希 → 已出现次数”，计数跨页累计。
   - 第 1 次出现时，`_dts_record_hash` 用原哈希；第 k 次（k≥2）出现时写 `原哈希#k`。
   - 现有唯一索引保持不变，不改表结构，也不迁移历史表。
   - 下游只把 `_dts_record_hash` 当技术列名使用（`IngestionTargetInspectService.java:44`、`ModelSpecStageGateService.java:53`），不依赖其内容含义。
3. **发布前完整性检查**：
   - 全部页面读完。
   - HTTP 2xx，且记录路径取到数组（现有逻辑）。
   - 暂存 0 行时，必须配置 `allowEmptySnapshot=true`，否则报 `API_SNAPSHOT_EMPTY_REJECTED`。这样可以避免用友返回 `success=false` 加空数组时（F9 问题 H04）把表清空。
   - 不做总条数比对。用友不分页时只返回一页，总条数比对价值有限，需要时再加。
4. **同一事务替换**：在 `publish` 现有事务中，沿用执行租约、批次回执和 `ensureLandingTable` 检查，把插入语句换成两步：
   - `DELETE FROM 目标表 WHERE _dts_task_id=? AND _dts_source_resource=?`。
   - `INSERT ... SELECT ... FROM pg_temp.暂存表`，保留现有 `ON CONFLICT DO NOTHING` 作为保险。因为有第 2 步的序号，正常情况下不会冲突；如果实际写入行数小于暂存行数，就报 `API_SNAPSHOT_ROW_LOSS` 并回滚。
   - 写批次回执并提交。任何一步失败或被取消都会整体回滚，上一次成功的数据原样保留。
   - 同一任务的执行由现有租约串行化，因此不会出现两次快照交叉提交。
5. **指标**：`metrics` 增加 `<resource>.rowsDeleted`、`<resource>.rowsWritten` 和 `writeMode`，写入批次回执，便于对账。

## 3. 不做

- 共享目标表上的快照替换。
- 快照历史保留。需要历史时，后续再评估“追加 + 最新批次视图”。
- 业务成功码判断与总条数比对。
- 时间游标格式扩展（H09）：规范 V0.7 要求时间为 19 位补零格式，增量时按字符串类型游标比较即可。

## 4. 测试与完成标准

- `ApiRawLandingServiceTest` 与 PostgreSQL 集成测试（`mvn -f source/pom.xml -pl dts-ingestion -am verify`，按 Sprint109 已核实的独立测试库条件运行）：
  - **S1-TC08**：首轮 115 行加 2 行完全相同的记录，第二轮改 1 行、删 1 行、增 1 行。每轮结束后，目标表 `_dts_raw_record` 与源数据的多重集（内容 + 出现次数）完全一致。
  - **S1-TC09**：第二轮在网络中断、`DELETE` 后插入阶段数据库报错（用触发器模拟）、发布前取消。目标表仍是第一轮内容，回执显示失败。
  - **S1-TC10**：增量模式、回补窗口、目标表里有另一任务的行、有 `_dts_task_id` 为空的历史行、源返回 0 行。以上均拒绝，目标表不变；`allowEmptySnapshot=true` 时，源返回 0 行会清空本任务数据并成功。
  - 默认 `append_dedup` 的现有测试全部通过。
- 完成标准：以上用例在测试 PostgreSQL 实际执行并通过（不允许被跳过），记录受测提交和用例数。
