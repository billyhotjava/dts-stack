# T16：PJM 重新接入与重建核对

类型：现场流程与升级工具（只读核对），含 84.99 完整演练与页面验收；负责人：交付运维、测试、业务验收人（待指派）；状态：**IN_PROGRESS**（核对命令与隔离 PG 演练完成；84.99 部署库完整演练 TC87、页面验收 NOT_RUN）。
优先级：P0；初估：2–2.5 人日（含演练）。
需求依据：R32、R34（复核 R21）；通用约束见 [F2](README.md)。
输入依赖：
- T13：biadmin 已登记为数据湖；
- T14：check 为 PASS，并产出链式 SQL、列分类、冻结清单和缺失清单；
- T15：退役清单、备份、指纹和日志；
- 原始 Excel（D29）；
- 新 PJM 包 r2。

输出消费方：T08 现场执行；sprint107 §9 交付记录。

## 目标

按固定顺序用原始 Excel 重建 PJM 数据，每一步都有只读核对。核对按 D28 分成两部分：
- **业务内容严格一致**：按固定计算日期，除技术列外逐行一致；
- **技术追踪字段按预期变化**：导入时间、来源行 id 和由它拼接的 ID 会变化，并且能与旧值一一对应。

8 张大屏的显示保持不变。重复导入、在 ODS 为空时构建、只完成一半等误操作或失败，都能被发现并有明确的处理方法。

## 现场顺序（写入 om.html 与 steps.html）

| 步 | 操作 | 入口 | 通过条件 |
|---|---|---|---|
| 0 | 8 张大屏页面截图，作为验收基线 | 大屏预览 | — |
| 1 | 只读对账、冻结清单 | `pjm-legacy.sh check` | PASS；缺失清单经人确认（T14） |
| 2 | 冻结写入，退役旧 ODS | 停用相关接入任务与调度 → `preview` → `retire --confirm-missing=… --yes` | 生成 `RETIRED` 与退役清单（T15） |
| 3 | 导入新 PJM 包（已导入则跳过） | 模型导入页面 | 53 个模型草稿导入成功 |
| 4 | **只构建 10 个 ODS 模型**（建空表） | 构建页面只选这 10 个，不带下游 | 10 张 ODS 由 `dts_schema_only` 新建，无 MISMATCH |
| 5 | 为 10 张 ODS 创建绑定模型的文件接入任务，**每份原始 Excel 只导入一次** | 接入页面；导入前用 `sha256sum` 与退役清单中的文件哈希核对 | 执行成功 |
| 6 | 导入核对 | `pjm-legacy.sh verify-import` | PASS |
| 7 | 构建下游 dwd/dws/ads | 构建页面 | 构建成功 |
| 8 | 构建核对 | `pjm-legacy.sh verify-build`；`diagnose.sh` 第 7 段 | 均无 STOP |
| 9 | 页面验收 | 8 张大屏与第 0 步截图对比 | 数字一致；预算、风险组件第一次有数据（C64），由业务确认 |

每一步之后都可以执行 `pjm-legacy.sh status`，查看逐表状态和允许的下一步（见 T15）。

## 技术设计

### verify-import（只读）

结果逐表写入 `DIR/pjm-import-check.tsv`，字段为：
```
table	old_rows	new_rows	old_file_hash	new_file_hash	business	technical	verdict
```

**业务部分**：比较 ODS 业务字段的 `md5` 多重集，与退役前的指纹严格一致。

**技术部分**，逐项核对：
- `_dts_file_hash` 与退役前相同；
- `(_dts_source_sheet, _dts_row_number)` 与退役前一一对应，且每个对应行的业务 md5 相同；
- `_dts_import_time` 落在本次接入执行的时间窗口内；
- `_dts_execution_id`、`_dts_task_id` 属于本次接入任务。

由此生成 `DIR/pjm-id-map/<表>.tsv`（旧 id → 新 id）作为追溯证据。

`verdict` 取值：

