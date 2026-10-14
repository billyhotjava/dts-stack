# 202610 设备采购项目跟踪（客户《项目1014》）

**日期**：2026-10-14
**需求**：[`项目1014.xlsx`](项目1014.xlsx)。"客户原始表"是现场原始记录，按 一 / （一） / 1 / 4.1 分层列设备，按月份排布 7 个采购节点，附带金额。另外三个 sheet（项目基本信息、项目节点计划、项目付款计划）是拆分出来的结构化表头，**不带数据**。
**命名**：本域统一用 `eqp` 前缀。eqp 是 equipment 的缩写，指"设备采购"业务域。

## 1. 交付物

| 交付物 | 位置 | 说明 |
|---|---|---|
| 逆向导入 ZIP | [`pjm-dbt-model-20261014.zip`](pjm-dbt-model-20261014.zip) | SHA256 `9769774de7d8b2673090391fdfb5a362f9c4e5d9f38da83508e492653f959d6c`，111 个文件，不含 profiles、日志、运行结果 |
| dbt 源码 | [`../v4/pjm/dbt_model`](../v4/pjm/dbt_model) | 在 v4 项目 `pm_analytics_v3` 中扩展（版本 2.1.0 → 2.2.0）；原有 63 个节点未改动 |
| ODS 建表 | `../v4/pjm/dbt_model/ods_ddl/ods_eqp_create_tables.sql` | 3 张 `ods_eqp_*`，只建不删；字段映射在 `ods-field-mapping/ods_eqp_*.csv` |
| 测试数据 | [`test/`](test/) | `generate_eqp_test_data.py` 生成 19 台设备（4 级层级）、12 条节点计划、48 条付款计划；日期混用多种写法 |
| 大屏 | [`screen-instances/gpmc-eqp-tracking-1014.json`](screen-instances/gpmc-eqp-tracking-1014.json) | 由 `build_eqp_screen.py` 生成，格式与 v4 `screen-instances` 相同（`{{DATABASE_ID}}` 由部署脚本替换） |
| 指标口径 | `../v4/pjm/metric-handbook.md`「设备采购域」、`metric-registry.json` | 新增 16 个 `pjm_eqp_*` 指标和 2 个枚举字典；注册表共 93 个稳定代码 |

`../v4/pjm/pjm-dbt-model.zip` 是测试人员当前使用的旧包，没有动。它已经和 v4 源码不一致：源码多了 eqp 域，以本目录的新 ZIP 为准。

## 2. 模型（13 个，均带 eqp 前缀）

| 层 | 模型 | 粒度 / 作用 |
|---|---|---|
| STG | `stg_eqp__project_info` / `stg_eqp__node_plan` / `stg_eqp__payment_plan` | 类型转换与占位符收敛；只写到月份的计划（2026年9月、2026-09）按当月最后一天解析；付款比例 30%、0.3 统一为 30 |
| DWD 维度 | `dim_eqp_milestone` | 7 个标准节点：发布公示 → 完成招标 → 合同签署 → 设备到货 → 设备测试投入使用 → 设备验收 → 档案归档 |
| DWD 维度 | `dim_eqp_milestone_status` | 按期完成 / 逾期完成 / 逾期未完成 / 临期未完成 / 未到期 / 未排计划 |
| DWD 事实 | `biz_dwd_eqp_device` | 每行一个设备（含各层级）。按"父设备编号"还原层级，最多 4 级，超过时由测试拦截。金额只在叶子设备上统计 |

