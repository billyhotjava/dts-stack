# T15：旧 PJM ODS 退役与恢复

类型：升级工具开发（会改数据，默认只预览），含替身与隔离 PG 测试；负责人：交付运维（待指派）；状态：**IN_PROGRESS**（源码与隔离 PG 测试完成；84.99 部署库未执行 retire；待随 T08 出包）。
优先级：P0；初估：2–3 人日。
需求依据：R33；通用约束见 [F2](README.md)。
输入依赖：T14 的 `check` 为 PASS，并取得冻结清单与缺失清单的 SHA256；D27（暂停写入、备份、留指纹后删除，不做 schema 归档）；D32（分级回退）。
输出消费方：T16（新 ODS 建表、导入与构建核对）；T08 现场流程。

## 目标

从 `biadmin.public` 中移走 06patch 留下的、会阻断新包建表的 PJM ODS（C59/C60），让新包按自己的声明新建 ODS。必须保证三点：
- **被删除的数据与备份完全是同一版本**，备份到删除之间不会有任何写入；
- 退役前留好可恢复的备份和行指纹；
- 任何中间失败都有明确的下一步。

大屏读取的 dwd/dws/ads、EQP 与财务表一律不动。

## 范围（固定清单，写在脚本里）

| 对象 | 内容 | 处理 |
|---|---|---|
| ODS 表（10） | `ods_budget_v2`、`ods_material_info_v2`、`ods_progress_measure_v2`、`ods_project_subject_domain_v2`、`ods_quality_issue_v2`、`ods_quality_measure_v2`、`ods_risk_info_v2`、`ods_risk_measure_v2`、`ods_tech_state_measure_v2`、`ods_tech_state_v2` | 结构不符合新包声明的退役（RETIRE）；已符合的保留（KEEP） |
| 旧 stg 视图（6） | `stg_pm__{material_info,progress_measure,project_subject_domain,quality_issue,quality_measure,tech_state}_v2` | 随所依赖的 ODS 一起删除，新包构建时重建（C61） |
| 只锁定、备份、留指纹 | T14 冻结清单中的 PJM `dim_*`/`biz_*` 表（84.99 为 40 张） | 供 T16 核对和 `restore --marts` 使用 |
| 不涉及 | `ods_eqp_*`、`stg_eqp__*`、`ods_finance_*` 及其他非 PJM 对象；平台目录元数据 | 不读、不改 |

## 命令

```
bash lib/pjm-legacy.sh preview PG_CONTAINER [DATABASE=biadmin] DIR
bash lib/pjm-legacy.sh retire  PG_CONTAINER [DATABASE=biadmin] DIR --confirm-missing=<sha256> --yes
bash lib/pjm-legacy.sh status  PG_CONTAINER [DATABASE=biadmin] DIR
bash lib/pjm-legacy.sh restore PG_CONTAINER [DATABASE=biadmin] DIR (--ods [--tables=a,b] | --marts [--tables=…] | --to-scratch) --yes
```

## 技术设计

### preview（只读）

逐表输出到 `DIR/pjm-legacy-preview.tsv`，字段为：
```
table	exists	rows	business_columns	dts_columns	dependents	action
```

| 字段 | 取值 |
|---|---|
| `business_columns` | `SAME`，或 `DIFF:<列>` |
| `dts_columns` | `NONE`、`LEGACY`、`CURRENT` |
| `action` | `RETIRE`、`KEEP`、`ABSENT`、`STOP` |

判为 STOP 的情况：
- 业务字段与新包不同；
- 存在清单以外的依赖对象；
- 没有 T14 的 PASS 结论；
- 当前对象与 T14 的冻结清单不一致：对象缺失、行数不同或字段不同（RV-F2-05）。

### 写入冻结前置条件（retire 开始时检查，全部只读；任一不满足即 STOP，评审 RV-F2-01）

1. **接入**：`dts_platform.ingestion_execution` 中，目标是上述 ODS 的任务没有处于运行、排队或待重试状态的执行；这些任务的定时调度已停用。脚本列出这些任务，由操作人在页面上停用。
2. **调度**：Airflow 的 scheduler 和 triggerer 已停止。v3 升级后这两个服务本来就保持停止；如果已经启动过，先按手册停止。
3. **模型构建**：`dts_platform.modeling_materialization_dispatch` 中没有进行中的构建派发。
4. **空间**：`DIR` 所在磁盘的剩余空间，不少于待备份对象大小之和的 2 倍。

### retire（需 `--confirm-missing` 与 `--yes`）

