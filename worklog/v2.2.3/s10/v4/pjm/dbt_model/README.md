# Project Management dbt Model (v4)

标准 dbt 项目，现场部署使用。

## 目录结构

```text
dbt_model/
├── dbt_project.yml              # dbt 项目配置（profile=dts）
├── package-contract.yml         # ZIP 完整性、模型数量与导入边界契约
├── model-governance.md          # 建模分层与命名治理规则
├── models.tsv                   # 76 个 dbt 节点的分层清单
├── macros/                      # 通用宏
│   ├── ensure_date_helpers.sql
│   ├── get_custom_schema.sql
│   ├── nullif_placeholder.sql
│   ├── parse_date_safe.sql
│   └── parse_numeric_safe.sql
├── models/
│   ├── pm_sources_v2.yml        # ODS 源表声明
│   ├── eqp_sources.yml          # 设备采购域（eqp）ODS 源表声明
│   ├── eqp_stg.yml / eqp_schema.yml  # 设备采购域字段契约与 DTS 语义（由 scripts/sync_eqp_contracts.py 生成）
│   ├── pm_stg_v2.yml            # STG 层字段与测试
│   ├── pm_schema_v2.yml         # DWD/DWS/ADS 层字段与测试
│   ├── stg/                     # 标准化层（view）
│   ├── dwd/                     # 明细 + 维度（table）
│   ├── dws/                     # 主题汇总（table）
│   └── ads/                     # 看板 KPI（table）
├── scripts/
│   ├── sync_schema_contracts.py # 从已验证关系同步字段契约和 DTS 语义
│   └── build_import_zip.sh      # 生成可逆向导入的可复现 ZIP
├── target/
│   ├── manifest.json            # dbt 解析制品（逆向导入必需）
│   └── catalog.json             # 真实关系/字段目录（逆向导入必需）
├── tests/                       # 自定义 dbt 数据测试
└── ods_ddl/
    ├── ods_create_tables_v2.sql # ODS 建表 DDL
    ├── ods-field-mapping/       # Excel 字段到 ODS 列的映射 CSV
    └── ods-verify/              # 各业务表字段口径核对文档
```

逆向建模使用仓库上一级生成的 `pjm-dbt-model.zip`。该 ZIP 是“源项目 +
离线解析制品”的交付包，不是只含 SQL 的源码包。重新生成前先在已验证测试库
执行 `dbt docs generate`，刷新 `target/manifest.json` 和
`target/catalog.json`，然后运行：

```bash
./scripts/build_import_zip.sh
```

脚本会把指标口径手册和机器可读注册表分别复制为 ZIP 内的
`docs/metric-handbook.md`、`docs/metric-registry.json`，但逆向导入只创建模型与
实现，不会自动创建指标。注册表含 77 个稳定代码，其中 76 个可登记为指标，
`pjm_qual_count` 仅是图表上下文辅助序列。可登记指标必须在依赖模型上线并形成
资产后，由用户在指标工作台逐条登记和绑定。

## 逆向导入验收（2026-09-22）

模型包内含 8 个业务维度的定义和字段映射，不再要求目标环境预建对应维度。
选择目标数仓规划后，统一设置数据域、业务过程、数据集市/主题域及发布密级；
默认全选 43 个业务模型，单个模型仍可自定义。来源登记直接在导入页完成，
把 10 个 `source.pm_analytics_v3.pm_ods_v2.*` 映射到对应 `ods_*` 表。
已登记并确认的来源可重复使用，首次登记无需先建模型。

真实验收目标为网信部的部门公共层；43 个模型已成功创建为草稿，
工作台选择网信部查看。导入成功不代表发布或物化成功。

## 设备采购域（eqp，2026-10-14 新增，2026-10-14 改为任务口径）

`eqp` 是 equipment 的缩写，指客户《项目1014》设备采购项目跟踪表（`worklog/v2.2.3/s10/202610/项目1014.xlsx`）。
客户是做设备的：**设备编号 / 设备名称即任务编号 / 任务名称**，模型字段统一为 `task_*`（Excel 表头与 ODS 列名不变）。
本域所有表名都带 `eqp` 前缀，与现场已运行的 `_v2` 模型不重名；同包重新导入时，原有 43 个模型内容未变时预览应判为 SKIP（以导入预览结果为准），不改动现场正在运行的表。

| 层 | 模型 | 说明 |
|---|---|---|
| ODS | `ods_eqp_project_info` / `ods_eqp_node_plan_import` / `ods_eqp_payment_plan` | 对应"项目基本信息""项目节点计划-导入"（长表：任务 × 节点）"项目付款计划"；建表脚本 `ods_ddl/ods_eqp_create_tables.sql` 只建不删。旧宽表 `ods_eqp_node_plan`（客户填写用的"项目节点计划"）不再建模 |
| STG | `stg_eqp__*` | 类型转换；任务层级在 `stg_eqp__project_info` 一处还原（按"父设备编号"，最多 6 级，`task_path` 供子树判断）；日期支持 Excel 序列号，只填到月份的按月末；付款比例 30% / 0.3 统一为 30 |
| DWD | `dim_eqp_milestone`、`dim_eqp_milestone_status` | 7 个标准节点；7 种节点状态（含"不需要""数据异常"） |
| DWD | `biz_dwd_eqp_device` | 任务台账：层级、责任单位、后墙时间，金额为各任务自己的填报值 |
| DWD | `biz_dwd_eqp_milestone` | 每个任务固定 7 个节点；计划开始 / 计划完成 / 实际开始（推算）/ 实际完成与状态 |
| DWD | `biz_dwd_eqp_payment` | 付款计划/实付金额 = 所属任务合同金额 × 比例 |
| DWS | `biz_dws_eqp_task_rollup` | 金额从最小节点逐级累加到上级；节点计数按子树合并 |
| DWS | `biz_dws_eqp_device_monthly` 等 3 个 | 任务 × 月份节点格子（还原原表月度排布）、节点进度、付款月度 |
| ADS | `biz_ads_eqp_tracking_board`、`biz_ads_eqp_kpi` | 全层级跟踪台账（取逐级汇总值）、核心指标 |