| verdict | 含义 | 结论 |
|---|---|---|
| `SAME` | 业务一致，技术字段按预期 | — |
| `NEW_CONTENT` | 退役前为 0 行、现在有数据（预算、风险等） | INFO |
| `NOT_IMPORTED` | 退役前有数据、现在为 0 行 | STOP |
| `DUPLICATED` | 每个业务 md5 的次数都是原来的整数倍且大于 1，或同一个 `(sheet, row_number)` 出现多次 | STOP；先用接入回滚第一级清空，再导入一次 |
| `FILE_CHANGED` | 文件哈希不同 | STOP；Excel 已经变化，不属于本流程，改走业务验收，并由用户书面确认后另行处理 |
| `DIFF` | 文件相同但业务内容不同，说明 v2.2.3 的解析与 06patch 不同 | STOP；列出前 20 个缺失或多出的指纹计数，不输出明文 |

### verify-build（只读）

对 T14 冻结清单中的每个 PJM 对象，以及 T14 缺失清单中的模型，做两项严格检查，结果写入 `DIR/pjm-build-check.tsv`：

1. **业务内容（固定日期）**：用 T14 的链式 SQL，从新 ODS 出发，`asof` 取**旧表的构建日期**（冻结清单中记录的 2026-10-23 等）。结果只取 `business` 列，与 T15 留下的 `business` 指纹严格比较。任何差异都 STOP，包括行数、业务键和非日期字段。日期造成的差异不会出现，因为计算日期已经固定（评审 RV-F2-04）。
2. **构建忠实度**：同一链式 SQL，`asof` 取**新表 `etl_time` 的日期**。结果与新建的表比较，除 `etl_time` 外全部列严格一致，证明构建确实执行了这份 SQL。
3. **技术列**：
   - `source_row_id` 与新 ODS 的 id 一一对应；
   - `source_imported_at` 等于新 ODS 的 `_dts_import_time`；
   - `node_id`、`issue_id`、`risk_id`、`tech_state_id` 等于“前缀 + 新 `source_row_id`”；
   - 通过 `pjm-id-map` 可以追溯到旧 ID（D31）。

`verdict` 取值：

| verdict | 含义 | 结论 |
|---|---|---|
| `SAME` | 上述各项都通过 | — |
| `EMPTY_AFTER_BUILD` | 冻结清单中原来有数据，现在为 0 行 | STOP；导入后重建，或 `restore --marts` |
| `LOST` | 冻结清单中的对象不存在 | STOP |
| `DIFF_BUSINESS` / `DIFF_BUILD` / `DIFF_TECHNICAL` | 对应检查不一致 | STOP |
| `NEW_MODEL` | 缺失清单中的模型现在有数据；报告行数，并按第 2 项做构建忠实度检查 | INFO |

只有 T14 缺失清单里的模型允许在构建前不存在，其他任何对象缺失都 STOP（评审 RV-F2-05）。

### 失败与恢复（评审 RV-F2-03）

| 情况 | 识别方式 | 处理 |
|---|---|---|
| 新 ODS 只建出一部分 | `status` 显示部分表为 `REBUILT_EMPTY`、部分为 `RETIRED` | 前进：在页面补建其余 ODS。不允许对已重建的表执行 `restore --ods` |
| 导入只完成一半 | `verify-import` 中部分表为 `NOT_IMPORTED` | 补导缺失的表 |
| 重复导入 | `DUPLICATED` | 对该任务执行接入回滚第一级（`POST /api/ingestion/rollback/analyze` → `/execute`），清空目标表后重导一次。`TRUNCATE` 不会重置自增序列，新 id 会继续增长，这在预期之内（D31） |
| 构建只完成一半，或在 ODS 为空时构建 | `verify-build` 中部分表为 `EMPTY_AFTER_BUILD` 或 `DIFF_*` | 第 1 级回退：`restore --marts --tables=…` 先恢复大屏显示，再补导和重建 |
| 放弃重建 | — | 第 1 级回退恢复大屏数据；旧 ODS 只对仍为 `RETIRED` 的表执行 `restore --ods`，已重建的表保持新 ODS，旧数据用 `--to-scratch` 查看（D32） |

## 错误路径

