# 用友 ERP 项目预算与采购执行数仓模型及大屏设计

## 1. 概述与数据源边界

本目录为用友 YonBIP/NCC ERP 对接 DTS 的完整数仓模型（`dbt` 工程）与展示大屏资产，基于用友提供的三类只读 OPM 接口及其真实样件构建：

| ODS 原始表 | 对应 ERP 接口 | 样件文件 | 落库形态 | 说明 |
|---|---|---|---|---|
| `ods_api_erp_budget_exec` | `/nccloud/api/pim/bi/queryData` | `../../demo/src/example.json`（115 行，39 字段） | `_dts_raw_record JSONB`（`replace_snapshot`） | 预算/请购/合同/订单/入库/出库宽表（请购驱动） |
| `ods_api_erp_project` | `/nccloud/api/pim/bi/queryProject` | `../../demo/src/example-project.json`（总 609 行，样件 5 行） | `_dts_raw_record JSONB`（`replace_snapshot`） | 项目预算树（`code/name/fcode/fname/busicode/businame`） |
| `ods_api_erp_pbs` | `/nccloud/api/pim/bi/queryPBS` | `../../demo/src/example-pbs.json`（总 137 行，样件 5 行） | `_dts_raw_record JSONB`（`replace_snapshot`） | PBS 树（`code/name/fcode/fname`） |

**三表关联关系**：
- `queryData.budget_code = queryProject.code`（`budget_name = name`）→ 关联**项目预算树维度**（`dim_erp_project_tree`）
- `queryData.budget_code = queryPBS.code`（`budget_name = name`）→ 关联**PBS 树维度**（`dim_erp_pbs_tree`）
- 两棵树分别建维度与逐级上卷汇总表，并通过 `dim_erp_tree_scope`（`TS-PROJECT`/`TS-PBS`/`TS-BOTH`/`TS-UNMAPPED`）显式隔离，严禁将两棵树直接 `UNION` 求和导致重复累计。

---

## 2. 目录结构

```text
model/
├── README.md                                  # 本设计文档
├── build_erp_model_zip.py                     # 可复现离线打包与 DTS 平台离线校验脚本
├── erp-procurement-dbt-model-20261202-r1-integrated.zip        # 已通过离线校验的 DTS 集成模型包
├── erp-procurement-dbt-model-20261202-r1-integrated.zip.sha256 # 模型包 SHA256 校验文件
├── erp-procurement-platform-offline-check-20261202-r1.json     # ModelPackageOfflineCheck 校验报告（0 error / 0 warning）
├── dbt/                                       # 标准 DTS dbt 模型工程（22 个模型 + 77 项测试）
│   ├── dbt_project.yml                        # profile: dts, name: erp_procurement_analytics
│   ├── package-contract.yml                   # 离线包契约
│   ├── ods-tables.json                        # 3 张 API JSONB ODS 表物理契约
│   ├── macros/                                # 平台标准宏（dts_schema_only/nullif_placeholder/parse_numeric_safe）
│   ├── models/
│   │   ├── ods/                               # 3 张 API JSONB 原始层声明
│   │   ├── stg/                               # 3 张 STG 视图（JSONB 拆解、类型转换、异常标记）
│   │   ├── dwd/                               # 4 张维度表（含 ASCII standard_code 与递归树）+ 5 张去重事实表
│   │   ├── dws/                               # 5 张汇总表（节点汇总、项目/PBS 树上卷、月度趋势、物料进度）
│   │   └── ads/                               # 2 张大屏宽表与源数据质量监控表
│   ├── tests/                                 # 4 个防扇出/无环/幽灵单价过滤测试
│   └── docs/                                  # 52 项指标手册与机器可读注册表
├── fixtures/
│   └── load_erp_sample_ods.py                 # 将 demo/src/example*.json 加载进 3 张 ODS 表的测试脚本
└── screen/                                    # 展示大屏资产
    ├── README.md                              # 大屏布局、SQL 与变量绑定说明
    ├── s10-erp-procurement-execution.json     # 主大屏：ERP 项目采购执行看板（1920×1080 glacier）
    ├── s10-erp-procurement-tree-detail.json   # 专题大屏：项目树/PBS 上卷、价差与质量监控
    ├── reference/
    │   └── s10-fin-budget-execution.json      # 原财务预算执行大屏参考基线（只读副本）
    └── static-demo/                           # 从 erp/demo/ 迁移过来的原静态交互演示大屏
```

