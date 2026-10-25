# T14：PJM 旧模型与新模型包只读对账

类型：升级工具开发（只读检查），含替身与隔离 PG 测试；负责人：交付运维（待指派）；状态：**READY**（D26–D28、D31 已由用户 2026-10-25 确认）。
优先级：P0；初估：1.5–2 人日。
需求依据：R32、R34；通用约束见 [F2](README.md)。
输入依赖：新 PJM 包 `s10/it/pjm/models/pjm-dbt-model-20261020-r2-integrated.zip`（SHA256 记录在同名 `.sha256`）；D26（只处理 PJM）、D28（一致性口径）。
输出消费方：T15（退役前置条件与冻结清单）、T16（重建核对用的链式 SQL 与基线）、T08 现场流程。

## 目标

在现场改动任何数据之前，用一条只读命令证明：新包的 PJM 模型从现场现有的旧 ODS 出发、按旧表当时的构建日期重算，结果与现场现有的 stg/dim/dwd/dws/ads 完全一致。同时冻结现场原有的 PJM 对象清单，后续每一步都以这份清单为准。

本检查只证明**同一份数据下新旧模型逻辑一致**，不证明重新导入后全行一致；后者由 T16 按 D28 的口径分两部分核对（评审 RV-F2-02）。

## 技术设计

### 生成（开发侧，一次性）

- `upgrade/v3/tools/gen-pjm-reconcile.py <zip>` 读 ZIP 内的 `target/manifest.json`，取 `pm_analytics_v3` 的全部模型。生成两个文件，首行都写 `-- generated-from: <zip 文件名> sha256=<…>`；v3 测试核对这个 SHA 与仓库里 `.sha256` 一致：
  - `sql/pjm-model-reconcile.sql`：对账 SQL；
  - `sql/pjm-ods-expected.sql`：10 张 ODS 的字段声明，供 T15 使用。
- **链式 SQL**：每个非 ODS 模型按 manifest 的 `depends_on` 展开到 ODS 为止，上游模型改写成 CTE，只有 ODS 读物理表。这样结果只取决于 ODS 内容和计算日期，不受中间层现有表影响。
- **固定计算日期**：
  - 编译 SQL 里的 `current_date` 按词边界替换为该 dwd 自己的参数 `(:'asof_<model>')::date`；
  - 用到 `current_date` 的只有 9 个 dwd 模型，它们都有 `etl_time = now()`；
  - `now()` 只用于 `etl_time`，而 `etl_time` 不参与比较。
- 生成器同时输出逐模型的列分类，取值为 `business`、`technical` 或 `excluded`：
  - `technical`：`source_row_id`、`source_imported_at`、`source_system`、`source_table`，以及由 `source_row_id` 拼接的 `node_id`、`issue_id`、`risk_id`、`tech_state_id`（C72）；
  - `excluded`：只有 `etl_time`；
  - 其余为 `business`。
  
  分类依据是 manifest 中的列血缘与 SQL 文本，结果写入生成文件，由评审确认。
- 现场只用 Bash 和 PG 容器内的 psql。

### 运行（现场）

命令：
```
bash lib/pjm-legacy.sh check PG_CONTAINER [DATABASE=biadmin] DIR [--timeout=60s]
```

1. **冻结清单**，写入 `DIR/pjm-inventory.tsv`：
   - 记录 `biadmin.public` 中所有与 PJM 模型同名的对象，以及 10 张 ODS、6 个旧 stg 视图；
   - 字段为 `name	kind	rows	columns_sha256	fingerprint_sha256`；
   - 同时记录每个 dwd 的 `etl_time` 日期（`asof_<model>`）与数据库时区。