设备层级 CTE（`eqp_dev_*`）在设备、节点、付款三张事实表里各内联一份，三处文本相同、都只读 `stg_eqp__project_info`。没有改成 DWD 引用 DWD，也没有抽成宏：平台物化时的来源核验只接受参数为字符串字面量的表达式宏，宏里不能带表引用。
| DWD 事实 | `biz_dwd_eqp_milestone` | 设备 × 7 个节点。状态以当天为基准；甘特区段起点 = 上一节点的计划完成时间 |
| DWD 事实 | `biz_dwd_eqp_payment` | 每行一个付款节点。计划/实付金额 = 合同金额 × 比例 |
| DWS | `biz_dws_eqp_device_monthly` | 设备 × 计划月份：还原原始表"按月份排节点"的格子 |
| DWS | `biz_dws_eqp_milestone_progress` / `biz_dws_eqp_payment_monthly` | 节点进度；按月汇总的计划付款与实付 |
| ADS | `biz_ads_eqp_tracking_board` | 全层级跟踪台账：上级行的金额和节点数为下属汇总；包含 7 个节点的计划、实际、状态，以及健康状态（滞后、关注、正常） |
| ADS | `biz_ads_eqp_kpi` | 全部设备 + 每个一级设备的核心指标 |

需要确认的口径（目前按以下默认处理）：
- 金额统一按万元，表头没写单位的"批复金额"也按万元；
- 未付款没填时，按 合同金额 − 已付款金额 补算；
- 月份列按数据里的日期动态生成；
- 节点计划已过、但还没有实际完成时间，就算逾期。

## 3. 验证（2026-10-14）

在 Kunpeng 上用一次性的 PostgreSQL 17.6 容器（库名 `biadmin`）验证，没有碰测试环境：先导入 v4 的 10 张 ODS 和 3 张 eqp ODS 测试数据，再用 `dts-dbt:1.10.0` 执行。

- `dbt build`：`PASS=242 ERROR=0 WARN=0`，包括 76 个模型、165 个测试和 1 个钩子；字段契约全部开启强制。
- `dbt docs generate` 生成 manifest 和 catalog 后，用包内的 `build_import_zip.sh` 打包。
- 和旧包对比：原有 63 个模型的 SQL checksum、字段、`meta.dts`、依赖都没有变化，现场重新导入时预览应该判为 SKIP。
- 平台 SQL 守卫只允许白名单函数，eqp 的 SQL 没有用 `string_agg`、递归 CTE 和 `interval`。
- 抽查结果：
  - 层级汇总正确：例如"一 XX测控系统设备"的合同金额 2772.7 等于下属叶子设备合计；
  - 月份解析正确："2026年7月"解析为 2026-07-31；
  - 比例换算正确："0.4"换算为 40；
  - 未付款补算正确：光电跟踪仪 842.8 − 252.84 = 589.96。
- 大屏的 12 条 SQL 在"不筛选"和"三个筛选都选上"两种情况下都执行成功。

### 测试环境（bi.test，2026-10-14）

| 步骤 | 结果 |
|---|---|
| ODS | `biadmin.public` 建 3 张 `ods_eqp_*`，并灌入 `test/` 的测试数据（19 / 12 / 48 行） |
| 数据目录 | 对"数仓 (biadmin)"执行 JDBC 采集，新增 3 个数据集；密级设为 INTERNAL，和原有 ODS 一致（不设密级时，源登记会报 `SOURCE_NOT_AVAILABLE`） |
| 源清单 | 3 张表登记到计划 `77c33cca…` 的源清单，13 个源全部 AVAILABLE |
| 包检查 + 预览 | 53 个业务模型：eqp 10 个 CREATE，原有 43 个 SKIP，0 冲突、0 阻断 |
| 导入 | 10 个 eqp 模型导入为草稿；随后修复后的包重新导入，3 张 DWD 事实表更新到第 2 版 |
| 编译 | 10 个模型全部 PASSED |
| 物化构建 | **未通过**。发布候选 `4256b139…` 状态为 BUILD_FAILED，原因是 `MATERIALIZATION_SOURCE_MISSING`（平台缺口，见下） |

平台预览暴露了两个包问题，本地 `dbt build` 发现不了，均已修复（修复后 `dbt build` 仍为 PASS=242）：
1. 节点、付款事实表的 `meta.dts.sourceRefs` 只声明了主表，缺 `eqp_project_info`，预览报 `MODEL_SPEC_SOURCE_INVALID`。已在生成脚本里补上。
2. 两张事实表原来 JOIN 了 `biz_dwd_eqp_device`（DWD 引用 DWD）。现在改为直接从 STG 推导层级，和设备台账逐行比对 0 差异。