---

## 3. 核心建模策略

### 3.1 “一宽拆多事实”消除扇出放大
`queryData` 将请购 → 合同 → 订单 → 入库 → 出库拼成宽行。在 `example.json` 上实测，直接对宽表求和会导致 `budget_mny` 虚增 **18.7%**、`in_mny` 虚增 **56.4%**（如入库单 `CR2026102600000105` 因对应 3 张出库单放大 3 倍）。

本模型在 DWD 层严格拆分为 5 张独立事实表，所有 DWS/ADS/大屏汇总均基于 DWD 预聚合，绝不直接对 `stg_erp__budget_exec` 求和：

| 层级 | 模型名 | 粒度 | 关键治理逻辑 |
|---|---|---|---|
| **DIM** | `dim_erp_expense_type` | 源值别名 → ASCII 码 | `EXP-TOPIC` / `EXP-PROJECT` / `EXP-UNKNOWN`（遵循 `dim-code-design`） |
| **DIM** | `dim_erp_tree_scope` | 树域码 → ASCII 码 | `TS-PROJECT` / `TS-PBS` / `TS-BOTH` / `TS-UNMAPPED` |
| **DIM** | `dim_erp_project_tree` | `project_code` | `WITH RECURSIVE` 展开层级、`tree_path`、`is_leaf`、`busi_code/busi_name` |
| **DIM** | `dim_erp_pbs_tree` | `pbs_code` | `WITH RECURSIVE` 展开层级、`tree_path`、`is_leaf`（支撑 L1-12/L4-03/L4-05） |
| **DWD** | `biz_dwd_erp_budget` | `pk_org × budget_code` | 去重预算额、标注树域归属与名称/金额冲突 |
| **DWD** | `biz_dwd_erp_pray_line` | 请购明细行 | 过渡组合键去重（保留同单同物料不同数量多行），待补 `pk_praybill_b` 后原地切换 |
| **DWD** | `biz_dwd_erp_po_line` | 采购订单行 | 消除出入库扇出；计算行级采购价差（L2-15）；保留合同参考标记 |
| **DWD** | `biz_dwd_erp_in_line` | 采购入库批次行 | 消除多次出库扇出；区分 `is_order_linked`；计算批次入库价差（L2-16） |
| **DWD** | `biz_dwd_erp_out_line` | 材料出库明细行 | 强制 `out_code IS NOT NULL` 屏蔽幽灵 `out_price`；标记 `is_cross_project_out` |
| **DWS** | `biz_dws_erp_node_exec` | `pk_org × budget_code` | 各 DWD 独立预聚合后对齐，输出各环节金额/单据数/订单入库率 |
| **DWS** | `biz_dws_erp_project_rollup` | `project_code` | `tree_path` 前缀上卷子树发生额与末级覆盖率；预算额采用无重复贡献值算法 |
| **DWS** | `biz_dws_erp_pbs_rollup` | `pbs_code` | `tree_path` 前缀上卷 PBS 子树金额（L4-05）与末级覆盖率（L4-03） |
| **DWS** | `biz_dws_erp_monthly_trend` | `月份×组织×节点×经费类型` | 月度入库与领用金额/单据数趋势（L3-08、L3-09） |
| **DWS** | `biz_dws_erp_material_progress` | `组织×节点×物料×单位` | 严格同物料同计量单位计算下单完成率（L2-11）与数量入库率（L2-10） |
| **ADS** | `biz_ads_erp_procurement_kpi` | `pk_org × budget_code` | 主大屏 KPI 卡、Top10 对比图与节点明细表宽口径服务层 |
| **ADS** | `biz_ads_erp_data_quality` | 规则编码（DQ-01..08） | 量化监控幽灵单价、合同号缺失、跨项目领料、树域未匹配、请购超预算等源端问题 |

### 3.2 金额单位约定
- **STG / DWD 层**：保留用友接口原始单位 **元**（`numeric(20, 4)`），同时提供 `*_wan`（万元，保留 4 位小数）便于展示，保障对账零舍入误差。
- **展示大屏**：金额卡片与趋势图统一以 **万元** 展示（零分母返回 `NULL` / 显示 `—`，不伪造 `0%`）。

