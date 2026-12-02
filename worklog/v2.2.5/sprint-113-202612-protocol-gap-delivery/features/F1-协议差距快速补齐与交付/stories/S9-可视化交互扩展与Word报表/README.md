# S9：可视化交互扩展与 Word 报表

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S9`）
- **编码波次**：**Wave 1（T01 Word 导出快赢）+ Wave 3（T02–T03 大屏 6 类交互）+ Wave R2-1（T01 二轮复开、T04 离线地图）+ Wave R2-2（T05 多页模板与素材库）**
- **状态**：`IN_PROGRESS（P1 二轮复核复开 T01 · GAP-21，新增 T04 · GAP-42 与 T05 · GAP-43；T02–T03 已转待正式验收 · GAP-20）`
- **涉及协议条款**：`2.3.2.8-2`（PDF p.9，GAP-42）、`2.3.2.8-3`（PDF p.9，GAP-20）、`2.3.2.8-4`（PDF p.9，GAP-43）、`2.3.2.8-6`（PDF p.9，GAP-21）；另含 P2 口径确认项 `2.3.2.8-1`（GAP-41）、`2.3.2.8-5`（GAP-44）

## 场景与现状消化

- **已有基础**：
  - `dts-analytics/pom.xml` 已内置 `poi-ooxml:5.3.0`，具备直接生成 `.docx` 的依赖条件；
  - 大屏设计器与运行态（`src/analytics/pages/screens/`）已具备拖拽布局、模板、配色、7 种动作（`set-variable`、`drill-down/up/view`、`jump-url`、`open-panel`、`emit-intent`）与 `ScreenRuntimeContext`。
- **协议 2 项真实功能缺口**：
  1. 报表不支持 **Word (`.docx`)** 格式输出（`PG-057`）；
  2. 大屏交互缺少 **高亮事件、选中事件、组件显示/隐藏、页面切换、触发器、转换器、定时器** 配置与运行态执行（`PG-050～055`）。

## 本期编码 Task（5 个）

| Task | 原事项 / Jira | 波次 | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-报表工厂与分析支持Word导出.md) | `PG-057` / [S10DC-303](https://jira.yuzhicloud.com/browse/S10DC-303)；`PG-058` / [S10DC-304](https://jira.yuzhicloud.com/browse/S10DC-304) | Wave 1 + Wave R2-1 | `2.3.2.8-6` (p.9) | 基于内置 `poi-ooxml` 补齐 Word（`.docx`）导出；二轮复开补齐自建报表/分析/报告工厂 PDF 导出与大屏服务端 PDF 真实元素渲染 | `IN_PROGRESS（P1 二轮复核复开 · GAP-21）` |
| [T02](T02-大屏高亮选中事件与显隐切页动作.md) | `PG-053` / [S10DC-299](https://jira.yuzhicloud.com/browse/S10DC-299)；`PG-054` / [S10DC-300](https://jira.yuzhicloud.com/browse/S10DC-300)；`PG-055` / [S10DC-301](https://jira.yuzhicloud.com/browse/S10DC-301) | Wave 3 | `2.3.2.8-3` (p.9) | 补齐大屏高亮/选中事件、组件显示/隐藏动作与页面切换动作 | `STAGE1_DONE（GAP-20 已转待正式验收）` |
| [T03](T03-大屏触发器转换器与定时器逻辑配置.md) | `PG-050` / [S10DC-296](https://jira.yuzhicloud.com/browse/S10DC-296)；`PG-051` / [S10DC-297](https://jira.yuzhicloud.com/browse/S10DC-297)；`PG-052` / [S10DC-298](https://jira.yuzhicloud.com/browse/S10DC-298) | Wave 3 | `2.3.2.8-3` (p.9) | 补齐大屏事件触发器、受控数据转换器（禁用 `eval`）与交互定时器 | `STAGE1_DONE（GAP-20 已转待正式验收）` |
| [T04](T04-预设地图离线GeoJSON内置化与断网渲染闭环.md) | `PG-130` / [S10DC-376](https://jira.yuzhicloud.com/browse/S10DC-376) | Wave R2-1 | `2.3.2.8-2` (p.9) | 中国/世界/34 省预设地图 GeoJSON 离线内置化与断网零公网渲染闭环 | `TODO（P1 二轮新增 · GAP-42）` |
| [T05](T05-大屏多页模板完整复制保存与设计者素材库管理.md) | `PG-131` / [S10DC-377](https://jira.yuzhicloud.com/browse/S10DC-377) | Wave R2-2 | `2.3.2.8-4` (p.9) | 多页大屏模板完整保留 `pagesJson`/`carouselJson`/`v2SpecJson` 与 `OWNER` 授权，补齐设计者图片素材库管理闭环 | `TODO（P1 二轮新增 · GAP-43）` |

## 保留追溯项

- 已具备待验收 / P2 口径确认：`PG-056` (`S10DC-302` 多终端自适应，见下方 `GAP-44`)、`PG-058` (`S10DC-304` 自建报表 Excel/PDF，已并入 `T01` 二轮复开)、`PG-129` (`S10DC-375` 指标管理，见下方 `GAP-41`)、`PG-130` (`S10DC-376` 预设地图离线化，已建 `T04`)、`PG-131` (`S10DC-377` 模板复制与素材库，已建 `T05`)。
- 实施与采购域补齐：`PG-100～103`、`PG-105`（归 `S12/T01`）。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

1. **P1 编码整改收敛为 5 个 Task**：
   - `T01` 复开（`GAP-21`）：补齐自建报表/分析/报告工厂直接 PDF 导出（复用现有 PDFBox + 中文字体）及大屏服务端 PDF 导出对白名单图片、视频 `poster`、离线地图轮廓（或前端高分快照服务端封口）的真实渲染；
   - `T02–T03` 保持 `STAGE1_DONE`（`GAP-20` 已转待正式验收，待阶段四完成正式发布多页大屏与 Chrome 95 实机走查）；
   - 新增 `T04`（`GAP-42`）：中国/世界/34 省 GeoJSON 静态离线内置，彻底消除对公网 `geo.datav.aliyun.com` 的依赖；
   - 新增 `T05`（`GAP-43`）：补全多页模板字段持久化与 `OWNER` 授权，并在不破现有上传/读取契约的前提下增补极简设计者图片素材库管理。
2. **P2 口径确认项登记（联动 `S12/T03` 与甲方确认，不擅自过度设计）**：
   - **`GAP-41`**（`PG-129` / `S10DC-375`，协议 `2.3.2.8-1`）：指标管理当前为固定属性字段（`MetricsPage.tsx:43-79` 与 `GovernanceIndicatorResource.java:394-423`），是否需要动态扩展属性待与甲方确认口径；
   - **`GAP-44`**（`PG-056` / `S10DC-302`，协议 `2.3.2.8-5`）：公开发布页 `PublicScreenPage.tsx:109-128,229-254` 缺少与预览页 `ScreenPreviewPage.tsx:212-216` 对等的 `scaleMode` / `ScaleAdapter` 适配选项，待与甲方确认公开页多终端适配口径。
3. **统一验证口径（原则三）**：本 Story 二轮编码任务全部完成后，随 Feature 收口一次性执行 `dts-analytics` 单测、`dts-platform-webapp` 类型检查与 Chrome 95 兼容构建及离线镜像资产核对。