**平台缺口（阻断物化）**：导入时，包里的源定义（`eqp_sources.yml`）不会成为模型的实现产物。物化时，平台只能到部署的 dbt 工作区（`services/dts-dbt`）里找源定义。原有 PJM 模型能构建，是因为正式交付包的工作区自带 `dbt_model/models/pm_sources_v2.yml`。也就是说，**任何引入新 ODS 源的导入包，现在都无法在平台上物化**。

还没做：发布物化、大屏部署、页面验收（被上面的缺口阻断）。

## 4. 大屏设计

视觉沿用 [`v4/bi/dashboard-series-design.md`](../v4/bi/README.md) 定下的"浅色治理驾驶舱"方向（`enterprise-light`），不沿用旧实例的深色霓虹风格。

```
┌──────────────────────── 设备采购项目跟踪驾驶舱 ────────── 口径说明 ─ 时间 ┐
│ [一级设备▼] [责任单位▼] [健康状态▼]                       状态图例 │
│ 采购设备数 │ 合同签署率 │ 节点完成率 │ 逾期未完成节点 │ 合同金额 │ 付款进度 │
├──────────── 分层甘特（一级设备 → 分系统·设备 → 7 节点）──────┬─ 节点执行情况（堆叠柱）─┤
│                                                             ├─ 资金计划与执行（按月）─┤
├──────────── 跟踪明细（原表层级与顺序，健康状态红/黄/绿）────────────────────┤
```

- **分层甘特**：用设计器的 `gantt-chart`（`board-hierarchical` 模式），对应客户原表的"设备层级 × 月份节点"排布。点击一级设备，会弹出节点级明细。
- **KPI**：用支持数据绑定的 `number-card`，左侧加色条区分。`stat-card` 不支持数据绑定，所以不用它。
- **跟踪明细**：设备名称按层级缩进，健康状态通过 `conditionalRules` 着色。
- **筛选**：一级设备、责任单位、健康状态三个筛选对全部组件生效，责任单位的选项会随一级设备变化。

## 5. 升级时表名冲突（问题 3 的结论）

- **不用日期前缀**。日期前缀会让每次升级都换表名：大屏 SQL、BI 数据集、指标、权限都要重新绑定；平台也会把它们当成全新的模型，原来的审核和发布记录都接不上。
- **按业务域加前缀**（本次的 eqp），和现场正在运行的 `_v2` 表天然不重名。原有模型内容没变就是 SKIP，不会改动现场的表。
- **口径有破坏性变更时**，用 `_v3` 这类版本后缀新旧并行，大屏切换完成后再下线旧表。
- **交付脚本不再带 DROP**：
  - `ods_eqp_create_tables.sql` 一开始就是只建不删；
  - v4 原有的 `ods_create_tables_v2.sql` 也同步改了，去掉了 10 处 `DROP TABLE … CASCADE`。
- **平台缺口（待排期）**：导入预览目前不检查物理表名是否已经被别的项目的模型占用，或者属于没纳管的客户表。不同项目的模型如果物理表名相同，后发布的会把先发布的表替换掉。建议在预览阶段把这种情况判为阻断。

## 6. 下一步

1. 测试环境：用 ODS 建表脚本加 `test/load_eqp_test_data.sql` 准备 3 张 eqp 源表（或者通过接入任务导入），用新 ZIP 逆向导入。预览应为 eqp 13 个 CREATE，其余判为 SKIP 或按当前环境状态处理。然后发布物化。
2. 用 v3 `deploy-screens.sh` 的方式部署大屏（把 `INSTANCES_DIR` 指向本目录的 `screen-instances`），做页面验收。
3. 客户提供真实数据后，确认第 2 节列出的几项口径。
