# S9：可视化交互扩展与 Word 报表

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S9`）
- **编码波次**：**Wave 1（T01 Word 导出快赢）+ Wave 3（T02–T03 大屏 6 类交互）**
- **状态**：DRAFT
- **涉及协议条款**：`2.3.2.8-3`（PDF p.9，GAP-20）、`2.3.2.8-6`（PDF p.9，GAP-21）

## 场景与现状消化

- **已有基础**：
  - `dts-analytics/pom.xml` 已内置 `poi-ooxml:5.3.0`，具备直接生成 `.docx` 的依赖条件；
  - 大屏设计器与运行态（`src/analytics/pages/screens/`）已具备拖拽布局、模板、配色、7 种动作（`set-variable`、`drill-down/up/view`、`jump-url`、`open-panel`、`emit-intent`）与 `ScreenRuntimeContext`。
- **协议 2 项真实功能缺口**：
  1. 报表不支持 **Word (`.docx`)** 格式输出（`PG-057`）；
  2. 大屏交互缺少 **高亮事件、选中事件、组件显示/隐藏、页面切换、触发器、转换器、定时器** 配置与运行态执行（`PG-050～055`）。

## 本期编码 Task

| Task | 原事项 / Jira | 波次 | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-报表工厂与分析支持Word导出.md) | `PG-057` / [S10DC-303](https://jira.yuzhicloud.com/browse/S10DC-303) | Wave 1 | `2.3.2.8-6` (p.9) | 基于内置 `poi-ooxml` 补齐报告工厂与自助分析 Word（`.docx`）导出 | DRAFT |
| [T02](T02-大屏高亮选中事件与显隐切页动作.md) | `PG-053` / [S10DC-299](https://jira.yuzhicloud.com/browse/S10DC-299)；`PG-054` / [S10DC-300](https://jira.yuzhicloud.com/browse/S10DC-300)；`PG-055` / [S10DC-301](https://jira.yuzhicloud.com/browse/S10DC-301) | Wave 3 | `2.3.2.8-3` (p.9) | 补齐大屏高亮/选中事件、组件显示/隐藏动作与页面切换动作 | DRAFT |
| [T03](T03-大屏触发器转换器与定时器逻辑配置.md) | `PG-050` / [S10DC-296](https://jira.yuzhicloud.com/browse/S10DC-296)；`PG-051` / [S10DC-297](https://jira.yuzhicloud.com/browse/S10DC-297)；`PG-052` / [S10DC-298](https://jira.yuzhicloud.com/browse/S10DC-298) | Wave 3 | `2.3.2.8-3` (p.9) | 补齐大屏事件触发器、受控数据转换器（禁用 `eval`）与交互定时器 | DRAFT |

## 保留追溯项

- 已具备待验收：`PG-056` (`S10DC-302` 多终端自适应)、`PG-058` (`S10DC-304` 自建报表 Excel/PDF)、`PG-129` (`S10DC-375` 指标管理)、`PG-130` (`S10DC-376` 图表与主题)、`PG-131` (`S10DC-377` 模板复制)。
- 实施与采购域补齐：`PG-100～103`、`PG-105`（归 `S12/T01`）。