1. **记日志**：向 `DIR/pjm-legacy-journal.tsv` 追加 `RETIRE_BEGIN`，记录清单和缺失清单的 SHA256。
2. **开一个持锁会话**：用 coproc 起一个 psql 会话：
   ```
   BEGIN;
   SET LOCAL lock_timeout = '5s';
   LOCK TABLE <待退役 ODS 与冻结清单中的 PJM 表> IN EXCLUSIVE MODE;
   ```
   `EXCLUSIVE` 模式会阻止一切写入，包括 dbt 替换表，但允许读和 `pg_dump`。这把锁一直持有到第 6 步提交或回滚，所以备份与删除之间不可能有写入。
3. **在持锁会话里复核并留指纹**：
   - 复核冻结清单：对象存在、行数一致、字段一致；
   - 生成行指纹，写入 `DIR/private/fingerprints/<表>.<kind>.tsv`，内容为已排序的 `md5<TAB>count`，分为以下几类：
     - ODS 的业务字段指纹；
     - ODS 的 `(_dts_source_sheet, _dts_row_number, 业务 md5)`，供 T16 生成新旧 id 映射；
     - `dim_*`/`biz_*` 的两套指纹：`all`（除 `etl_time` 外的所有列）和 `business`（按 T14 的列分类，去掉 technical 列）；
   - 记录每张 ODS 的 `_dts_file_hash`、`_dts_source_file`、行数。
4. **备份**：从另一个会话执行 `pg_dump -Fc`，对象为待退役的表、视图和冻结清单中的 PJM 表，输出到 `DIR/private/pjm-legacy.dump`（权限 0600），记录 SHA256。
5. **证明备份与将要删除的是同一版本**：
   - 把备份中的 ODS 用 `pg_restore` 恢复到临时库 `pjm_legacy_verify_<时间戳>`；
   - 在临时库里计算同样的指纹，必须与第 3 步完全相同；
   - 然后删除临时库。临时库不是已登记的数据源，目录同步不会扫描它。
6. **删除**：
   - 先在日志追加 `DROP_COMMITTING`，记录备份 SHA256；
   - 在持锁会话里执行：
     ```
     DROP VIEW <6 个视图>;
     DROP TABLE <RETIRE 的 ODS>;   -- 不用 CASCADE
     ```
   - 确认这些对象已不存在、冻结清单中的 PJM 表行数不变后 `COMMIT`；
   - 提交后再次查询确认，在日志追加 `RETIRED`，并写 `DIR/pjm-legacy-retired.json`，内容包括逐表行数、类别、文件哈希，以及备份和指纹的 SHA256。
7. **任何一步失败**：持锁会话回滚，日志追加 `RETIRE_ABORTED <原因>`，库内没有任何变化。

### status（只读）

把日志与库内实际状态合并，逐表给出当前状态和允许的下一步。状态与处理：

| 状态 | 判定 | 允许的下一步 |
|---|---|---|
| `RETIRE_PENDING` | 日志只有 `RETIRE_BEGIN` 或 `RETIRE_ABORTED`，对象都在 | 重新执行 retire |
| `RETIRED_NO_RECEIPT` | 日志停在 `DROP_COMMITTING`，但对象已不存在（提交成功、回执未写） | 重新执行 retire，补写 `RETIRED` 与清单，沿用已有备份和指纹，不重新备份 |
| `RETIRED` | 已退役，同名表不存在 | 进入 T16 第 4 步；或 `restore --ods` |
| `KEEP` | 保留复用 | 不需要处理 |
| `REBUILT_EMPTY` / `REBUILT_LOADED` | 已由新包建表（结构与新声明一致），为空或已有数据 | 继续 T16（前进），旧 ODS 只能 `--to-scratch` 查看 |
| `UNKNOWN` | 同名表存在，但结构既不是旧的也不是新声明 | STOP，人工处理 |

### restore（需 `--yes`，按 D32 分级）

- `--marts`：第 1 级，恢复大屏数据。
  - 用 `pg_restore --clean --if-exists -t` 把备份中的 PJM `dim_*`/`biz_*` 恢复回去，可用 `--tables` 只恢复部分表；
  - 任何时候都可以执行，用于空 ODS 构建或构建只完成一半的情况；
  - 恢复后，平台对这些模型的关系证据已过期，下一次构建会再次替换，手册要写明这一点。