---

## 4. 指标落地边界与待用友补齐项

对照《ERP项目预算执行指标设计-讨论稿-v0.3.docx》全部 52 项指标（明细见 [dbt/docs/metric-handbook.md](dbt/docs/metric-handbook.md)）：
- **当前模型已落地（19 项）**：`L1-02/04/06/07/08(不含合同)/09/10/12`、`L2-10/11/15/16/19/21`、`L3-08/09`、`L4-01/03/05`。
- **口径待确认/已留参考字段（15 项）**：预算类 `L1-01/L2-01..07`（缺未请购项目预算额、父子预算累加口径与审批状态）、合同类 `L1-03/L2-09`（`ct_code` 全空且 `ct_mny` 疑似单头总额）、库存/库龄 `L2-13/14/L4-06/07`、综合评价 `L4-08`。
- **源端缺字段暂不可算（18 项）**：`L3-01/02`（缺 `计划入库日期`，较 v0.3 需从首期看板撤下待补）、`L3-03..07/10`、`L2-12`、`L1-05/L2-08`、`L2-18/20/22`、`L1-11/L2-17/L4-04`、`L4-02`。

**升级到正式对账版的最小 5 项用友补齐清单**：
1. 明确 `queryProject.code` 与 `queryPBS.code` 是否全局唯一、是否互斥。
2. `queryData` 补各环节稳定行主键（`pk_praybill_b`/`pk_order_b`/`pk_in_b`/`pk_out_b`）、单据有效状态/冲销标记，并修正 `ct_code` 全空与未出库 `out_price` 幽灵值。
3. 在 `queryProject`（或独立预算接口）补充全量项目 `budget_mny`，补全未发起请购项目的预算总额。
4. 如需上线 `L3-01 入库及时率` 与 `L3-02 入库延期天数`，在 `queryData` 补齐 `plan_in_date`。
5. 甲方确认跨项目领料（`out_project_code ≠ budget_code`）的领用归属口径。

---

## 5. 离线模型包构建与校验

可通过可复现打包脚本重新生成并校验 DTS 平台可导入的离线模型 ZIP 包：

```bash
python3 worklog/v2.2.4/s10/req/erp/model/build_erp_model_zip.py
```

脚本按 s10 正式模型包口径依次执行：
1. 使用 `_tools/pjm/render_staging.py` 预展开非 ODS 模型 SQL 宏（仅保留 `config(...)`/`ref(...)`）并写入 `source-provenance.json`。
2. 调用 DTS 平台 `ModelingSqlReadSetGuard`（`CheckModelSql`）核验全部 22 个模型 SQL。
3. 拉起隔离 `postgres:17.6` + `dts-dbt:1.10.0` 执行两轮 `load_erp_sample_ods.py` + `dbt build`（99/99）验证重跑幂等，并执行 `dbt docs generate` 生成 `target/manifest.json` 与 `target/catalog.json`。
4. 同步更新包内 `package-contract.yml`（`deliveryMode: SOURCE_AND_OFFLINE_ARTIFACTS`、`inventory` 计数），按白名单打包 ZIP（排除 `profiles.yml`、`logs/`、`run_results.json`、`partial_parse.msgpack`、`target/index.html` 等禁止条目）。
5. 调用 `com.yuzhi.dts.platform.service.modeling.imports.check.ModelPackageOfflineCheck --format json` 强校验（要求 `errors = 0, warnings = 0`）并输出 `.sha256` 与校验报告。

当前产物校验摘要：
- 压缩包：`erp-procurement-dbt-model-20261202-r1-integrated.zip`（171,405 bytes，44 个文件）
- 源码提交：`7ecc42ef8413d4074d786a92ec8cbde3f772d189`
- SHA256：`9d5c5d4a1365d5a465f5603dde354a174eece227e8c3f64dca3bf52276d6c018`
- 平台离线校验：`models = 19`、`technicalNodes = 95`、`errors = 0`、`warnings = 0`（仅 1 条预期 `INFO: DBT_RUNTIME_NOT_CERTIFIED`）
