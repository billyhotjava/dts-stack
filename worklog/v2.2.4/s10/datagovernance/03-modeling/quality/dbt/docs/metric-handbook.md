# 质量管理指标手册

本工程包含不合格品管控和质量目标考核两个主题。

## 不合格品管控

《质量不合格品管控看板》使用以下指标。`resp_unit` 代表责任单位（当前为部门/科室名称），`dept_contact` 代表科室联系人。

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
| `Q_NCR_DIST_BY_INSPECTION_TYPE` | 不合格品按检验类别分布 | 条 | `biz_dws_quality_ncr_by_unit_inspection` / `biz_ads_quality_ncr_board` | 按 `inspection_type_code`（过程检验/入所检验/最终检验）统计总记录数与未闭环数 |

- 每次上传跨部门完整台账。原始层保留历史，明细和指标以最新非空批次为准。
- 原表没有审理单编号。`ncr_key` 标识当前快照的明细，原样重传可复现。内容改动后键可能变化。完全相同的多行仍分别保留。
- 26 个接入业务字段均按 `text` 保存。金额默认以万元录入，支持显式货币单位换算。加工和汇总保留有效金额的精度，展示时保留 3 位小数。没有有效金额时显示空值，实际录入的零显示为零。负数、格式无效和超范围的数值标为异常。

## 维度编码标准

- **检验类别（`dim_quality_inspection_type`）**：`IT-PROCESS`（过程检验）、`IT-INCOMING`（入所检验）、`IT-FINAL`（最终检验）。
- **产品特性分类（`dim_quality_characteristic_class`）**：`CC-GENERAL`（一般件）、`CC-IMPORTANT`（重要件）、`CC-UNKNOWN`（未识别）。
- **闭环状态（`dim_quality_closure_status`）**：`CS-CLOSED`（已闭环）、`CS-OPEN`（未闭环）、`CS-UNKNOWN`（未识别）。

## 质量目标考核

导入《质量目标》工作表时保留 A:J 原始十列，在 K 列逐行填写同一业务年度的四位数字。每批追加该年度全部部门的最新台账。ODS 保留历次原始数据，STG 按年度选取最近非空批次。相同目标下不同责任部门和主要内容均保留为责任项。

《产品一次交验合格率≥98%》的指标是产品一次交验合格率，要求是大于等于 98%。《出厂检验漏检率为0》表示等于零，单位留待确认。仅写“100%”时保留百分值并提示核实比较符。《安全生产零事故》保留定性要求“零事故”。《质量管理体系年度审核》仅登记审核事项，具体标准待补。考核结果取自责任项填报状态。核定同一业务指标跨年度改名、同一标准存在异写时，需维护业务编号对照。

| Sheet2 序号 | 指标编码 | 统计说明 |
|---|---|---|
| 1 | `Q_GOAL_INST_COUNT` | 所级台账按年度、层级、目标原文去重。 |
| 2 | `Q_GOAL_DEPT_COUNT` | 同口径统计部门级；同一目标多个部门执行时，全域只计一次。 |
| 3、4 | `Q_GOAL_INST_CHECK_RATE`、`Q_GOAL_DEPT_CHECK_RATE` | 所级和部门级分别计算 (已完成项次 + 未完成项次) / 有效考核项次 × 100%。 |
| 5、6 | `Q_GOAL_INST_COMPLETION_RATE`、`Q_GOAL_DEPT_COMPLETION_RATE` | 分层级计算已完成项次 / 有效考核项次 × 100%。第 6 项按照 Sheet2 公式命名为部门级目标完成率。 |
| 7 | `Q_GOAL_DEPT_PROGRESS` | 部门内对目标去重，分别展示目标数、已完成项次、有效项次与目标完成率。 |
| 8 | `Q_GOAL_DEPT_RANK` | 仅部门级按未舍入目标完成率降序密排，同率同名次，分母为零时不参与排名。 |
| 9 | `Q_GOAL_OVERDUE` | 在同一当期快照中，核定截止日早于观察日且尚未检查（未检查或待检查）的项次。未提供覆盖该任务的截止日、观察日或统计期间时，显示待核定。 |
| 10 | `Q_GOAL_FAILED` | 单独统计 Q1 至 Q4 各季度、季度合计和全年栏内明确填报“未完成”的项次，明细可查责任部门、主要内容和源行。 |

有效考核项次包括已完成、未完成、未检查、待检查四种状态。分母为零时比率为空。季度合计仅包含 Q1 至 Q4，全年仅采用 FY 栏。每条责任项五个状态格均留在明细表，含不适用和待核。样例半年按 Q2/Q4 应填；非应填格的 NAN 归不适用，应填格的 NAN、空值或异常文本归待核。此频次规则仅供核对，不产生逾期截止日期。截止日当天仍处于期限内。历史时点查询须采用该时点对应的完整快照。

[导入样表](../../../../02-ingestion/quality/ods_quality_goal.xlsx) · [文件映射](../../../../02-ingestion/quality/goal-excel-mapping.json) · [目标标准](../models/dim/dim_quality_goal_standard.sql) · [逾期计算示例](../analyses/quality_goal_overdue.sql)