- `--ods`：第 2 级，回到退役前。
  - 只处理状态为 `RETIRED` 且同名表不存在的表，可用 `--tables` 选择；`KEEP` 的表不动；
  - 某张表已经是 `REBUILT_*` 时，这张表不能回退，脚本说明原因，并提示改用 `--to-scratch`；
  - 恢复后重建对应的旧 stg 视图，并按指纹校验。
- `--to-scratch`：把旧 ODS 恢复到独立的临时库 `pjm_legacy_restore`，只用于查看或比对，不影响 `biadmin`；用完由脚本删除。

## 错误路径

- 获取锁超过 5 秒：说明有写入或构建正在进行，回滚，提示检查前置条件。
- 冻结清单在 check 之后发生变化：STOP，要求重新执行 check。
- 备份、临时库恢复或指纹比对失败：在删除之前停止。
- 提交后回执丢失：用 `status` 识别为 `RETIRED_NO_RECEIPT`，重新执行 retire 补写，不会重复备份或重复删除。

## 影响范围

- `upgrade/v3/lib/pjm-legacy.sh`：`preview`、`retire`、`status`、`restore` 子命令；
- `sql/pjm-ods-expected.tsv`：由 T14 的生成器产出；
- `tests/test-pjm-legacy.sh`、`tests/integration-pjm-legacy.sh`（隔离 PG）；
- README、om.html。

## 验证（RED→GREEN）

- TC85：preview 的分类结果与各项 STOP 条件；冻结清单发生漂移时 STOP。
- TC86：在隔离 PG 副本上执行 retire：
  - 另开一个会话持续写入其中一张 ODS，retire 因锁超时中止，库内无变化；
  - 停止写入后重试成功，临时库指纹与第 3 步一致；
  - EQP、财务及 PJM `dim_*`/`biz_*` 的指纹前后相同。
- TC92：恢复与失败状态，见复核记录 §3，包括：
  - 提交后回执丢失；
  - 部分表为 KEEP、部分为 RETIRE；
  - 新 ODS 只建出一部分；
  - 导入只完成一半；
  - 构建只完成一半；
  - 三种 restore 方式。
- TC89：`restore --marts`。

## 待验证

旧 ODS 在平台目录中有 51 条登记（C67）。删除后，这些登记与新 ODS 的模型发布、目录同步之间是否冲突，在 TC87 演练中核对。如有冲突，另开任务处理平台侧，不在本脚本里修改目录元数据。

## Definition of Done

TC85、TC86、TC89、TC92 通过；v3 测试套件通过；手册写明以下内容：
- 写入冻结的操作步骤；
- 执行顺序；
- 三级回退各自的适用条件；
- 本工具不涉及的对象。

证据入 `it/`。

## 实际结果

2026-10-25 实现于 `lib/pjm-legacy.sh`：`preview`、`retire`、`status`、`restore`（`--ods`/`--marts`/`--to-scratch`/`--drop-scratch`），与 T14 的 `check` 共用同一证据目录；README 与 om.html 第 8 步。

与设计的差异：
- 恢复按 TOC 条目逐表进行（表、数据、序列、默认值、约束、视图），不恢复普通索引；PJM 的 ODS 与大屏表只有主键约束，核对以指纹为准。
- `--rehearsal` 只跳过 Compose 归属与 Airflow 容器检查，接入执行与构建派发检查照常进行。

测试：
- 离线 `tests/test-pjm-legacy.sh` 28 项。
- 隔离 PG `tests/integration-pjm-legacy.sh`（含 T16 后共 20 项），其中退役与恢复 10 项：
  - 正式 PG 要求，以及缺失清单 SHA 不符时拒绝执行；
  - 有未结束的接入或构建时 STOP；
  - 另一会话持写锁 → 5 秒放弃，库内无变化；
  - check 之后数据有变化 → STOP；
  - 成功退役：10 张表与 6 个视图删除，大屏表指纹不变；备份恢复到临时库后 22 个 ODS 指纹与每张大屏表的两份指纹一致，临时库已删除；重跑不重复执行；
  - 回执丢失 → `RETIRED_NO_RECEIPT` → 只补写回执；
  - 一张 ODS 已按新包重建 → `restore --ods` 拒绝；其余 9 张连同 6 个视图恢复，指纹一致；
  - 清空的大屏表 → `EMPTY_AFTER_BUILD` → `restore --marts` 逐行恢复；
  - `--to-scratch`、`--drop-scratch`。

84.99 部署库上只读运行 preview（10 张均为 RETIRE：4 张无追踪字段、6 张为旧追踪字段并各有 1 个旧视图）和 status。retire 未在部署库执行。
