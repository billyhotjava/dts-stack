# 大屏资产与验证状态

| 目录 | 数量 | 用途 / 状态 |
|---|---:|---|
| `pjm/` | 12 JSON | v4 项目管理总览、专题及下钻；只适配 `schemaVersion: 3 → 2`，业务 SQL 和布局保留，待真实页面验收 |
| `eqp/` | 1 JSON | 当前设备采购任务层级/节点/资金驾驶舱，待目标环境绑定和验收 |
| `candidates/` | 2 JSON | v5 战略总览浅色/深色供选方案，未晋升为统一默认 |
| `prototypes/202610/` | 1 HTML 入口，7 个视图 | `index.html + data.js + vendor/echarts.min.js`，固定测试数据的视觉原型 |
| `prototypes/v4/` | 2 HTML | 早期静态设计及参考样例 |

平台当前 `ScreenSpecValidator.CURRENT_SCHEMA_VERSION=2`；旧的 12 份 v4 JSON 标记 3 会被拒绝。因此在当前快照中做了明确、可追溯的字段适配，原历史文件保持原样。**版本字段适配不证明布局、筛选、指标和导航已通过验收。** 12 份 PJM 与 1 份设备采购 JSON 才是本轮主线；两份 v5 仍属候选。

所有 SQL 数据源保留 `{{DATABASE_ID}}`，在目标环境副本中替换为实际数仓连接 ID。没有收入绑定 `databaseId=1` 的历史测试实例。原样例中的页面 ID/跳转目标也必须按导入结果检查，不能套用旧环境的页面编号。

静态核验覆盖组件 ID 唯一、版本、数据库占位符，以及所有 `FROM/JOIN` 业务表是否存在于匹配的 PJM manifest。另外用当前服务端实际的 `ScreenSpecValidator.validateForWrite` 在本地检查了 15 份 JSON，全部零错误、零警告。它们仍未经过运行中的平台导入服务；本次不执行 SQL，不验证列别名、查询结果，也不构成模型物化成功证明。

已知 v4 问题见 [REVIEW.md](../REVIEW.md)：战略页白底白字、狭窄表格、静态样例及不可点导航等仍需专题修复和真实验收。v5 的 `section-panel` 组件已在当前服务端支持类型中，旧设计文档中“组件缺失”的描述不能作为当前结论。

HTML 原型不读取实际模型表；其中筛选 pill 仅展示，指标由原始 `build_dashboard_data.py` 计算，基准日固定为 `2026-10-14`。本目录只携带生成后的 HTML/data.js/vendor/截图，生成器在 `../../202610/screen-redesign/`（相对本目录）。ECharts 已随原型复制；HTML 仍含 vendor 缺失时的 CDN 回退，不能将它作为严格断网的生产工具承诺。需要现场方案时先确认原型到平台组件的实现与验收范围。

本次未改变 HTML、CSS、JS，也未把 Chrome 154 的历史截图当作 Chrome 95 证据。Chrome 95 已实测的是测试数据目录内独立的节点计划转换工具。平台大屏和这组视觉原型仍需分别验收。
