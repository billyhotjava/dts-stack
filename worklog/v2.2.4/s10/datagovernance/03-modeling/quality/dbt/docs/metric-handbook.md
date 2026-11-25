# 质量域（不合格品管控）指标手册

本手册定义 `quality_ncr_analytics` 模型包的全部稳定指标口径，服务于《质量不合格品管控看板》（`s10-quality-ncr-board.json`）。说明：`resp_unit` 代表责任单位（当前为部门/科室名称），`dept_contact` 代表科室联系人。

| 指标编码 | 指标名称 | 单位 | 来源模型 | 计算口径 |
|---|---|---|---|---|
| `Q_NCR_TOTAL_RECORDS` | 不合格品记录总记录数 | 条 | `biz_ads_quality_ncr_board` | `COUNT(*)` |
| `Q_NCR_OPEN_RECORDS` | 未闭环不合格品记录总数 | 条 | `biz_ads_quality_ncr_board` | `COUNT(*) FILTER (WHERE is_open)`（`closure_status_code <> 'CS-CLOSED'`） |
| `Q_NCR_CLOSED_RECORDS` | 已闭环不合格品记录总数 | 条 | `biz_ads_quality_ncr_board` | `COUNT(*) FILTER (WHERE is_closed)`（`closure_status_code = 'CS-CLOSED'`） |
| `Q_NCR_CLOSURE_RATE` | 不合格品闭环率 | % | `biz_ads_quality_ncr_board` | `ROUND(100.0 * COUNT(*) FILTER (WHERE is_closed) / NULLIF(COUNT(*), 0), 1)` |
| `Q_NCR_ECONOMIC_LOSS_TOTAL` | 不合格品经济损失总额 | 万元 | `biz_ads_quality_ncr_board` | `ROUND(SUM(economic_loss_wan), 3)` |
| `Q_NCR_ECONOMIC_LOSS_BY_PROJECT` | 不合格品经济损失按项目统计 | 万元 | `biz_dws_quality_ncr_by_project` / `biz_ads_quality_ncr_board` | 按 `project_code` 汇总有效金额，展示时保留 3 位小数 |
| `Q_NCR_ECONOMIC_LOSS_BY_UNIT` | 不合格品经济损失按责任单位（部门）统计 | 万元 | `biz_dws_quality_ncr_by_unit` / `biz_ads_quality_ncr_board` | 按 `resp_unit` 汇总有效金额，展示时保留 3 位小数 |
| `Q_NCR_DIST_BY_UNIT` | 不合格品按部门/科室分布 | 条 | `biz_dws_quality_ncr_by_unit` / `biz_ads_quality_ncr_board` | 按 `resp_unit` 分组统计总记录数与未闭环数 |
| `Q_NCR_DIST_BY_PROJECT` | 不合格品按项目分布 | 条 | `biz_dws_quality_ncr_by_project` / `biz_ads_quality_ncr_board` | 按 `project_code` 分组统计总记录数与未闭环数 |
| `Q_NCR_DIST_BY_INSPECTION_TYPE` | 不合格品按检验类别分布 | 条 | `biz_dws_quality_ncr_by_unit_inspection` / `biz_ads_quality_ncr_board` | 按 `inspection_type_code`（过程检验/入所检验/最终检验/未识别）统计总记录数与未闭环数 |

- 每次上传跨部门完整台账。原始层保留历史，明细和指标以最新非空批次为准。
- 原表没有审理单编号。`ncr_key` 标识当前快照的明细，原样重传可复现。内容改动后键可能变化。完全相同的多行仍分别保留。
- 26 个接入业务字段均按 `text` 保存。金额默认以万元录入，支持显式货币单位换算。加工和汇总保留有效金额的精度，展示时保留 3 位小数。没有有效金额时显示空值，实际录入的零显示为零。负数、格式无效和超范围的数值标为异常。

## 维度编码标准

- **检验类别（`dim_quality_inspection_type`）**：`IT-PROCESS`（过程检验）、`IT-INCOMING`（入所检验）、`IT-FINAL`（最终检验）、`IT-UNKNOWN`（未识别）。
- **产品特性分类（`dim_quality_characteristic_class`）**：`CC-GENERAL`（一般件）、`CC-IMPORTANT`（重要件）、`CC-UNKNOWN`（未识别）。
- **闭环状态（`dim_quality_closure_status`）**：`CS-CLOSED`（已闭环）、`CS-OPEN`（未闭环）、`CS-UNKNOWN`（未识别）。
