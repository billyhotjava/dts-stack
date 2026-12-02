# ERP 项目预算与采购执行指标手册（对照 v0.3 全部 52 项）

本手册映射《ERP项目预算执行指标设计-讨论稿-v0.3.docx》全部 52 项指标到当前三表模型（`ods_api_erp_budget_exec`、`ods_api_erp_project`、`ods_api_erp_pbs`），按真实可用字段分为三类状态：
- **IMPLEMENTED**：三张表字段已齐，模型与大屏已实现（生产正式对账仍须用友补齐源端行主键与有效审批状态）。
- **PENDING_CALIBER**：已有部分字段，但口径或源数据存在硬缺口（已在模型中保留 `*_ref` 或监控规则，不作正式预警/排名）。
- **BLOCKED_MISSING_FIELDS**：三张表完全缺失核心业务字段，待用友扩充接口后再启用。

## 1. 已实现指标（19 项）

| 编号 | 指标名称 | 模型来源表 | 核心字段 / 计算表达式 | 展示位置 |
|---|---|---|---|---|
| L1-02 | 请购金额 | `biz_ads_erp_procurement_kpi` / `biz_dwd_erp_pray_line` | `SUM(pray_mny_wan)` | 主大屏 `ep-kpi-pray` |
| L1-04 | 订单金额 | `biz_ads_erp_procurement_kpi` / `biz_dwd_erp_po_line` | `SUM(po_mny_wan)`（仅订单路径） | 主大屏 `ep-kpi-po` |
| L1-06 | 入库金额 | `biz_ads_erp_procurement_kpi` / `biz_dwd_erp_in_line` | `SUM(in_mny_wan)` | 主大屏 `ep-kpi-in` |
| L1-07 | 领用金额 | `biz_ads_erp_procurement_kpi` / `biz_dwd_erp_out_line` | `SUM(out_mny_wan)` | 主大屏 `ep-kpi-out` |
| L1-08 | 各环节单据数 | `biz_dwd_erp_{pray,po,in,out}_line` | 各环节 `COUNT(DISTINCT *_code)`（合同因 `ct_code` 全空暂不展示） | 主大屏 `ep-cnt-*` |
| L1-09 | 物料种类数 | `biz_dwd_erp_pray_line` | `COUNT(DISTINCT material_code)` | 主大屏 `ep-cnt-mat` |
| L1-10 | 供应商数 | `biz_dwd_erp_po_line` | `COUNT(DISTINCT supplier_name)`（缺编码，按名称暂估） | 专题屏 `et-chart-sup` |
| L1-12 | PBS 节点数 | `dim_erp_pbs_tree` | 总节点 `COUNT(DISTINCT pbs_code)` / 末级 `WHERE is_leaf` | 主大屏 `ep-cnt-pbs`、专题屏 `et-kpi-pbs-leaf` |
| L2-10 | 订单入库率 | `biz_ads_erp_procurement_kpi`、`biz_dws_erp_material_progress` | 金额：`SUM(linked_in_mny)/SUM(po_mny)*100`；数量：同物料同单位 | 主大屏 `ep-gauge-receipt-rate`、专题屏 `et-table-material` |
| L2-11 | 下单完成率 | `biz_dws_erp_material_progress` | 同物料同单位 `SUM(po_qty)/SUM(pray_qty)*100` | 专题屏 `et-table-material` |
| L2-15 | 采购价差 | `biz_dwd_erp_po_line` | `price_diff_rate = (po_price - pray_price)/pray_price*100` | 专题屏 `et-chart-price` |
| L2-16 | 入库价差 | `biz_dwd_erp_in_line` | `in_price_diff_rate = (in_price - po_price)/po_price*100` | DWD 明细就绪 |
| L2-19 | 经费类型结构 | `biz_dwd_erp_po_line` + `dim_erp_expense_type` | 按 `expense_type_label` 分组汇总订单金额（空值收敛至 `EXP-UNKNOWN`） | 主大屏 `ep-pie-expense` |
| L2-21 | 供应商集中度 | `biz_dwd_erp_po_line` | Top 5 供应商 `po_mny ÷ 总 po_mny × 100` | 专题屏 `et-kpi-sup-top5` |
| L3-08 | 月度入库趋势 | `biz_dws_erp_monthly_trend` | 按 `event_month` 汇总 `in_mny_wan` / `in_bill_cnt` | 主大屏 `ep-chart-trend` |
| L3-09 | 月度领用趋势 | `biz_dws_erp_monthly_trend` | 按 `event_month` 汇总 `out_mny_wan` / `out_bill_cnt` | 主大屏 `ep-chart-trend` |
| L4-01 | 采购链路金额对比 | `biz_ads_erp_procurement_kpi` | 并列展示请购/订单/入库/领用金额（非严格递减漏斗） | 主大屏 `ep-chart-proj` |
| L4-03 | PBS 末级采购覆盖率 | `biz_dws_erp_pbs_rollup` | `SUM(covered_leaf_cnt)/SUM(leaf_node_cnt)*100`（顶层） | 专题屏 `et-kpi-pbs-cov` |
| L4-05 | 项目树/PBS 逐级汇总 | `biz_dws_erp_project_rollup`、`biz_dws_erp_pbs_rollup` | `tree_path` 前缀上卷子树金额与覆盖率 | 专题屏 `et-table-project-rollup` |

## 2. 口径待确认 / 仅留参考字段（15 项）

- **预算类（8 项）**：`L1-01`、`L2-01`~`L2-07` —— 已有 `biz_dwd_erp_budget.budget_mny` 与 `budget_po_exec_rate_ref`，但未请购项目无预算额，且父子层级累加口径及预算占用环节待确认。
- **合同类（2 项）**：`L1-03`、`L2-09` —— 样件 `ct_code` 全空且 `ct_mny` 疑似单头总额（监控项 `DQ-02`）。
- **库存与领用类（4 项）**：`L2-13`、`L2-14`、`L4-06`、`L4-07` —— 缺期初库存及其他变动，仅提供 `net_in_out_mny_ref` 与 `in_to_out_days_ref`。
- **综合评价（1 项）**：`L4-08` —— 依赖预算执行率、超预算与逾期规则确认。

## 3. 源端缺字段暂不可算（18 项）

- **计划/及时性/逾期（9 项）**：`L2-12`、`L3-01`、`L3-02`、`L3-03`~`L3-07`、`L3-10` —— 缺 4 类计划日期（含计划入库日期）及计划采购数量。
- **付款申请（2 项）**：`L1-05`、`L2-08` —— 缺付款申请金额。
- **分类枚举（3 项）**：`L2-18`、`L2-20`、`L2-22` —— 缺采购方式、采购类型、合同状态。
- **PBS 数量（3 项）**：`L1-11`、`L2-17`、`L4-04` —— `queryPBS` 仅 4 个树字段，不含 `neednum/sparenum/lossnum/purchasenum`。
- **环节卡点（1 项）**：`L4-02` —— 缺单据关闭/取消状态与未请购计划底表。
