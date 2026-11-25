# F9/S1/T04：API 落库快照模式与多形态时间游标

归属：[F9](../../README.md) / [S1](README.md) · 类型：后端重构（`dts-ingestion`） · 状态：**DRAFT**

---

## 1. 目标与重构内容

先实现 H08 所需的完整快照发布。H09 的多格式时间游标在用友交付可验证的增量及补采契约后纳入实施。复用 [Sprint 109/F2/S14 目标表规则](../../../../../sprint-109-202611-protocol-ui-review/features/F2-数据集成完善与稳定性治理/stories/S14-三类接入目标表规则统一与去阻断重构/README.md)。

1. **可配置 ODS 落库写入模式 `landing.writeMode`（`ApiSourceContracts`、`ApiSourceConfigNormalizer`、`ApiRawLandingService`）**：
   - 在 `landing` 配置中新增 `writeMode`（字符串枚举）：
     - `append_dedup`（默认）：沿用按资源和内容哈希去重追加。
     - `replace_snapshot`：仅用于 `syncMode = full_refresh` 的普通全量运行，按物理目标、`_dts_task_id` 和资源标识确定归属。沿用同一物理表写入互斥，校验运行时冻结的范围及批次顺序，禁止旧批次覆盖已发布的新批次。在同一事务内只替换本任务该资源的旧数据，插入已确认的完整暂存结果并写回执。
   - **一致性与安全约束**：
     - 仅对目标结构、删除权限和任务归属均可验证的目标启用。现有行缺少可靠归属时保留原数据，须先按现有 ODS 规则核对归属或选用已授权的独占目标表。禁止对增量、回补窗口或跨范围变更套用快照覆盖。
     - 发布前校验业务响应、冻结的组织/账套和过滤范围、分页完成条件，以及源端约定的总条数或等价完整性证据。有 `data.total` 时比较同一快照范围的采集行数。遇到缺页、范围变化、总数不符或无法证明完整时，失败并保留最近成功快照。
     - 快照在暂存和目标表均保留源记录的出现次数。不能沿用 `append_dedup` 的内容哈希唯一约束丢弃两个合法同值行。实施前验证目标索引及已有读者兼容性。
     - `landing.allowEmptySnapshotReplace` 默认关闭。仅当授权启用且源端证明确实为空时，允许以空快照清理该任务范围。取消、超限或提交失败沿用现有回执与恢复逻辑。
2. **候选能力，`CursorTracker` 的时间格式、时区与补采窗口**：
   - 在 `cursor` 配置增加可选 `dateFormat`（如 `yyyy-MM-dd HH:mm:ss`）与 `timeZone`（如 `Asia/Shanghai`，默认 `UTC`）；
   - 统一定义解析、游标回看和回补上下界的序列化，以源端确认的时区和边界为准。回补继续与日常游标隔离。历史版本回算以源端或 DTS 已留存版本为限。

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
  1. **S1-TC10**：两轮替换后逐内容及出现次数比对，检查同表其他任务的同名资源和本任务其他资源均保留，覆盖并发写入、旧批次晚到及重复回执。
  2. **S1-TC11**：分别验证中途错误、非空成功体总数不符、范围变化、提交失败及取消。最近成功快照完整保留。另测默认拒绝空响应替换与授权后合法发布完整空批次。
  3. **S1-TC12**：增量、回补、归属不清的目标拒绝 `replace_snapshot`。默认 `append_dedup` 及既有目标回归。
  4. **S1-TC13**（候选）：验证北京时间格式的游标比较、回看、补采上下界，以及 ISO-8601/epoch 兼容。
- **执行命令**：
  ```bash
  mvn -f source/pom.xml -pl dts-ingestion -am verify
  ```
- **完成标准**：本期用例在测试 PostgreSQL 留证。两种 `writeMode` 的批次回执和恢复机制均按原有约束生效。