- 第 4 步误带了下游：verify-build 报 `EMPTY_AFTER_BUILD`（TC89）。
- 第 5 步重复导入：报 `DUPLICATED`（TC88）。
- 构建后大屏密级发生变化：T12 的检查（diagnose 第 7 段）只允许上调（TC91）。

## 待验证（演练第一步先确认，结论写回本节）

1. 构建页面能否只选 10 个 SOURCE/ODS 模型作为构建对象（第 4 步）。如果不能，改用页面允许的最小选择，并在第 6 步之前确认下游没有被一起构建。
2. 接入回滚第一级对绑定模型的 ODS 是否可用（TC88）。
3. 旧 ODS 的 51 条目录登记与新 ODS 发布是否冲突（见 T15 待验证）。
4. 新接入写入的 `_dts_source_system` 值（06patch 写的是文件名）。它只影响技术列，但要记录下来。

## 影响范围

- `upgrade/v3/lib/pjm-legacy.sh`：`verify-import`、`verify-build` 子命令；
- `tests/test-pjm-legacy.sh`；
- `om.html`、`steps/steps.html` 增加“PJM 数据重建”一节。

不改 platform、ingestion、analytics 代码。

## 验证

- TC87：在 84.99 完整演练。原始 Excel 使用 `s10/it/pjm/testdata/project-management/` 下的 10 份文件，文件哈希与旧 ODS 一致（C71）。部署和构建前须经用户确认。
- TC88、TC89、TC91、TC92。
- 替身各构造一例：重复导入、行号重复、缺失、文件变化、业务内容不同、技术列不对应、冻结清单中的对象丢失。

## Definition of Done

- TC87–TC89、TC91、TC92 通过；
- 8 张大屏页面截图前后一致，新增的预算、风险组件经业务确认；
- 手册更新；
- 源码/测试、正式构建/交付包、容器部署、真实页面验收四个阶段的证据分别入 `it/`。

## 实际结果

2026-10-25 实现于 `lib/pjm-legacy.sh`：`verify-import`、`verify-build`；om.html 第 9 步写入现场顺序，README 同步。

与设计的差异：
- 技术字段的核对分到两处：
  - `verify-import` 核对每个（sheet, 行号）对应的业务行相同，并生成旧 id 到新 id 的映射；为此退役时多记录一份按（sheet, 行号）排列的旧 id 指纹；
  - `verify-build` 用新表构建日期做全列严格比对，一并证明 `source_row_id`、`source_imported_at` 和派生 ID 都来自新 ODS。
  
  因此不再单独检查导入时间窗口和执行 ID。
- 空的 dwd 表没有构建日期，重算按当天日期进行，结果同样为空。`check` 也做了同样处理。

隔离 PG 演练，第二轮，共 4 项：
- 有一张 KEEP 表时退役；
- 未建 ODS 时 `verify-import` 报 `NOT_BUILT`；
- 重复导入报 `DUPLICATED`，清空后重导一次 → PASS，`pjm-id-map` 中 50 行的新旧 id 都不相同；
- 今天（2026-10-25）按 dbt 的方式重建下游后，`verify-build` PASS：45 个 SAME、9 个 NEW_MODEL。旧表是 2026-01-15 构建的，含一行依赖日期的数据，固定旧日期后业务列一致，按新日期重算后全列一致；
- 清空一张大屏表 → `EMPTY_AFTER_BUILD`；修改 ODS 后未重建 → `DIFF_BUILD`。

演练过程发现并修正了两个问题：
- 有 KEEP 表时，备份缺少这张表，导致临时库核对失败。当时退役被正确拦下，库内没有任何改动；
- 空 dwd 表的构建日期为空，导致下游被误判为 ERROR。

未执行：
- 84.99 部署库上按现场顺序的完整演练（TC87），需要先部署含 T13 的镜像，并在退役前、构建前取得用户确认；
- 页面截图对比验收。

待验证（见上）：
- 构建页面能否只选 10 个 ODS；
- 接入回滚第一级对绑定模型的 ODS 是否有效；
- 旧目录登记与新 ODS 发布是否冲突；
- 新接入写入的 `_dts_source_system` 值。