口径要点：
- **金额逐级汇总**：五个金额各自计算，节点值 = 下级有值 → 下级之和，下级都没值 → 本节点填报值（1.1.1 + 1.1.2 → 1.1，1.1 + 1.2 → 1）。
  实现为"贡献节点（自己有值且下级都没值）在子树内求和"，不用递归。上级行自己填报的值与汇总不一致时以汇总为准，填报值与差额另列并告警。
- **未付款**：任务未填但有合同金额时按"合同金额 − 已付款金额"补算（客户样例中扣款不冲减未付款）。
- **节点**：没有计划完成时间 = 该任务不需要此节点（不参与链条、统计、甘特）；没有计划却有实际完成 = 数据异常。
  计划开始 = 上一个需要节点的计划完成，第一个需要节点 = 计划完成前 30 天；
  实际开始（推算）= 上一个需要节点的实际完成，第一个需要节点 = 计划开始；上一节点未完成而本节点已完成时取计划开始并标记顺序异常。
  状态以当天为基准：有实际按"实际 ≤ 计划"区分按期/逾期完成；未完成时计划已过为逾期未完成、30 天内到期为临期。
- **数据质量告警**（severity=warn，不阻断）：节点数据异常、重复导入、导入里的设备编号不存在、节点顺序异常、上级金额与汇总不一致、下级后墙晚于上级。
  节点名称不认识、任务编号重复、层级断链或超过 6 级为 error。

测试数据与生成脚本在 `worklog/v2.2.3/s10/202610/test/`。平台 SQL 守卫只允许白名单函数，本域 SQL 不使用 `string_agg`、递归 CTE 和 `interval`。

## 分层约定

```text
ODS → STG → DWD → DWS → ADS
```

- `dwd/*`、`dws/*`、`ads/*` 禁止直接 `source(...)`，必须经 `stg_pm__*` 进入
- STG 强制保留来源元数据：`source_row_id / source_table / source_system / source_file / source_sheet_name / source_batch_id / source_row_num / imported_at`
- ODS 物理表使用入湖统一技术字段 `_dts_source_system / _dts_import_time`；STG 负责映射为下游标准字段 `source_system / imported_at`
- 详细规则见 `model-governance.md`

## 部署流程

1. 在目标库执行 `ods_ddl/ods_create_tables_v2.sql`（如 ODS 已建则跳过）
2. 确认 `~/.dbt/profiles.yml` 中 `dts` profile 指向现场库
3. 在项目根目录执行：

```bash
dbt deps
dbt run --profile dts
dbt test --profile dts
```

## MySQL 客户源系统模拟

`ods_ddl/mysql/` 中的 10 张测试源表都包含两个客户应用业务字段：

- `classification varchar(32) not null`：仅允许
  `PUBLIC / INTERNAL / SECRET / CONFIDENTIAL`
- `owner_dept varchar(64) not null`：所属部门编码，格式
  `^[A-Za-z0-9._-]{1,64}$`

它们与 DTS 入湖时追加的 `_dts_*` 技术字段不同，JDBC 直连和
`tests/dbapi` API 都应原样采集。

全新建库按以下顺序执行：

1. `mysql/01_create_ods_source_tables.sql`
2. `mysql/02_seed_golden.sql`
3. `mysql/03_verify_golden.sql`

已有测试库升级按以下顺序执行：

1. 备份 `dts_pjm_test`
2. `mysql/04_add_source_security_columns.sql`
3. `mysql/05_backfill_source_security_values.sql`
4. `mysql/06_enforce_source_security_columns.sql`
5. `mysql/03_verify_golden.sql`

该升级是前向迁移；删除这两列会丢失安全归属数据，不提供自动
`DROP COLUMN` 回滚。需要回退时恢复升级前备份。

## 当前纳入语义链路的 ODS 表

- `ods_eqp_project_info` / `ods_eqp_node_plan_import` / `ods_eqp_payment_plan`（设备采购域）
- `ods_project_subject_domain_v2`
- `ods_quality_issue_v2`
- `ods_tech_state_v2`
- `ods_risk_info_v2`
- `ods_budget_v2`
- `ods_progress_measure_v2`
- `ods_quality_measure_v2`
- `ods_tech_state_measure_v2`
- `ods_risk_measure_v2`
- `ods_material_info_v2`

对应 STG 表：

- `stg_pm__project_subject_domain_v2`
- `stg_pm__quality_issue_v2`
- `stg_pm__tech_state_v2`
- `stg_pm__risk_info_v2`
- `stg_pm__budget_v2`
- `stg_pm__progress_measure_v2`
- `stg_pm__quality_measure_v2`
- `stg_pm__tech_state_measure_v2`
- `stg_pm__risk_measure_v2`
- `stg_pm__material_info_v2`