2. **引用检查**：在 `biadmin`、`dts_analytics`、`dts_platform` 中，查找 PJM 模型以外持有 `node_id/issue_id/risk_id/tech_state_id/source_row_id` 列的表，以及引用 `project_node:`、`quality_issue:`、`risk_info:`、`tech_state:` 前缀值的大屏和卡片。发现就 STOP，因为 D31 不保留这些 ID，必须先人工确认。现场外部系统不引用这些 ID 已由用户确认（C74），本检查只覆盖库内引用。
3. **逐模型对账**：每个模型在独立的 `BEGIN READ ONLY … ROLLBACK` 中，用链式 SQL（`asof` 取旧表 `etl_time` 的日期）与现场同名表比较。整行和逐列都转成文本做 `EXCEPT ALL` 多重集比较，只排除 `etl_time`。结果写入 `DIR/pjm-model-reconcile.tsv`：
   ```
   model	layer	in_inventory	new_rows	old_rows	only_new	only_old	diff_columns	verdict
   ```
   `verdict` 取值：

   | verdict | 含义 | 结论 |
   |---|---|---|
   | `SAME` | 一致 | — |
   | `DIFF` | 任何差异 | STOP，不再降为 WARN |
   | `ERROR` | 有 `B` 行但没有对应的 `M` 行，psql 原文写入 `DIR/private/pjm-model-reconcile.stderr` | STOP |
   | `MISSING` | 现场没有这个模型的对象 | 见下 |

4. **缺失模型必须显式确认**：`MISSING` 的模型列表写入 `DIR/pjm-missing-models.txt`，并输出它的 SHA256。T15 的 retire 必须带 `--confirm-missing=<该 SHA256>`，否则拒绝执行。T16 只允许这份清单里的模型在构建前不存在（评审 RV-F2-05）。在 84.99 上，这份清单就是预算、风险、测量等 17 个从未构建出的模型（C64）。
5. **末行汇总**：
   ```
   pjm-model-check: PASS|STOP same=<n> diff=<n> error=<n> missing=<n> missing_sha256=<…> inventory_sha256=<…> package_sha256=<…>
   ```
   退出码：0 表示 PASS；1 表示 STOP；2 表示无法运行（参数非法、库不存在、生成文件头不符、时区无法读取）。

## 错误路径

- 现场不是 v4 构建：相关模型 DIFF 或 ERROR，STOP，提示先确认版本，不要退役旧 ODS。
- 同一链路上的 dwd `etl_time` 不在同一天：按各自日期计算；某个 dwd 表为空、取不到 `etl_time` 时，该模型及其下游 ERROR。
- 缺少 `ensure_date_helpers` 创建的辅助函数：ERROR，原文指出缺失的函数。
- 超时：ERROR；`--timeout` 最大 600s。

## 影响范围

新增：
- `upgrade/v3/lib/pjm-legacy.sh`：本任务实现 `check`，T15/T16 在同一文件中继续增加子命令；
- `sql/pjm-model-reconcile.sql`、`sql/pjm-ods-expected.sql`（生成文件）；
- `tools/gen-pjm-reconcile.py`；
- `tests/test-pjm-legacy.sh`。

README、om.html 各增加一节。

## 验证（RED→GREEN）

- TC84：
  - 84.99 旧库：46 个 SAME、17 个 MISSING、0 个 DIFF，结论 PASS，清单与缺失列表的 SHA256 写入证据；
  - 隔离 PG 替身：篡改一行业务值 → DIFF 并列出列名；把某个 dwd 的 `etl_time` 改到另一天 → 固定日期后仍 SAME（证明日期固定生效）；去掉日期替换 → 出现 DIFF（证明测试有效）；超时设为 1ms → ERROR；生成文件头不符 → 退出码 2；
  - 构造一个引用 `node_id` 的外部表 → STOP。
- 只读断言：执行前后各表的 `n_tup_ins/upd/del` 不变，也没有新建任何对象。

## Definition of Done

TC84 通过；v3 测试套件通过；手册写明“check 不是 PASS，以及缺失清单未确认时，不得执行 retire”；证据入 `it/`。

## 实际结果

尚未实现。2026-10-25 用会话临时脚本在 84.99 做过逐层（非链式、未固定日期）的只读对账，得到 C63 的结论，脚本未入库。
