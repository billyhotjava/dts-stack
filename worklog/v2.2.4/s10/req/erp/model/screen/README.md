# ERP 项目采购执行展示大屏资产说明

本目录集中管理用友 ERP 对接场景的全部展示大屏资产：

| 文件 / 目录 | 类型 | 说明 |
|---|---|---|
| `s10-erp-procurement-execution.json` | **DTS 平台主大屏** | 1920×1080 `glacier` 浅蓝主题，直接查询 `public.biz_ads_erp_procurement_kpi`、`biz_dwd_erp_*`、`biz_dws_erp_monthly_trend`、`dim_erp_pbs_tree`；覆盖 4 项核心金额、6 项单据/物料/PBS 计数、Top10 节点对比、月度趋势、订单入库率、经费类型结构与节点明细 |
| `s10-erp-procurement-tree-detail.json` | **DTS 平台专题下钻屏** | 1920×1080 `glacier` 浅蓝主题，覆盖项目树/PBS 逐级汇总（L4-05）、PBS 末级覆盖率（L4-03）、行级采购价差（L2-15）、供应商集中度（L2-21）、同物料同单位数量进度（L2-10/L2-11）与源数据质量核查（DQ-01..DQ-08） |
| `reference/s10-fin-budget-execution.json` | **参考基线（副本）** | 拷贝自财务域 `05-applications/finance/current/s10-fin-budget-execution.json`（原文件保留不动），作为视觉与组件规范参照 |
| `static-demo/` | **静态 HTML 原型** | 从 `erp/demo/` 转移而来的离线方案讨论 Demo（`index.html` + `assets/`），仅用于静态口径讨论，不代表真实 API 数据 |

## 全局变量与筛选绑定

1. **主大屏（`s10-erp-procurement-execution.json`）**
   - `filterBusi`：项目业务分类名称（如 `2025H`、`基2025`、`未分类`）
   - `filterBudget`：预算/PBS 节点编码（`budget_code`）
   - `filterExpense`：经费类型稳定 ASCII 码（`EXP-TOPIC` / `EXP-PROJECT` / `EXP-UNKNOWN`）
2. **专题屏（`s10-erp-procurement-tree-detail.json`）**
   - `filterBusi`：项目业务分类名称
   - `filterMaterial`：物料编码（`material_code`）

> 导入 DTS 平台后，请将大屏 JSON 中的 `{{DATABASE_ID}}` 替换为目标数仓数据源 ID。
