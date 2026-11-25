# F9/S1/T04：API 落库快照模式与多形态时间游标

归属：[F9](../../README.md) / [S1](README.md) · 类型：后端重构（`dts-ingestion`） · 状态：**DRAFT**

---

## 1. 目标与重构内容

消除 H08、H09 中的落库模式与时间游标格式硬编码：

1. **可配置 ODS 落库写入模式 `landing.writeMode`（`ApiSourceContracts`、`ApiSourceConfigNormalizer`、`ApiRawLandingService`）**：
   - 在 `landing` 配置中新增 `writeMode`（字符串枚举）：
     - `append_dedup`（默认值，100% 保持现有行为）：按 `(_dts_source_resource, _dts_record_hash)` 去重追加，保留历史内容版本；
     - `replace_snapshot`（仅允许 `syncMode = full_refresh`）：在 `LandingSession.publish()` 同一数据库事务内，先对目标表执行 `DELETE FROM <target> WHERE _dts_source_resource = ?`，再将本次完整拉取并暂存在 `pg_temp.<stage>` 的全部记录插入目标表，随后写批次回执并提交事务。
   - **一致性与安全约束**：
     - 翻页采集阶段只写入隔离临时表 `pg_temp`，任何一页 HTTP 失败、校验失败或超限中断均不会触碰目标表；
     - 若配置为 `incremental` 且强行指定 `replace_snapshot`，在 `ApiHttpSourceConnector.validate()` 阶段直接拒绝（防止增量误清历史）；
     - 保留单次空数据防误清保护开关（`landing.allowEmptySnapshotReplace`，默认 `false`，避免上游异常返回空数组时意外清空现有快照，可通过配置显式允许）。
2. **`CursorTracker` 支持可配置时间格式与时区（消除仅认 ISO-8601/epoch 写死）**：
   - 在 `cursor` 配置增加可选 `dateFormat`（如 `yyyy-MM-dd HH:mm:ss`）与 `timeZone`（如 `Asia/Shanghai`，默认 `UTC`）；
   - `parseInstant` 优先按配置的 `dateFormat` + `timeZone` 使用 `DateTimeFormatter` 解析，并按相同格式输出回看后的 `startValue`（如 `2026-11-16 10:52:40`）；未配置 `dateFormat` 时保持原有 epoch 与 ISO-8601 解析完全兼容。

---

## 2. 影响范围

- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiRawLandingService.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiHttpSourceConnector.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiSourceConfigNormalizer.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/ApiSourceContracts.java`
- `source/dts-ingestion/src/main/java/com/yuzhi/dts/ingestion/service/etl/api/CursorTracker.java`

---

## 3. 测试方法与验证标准

- **数据库集成与单元测试**（`ApiRawLandingServiceTest`、`ApiHttpSourceConnectorTest`、`CursorTrackerTest`）：
  1. 对应 **S1-TC10**：在真实/测试 PostgreSQL 中连续执行两轮 `replace_snapshot`，验证修改行替换、删除行消失、新增行写入、同表不同 `_dts_source_resource` 行完全保留。
  2. 对应 **S1-TC11**：模拟第 2 轮在拉取或发布前抛异常，验证事务回滚且目标表第 1 轮数据完整无损；验证默认 `allowEmptySnapshotReplace=false` 时空结果拒绝清空旧快照。
  3. 对应 **S1-TC12**：验证 `incremental + replace_snapshot` 被 `validate()` 拒绝；验证默认 `append_dedup` 回归全绿。
  4. 对应 **S1-TC13**：验证 `CursorTracker` 在 `yyyy-MM-dd HH:mm:ss` + `Asia/Shanghai` 下正确比较大小、推进游标与计算 `lookbackSeconds`；验证原有 ISO-8601 与 epoch 毫秒/秒用例全通过。
- **执行命令**：
  ```bash
  mvn -f source/pom.xml -pl dts-ingestion test \
    -Dtest="ApiRawLandingServiceTest,ApiHttpSourceConnectorTest,CursorTrackerTest"
  ```
- **完成标准**：所有用例通过；`ApiRawLandingService` 批次回执与恢复机制在两种 `writeMode` 下均一致生效。
