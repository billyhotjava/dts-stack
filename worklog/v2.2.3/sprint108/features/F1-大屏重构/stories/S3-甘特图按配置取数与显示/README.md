# S3：甘特图按配置取数与显示

归属Feature（EPIC）：[F1 大屏重构](../../README.md)；Story ID：S3；历史别名：F3。

**优先级**：P1
**状态**：IN_PROGRESS（T01 DONE；T02、T04、T06 源码完成；T07 READY；T03 等 Q4；T05 只做评估）

## 目标

甘特图用哪一列、状态怎么判、明细弹窗显示哪些字段，都在编辑器里配置。SQL 改了列名，或者客户要多显示一列，现场改配置就行，不用改前端代码、发版。现有三处甘特图不改配置时，显示和现在完全一样（所有甘特改用数据库日期后，以“电脑日期和数据库日期相同”为前提；项目汇总的延期天数按 D21 改为查询当天计算后，在建模当天看数值不变）。所有甘特图（设备、项目汇总、`renderMode=board`、普通甘特）的今日线、延期天数和明细弹窗都按数据库当天日期计算，不管状态从哪里来。

## 现状

| 交付大屏 | 组件 | 方式 |
|---|---|---|
| `eqp/screens/gpmc-eqp-tracking-20261026-r3.json` | `eqp-gantt` | 设备父子层级（`hierarchyMode=equipment`） |
| `pjm/screens/current/eqp/gpmc-eqp-tracking-1014.json` | `eqp-gantt` | 设备父子层级 |
| `pjm/screens/current/project-management/gpmc-execution-board-v4.json` | `gpmc-execution-gantt-chart` | 项目汇总（`hierarchyMode` 未设置） |

三处都是 `renderMode=board-hierarchical`，都是数据库数据源。列名、状态规则、明细字段写在代码里的位置见 L11–L15。

交付大屏没用到、但编辑器能选的还有两种画法：`renderMode=board`（`ProjectGanttBoard` 平铺任务）和不设 `renderMode` 的普通甘特图（ECharts）。组件库默认甘特是配置里的静态任务，项目管理指挥中心模板的甘特用接口数据源（L32）。

## 约束

- 老大屏不配置新键时，适配器的输出逐字段不变（TC22）。
- **时间按数据库当天**（D19，已定）：今日线、逾期/延期天数、临期判断、明细弹窗里的偏差，一律用 `useEquipmentDay` 读到的数据库当天日期（L31），不读模型里构建当天算好的延期列，也不退回电脑时间。改用状态列后也一样。读不到数据库日期时和现在一样显示提示。
- **其他甘特也按数据库当天**（D20，已定）：项目汇总方式、`renderMode=board`、普通甘特图现在用电脑时间（L32），全部改用数据库当天日期，放在 T06。数据源不是数据库时不画今日线，也不用电脑时间。项目汇总方式的延期天数来自模型列（L33），按 D21 由 T07 在交付屏 SQL 里改为查询当天计算，前端不重算。
- 两种方式继续作为预设保留（D12）；本 Sprint 不重写层级结构（T05 只做评估）。
- `HierarchicalGantt.tsx` 640 行、`ProjectGanttBoard.tsx` 701 行、`charts.ts` 651 行、`specialCharts.tsx` 787 行，新增逻辑放新文件，单个文件不超过 800 行（B5）。
- 新配置键 06patch 不认识；06patch 退役后不需要考虑（D15、D16）。

## 约定

### 逻辑字段与默认列名

`project-cockpit/utils/ganttFields.ts`（新）集中定义。默认列名照搬现有代码里的候选列表，顺序也不变。

| 逻辑字段 | 含义 | 设备方式默认列（L11） | 项目汇总默认列（L13） |
|---|---|---|---|
| `id` | 任务或设备编号 | device_no, task_no, 设备编号 | id, node_id |
| `parentId` | 上级编号 | parent_device_no, parent_task_no, 父设备编号 | — |
| `name` | 名称 | device_name, task_name, 设备名称（另有“重大项目”列的旧格式解析，保留） | node_task, task_name, name |
| `seqNo` | 序号 | seq_no, 序号 | — |
| `displayOrder` | 排序 | display_order | — |
| `unit` | 责任单位 | resp_unit, 责任科室, 责任单位 | dept, ownerDept, owner_dept |
| `owner` | 责任人 | resp_person, 责任人 | owner, owner_dept, owner_user |
| `deadline` | 后墙时间 | capability_deadline, 后墙时间 | — |
| `progress` | 完成率 | milestone_progress_rate, completion_rate | — |
| `planStart` | 计划开始 | plan_start_date, 计划开始日期 | plan_date, plan_start, start_date, planDate |
| `planEnd` | 计划完成 | plan_finish_date, 计划完成日期 | — |
| `actualStart` | 实际开始 | actual_start_date, 实际开始日期 | — |
| `actualEnd` | 实际完成 | actual_finish_date, 实际完成日期 | actual_date, actual_end, end_date, actualDate |
| `baselineStart` / `baselineEnd` | 基线起止 | — | baseline_start_date, baselineStartDate / baseline_end_date, baselineEndDate |
| `completed` | 是否完成 | is_completed, 是否完成 | is_completed |
| `overdueOpen` | 逾期未完成 | is_overdue_open, 是否未完成 | is_overdue_completed, is_overdue |
| `overdueCompleted` | 超期完成 | is_overdue_completed, 是否超期完成 | — |
| `incomplete` | 未完成 | — | is_incomplete |
| `delayDays` | 延期天数 | delay_days, 延期天数 | delay_days, delayDays |
| `risk` | 风险等级 | risk_level, 风险等级 | risk_level, riskLevel |
| `statusLabel` | 状态文字 | status_label, 完成情况 | completion_status, status |
| `node` | 节点名称 | milestone_label, 任务 | — |
| `statusAsOf` | 状态列的计算日期（新增，可选） | — | — |
| `stage` | 阶段/类型 | stage_label, 子项目, 类型 | node_type, task_type, type |
| `level` | 行层级 | — | level |
| `majorProjectId` / `majorProjectName` | 重大项目 | — | major_project_id, majorProjectId / major_project_name, majorProjectName |
| `subprojectId` / `subprojectName` | 子项目 | — | subproject_id, subprojectId / subproject_name, subprojectName |

表中是勘察看到的内容，以 `equipmentGanttAdapter.ts:71-134` 的全部 `pick` 调用和 `cardDataMapper.ts:164-184` 的全部 `firstIndex` 调用为准。T01 实施时逐个核对，表和代码不一致时以代码为准，并更新本表。

**2026-10-28 T01 实施后的更正**：读取甘特列的地方有三处——设备方式、项目汇总方式（只认中文列名，交付的执行看板屏走这条）、普通和 `board` 甘特的任务列表；上表“项目汇总默认列”实际是第三处的。现在的准确清单以 `project-cockpit/utils/ganttFields.ts` 的 `GANTT_FIELD_DEFAULTS`（`equipment`、`project`、`tasks` 三张表）为准；设备方式的“子项目”（`subprojectName`）和“类型”（`stage`）是两个字段。

### 新配置键（组件 `config`）

| 键 | 类型 | 默认 | 说明 |
|---|---|---|---|
| `ganttFields` | `Partial<Record<GanttFieldKey, string>>` | 不设置 | 逻辑字段 → 列名。配了但查询结果里没有这一列时，退回默认列，并在编辑器里提示 |
| `ganttStatusMode` | `'builtin' \| 'column'` | `'builtin'` | T03。`column` 只决定状态文字和颜色；时间相关的计算不变（D19） |
| `ganttDueSoonDays` | number（1–365） | 30 | 只用于 `builtin` 方式，替换 `equipmentRuntimeStatus.ts` 里写死的 30 天 |
| `ganttStatusRules` | `Array<{ value: string; tone: 'normal' \| 'warn' \| 'high'; label?: string; color?: string }>` | 不设置 | 只用于 `column` 方式：`statusLabel` 列的值等于 `value` 时用这个颜色等级 |
| `ganttDetailFields` | `Array<{ column: string; label?: string }>` | 不设置 | T04。设备方式换节点明细表的列，项目汇总方式换信息区；`detailColumns` 管项目汇总甘特区的任务日期列，两者都保留（2026-10-28 实施时更正） |

## UI/UX 规格

入口：选中甘特图 → 属性面板 → 新增分组“字段对应”“状态规则”，“明细弹窗”分组里加“显示字段”。都默认收起，和现有甘特分组一样（L10）。

```
┌ 字段对应 ──────────────────────────────────────────────┐
│ 编号     [自动 ▾]  当前取到：task_no                    │
│ 上级编号 [自动 ▾]  当前取到：parent_task_no             │
│ 名称     [设备全称 ▾]  当前取到：设备全称               │
│ 计划完成 [plan_end ▾]  ⚠ 查询结果没有 plan_end，已按默认列 plan_finish_date 取数 │
│ ...（只列出当前方式用得到的字段）       [全部恢复自动] │
└────────────────────────────────────────────────────────┘
┌ 状态规则 ──────────────────────────────────────────────┐
│ 判断方式  (•) 内置规则  ( ) 按状态列                    │
│ 临期天数  [30]                                          │
│ —— 选“按状态列”时 ——                                    │
│ 状态列：完成情况（来自“字段对应 → 状态文字”）           │
│ 值        颜色等级   图例文字   颜色                     │
│ [正常  ]  [正常 ▾]   [      ]  [默认]  [×]              │
│ [滞后  ]  [滞后 ▾]   [      ]  [默认]  [×]              │
│ [+ 添加]  [从当前数据读取全部取值]                       │
└────────────────────────────────────────────────────────┘
┌ 明细弹窗 → 显示字段 ───────────────────────────────────┐
│ [计划完成日期 ▾] [计划完成 ] [↑][↓][×]                  │
│ [实际完成日期 ▾] [实际完成 ] [↑][↓][×]                  │
│ [+ 添加字段]  [恢复默认]                                 │
└────────────────────────────────────────────────────────┘
```

| 状态 | 表现 |
|---|---|
| 空 | 组件还没有查询结果时，列下拉显示“先配置数据源并运行查询” |
| 加载 | 查询运行中，下拉不可用 |
| 错误 | 配置的列不存在：黄色提示（见线框），图照常画 |
| 成功 | 改配置后画布立即重画 |

**操作走查**

1. 把设备跟踪屏甘特 SQL 里的 `task_name` 改别名为 `设备全称` → 甘特名称列变空。
2. 字段对应 → 名称 → 选“设备全称” → 名称恢复显示。
3. 状态规则 → 临期天数改为 15 → 计划完成在 16–30 天内的节点不再显示临期。
3a. 状态规则 → 按状态列 → 颜色和图例按状态列变化；今日线位置、逾期天数、弹窗里的偏差和切换前一样。把测试机电脑日期改到别的日子并刷新 → 今日线和逾期天数仍按数据库当天，不跟电脑日期走。
3b. 打开项目执行看板屏（项目汇总方式），把测试机电脑日期改到别的日子并刷新 → 今日线、进行中任务的实际条终点仍按数据库当天。在编辑器里从组件库拖一个甘特图（静态任务）→ 不显示今日线，组件右上角显示“数据源不是数据库，不显示今日线”；预览时没有这行字。
3c. 执行看板屏：找一个没填更新时间、计划完成日已过的未完成节点 → 甘特和逾期排行表里的延期天数相同，都等于“数据库当天 − 计划完成日”。
4. 明细弹窗 → 显示字段 → 添加“责任人” → 点击设备，弹窗里多出“责任人”一列。
5. 删除所有新配置 → 显示和改之前一致。

## Task 列表

| ID | Task | 优先级 | 状态 | 依赖 | 初估 |
|---|---|---|---|---|---|
| [T01](T01-字段对应表与默认列名.md) | 字段对应表与默认列名 | P1 | DONE | - | 2–3 |
| [T02](T02-编辑器字段对应分组.md) | 编辑器字段对应分组 | P1 | IN_PROGRESS | T01 | 1.5–2 |
| [T03](T03-状态规则可配置.md) | 状态规则可配置 | P1 | DRAFT | T01、Q4；项目汇总部分依赖 T06 | 2–3 |
| [T04](T04-明细弹窗字段可配置.md) | 明细弹窗字段可配置 | P1 | IN_PROGRESS | T01 | 1.5–2 |
| [T05](T05-评估项目汇总改用父ID树.md) | 评估项目汇总改用父 ID 树 | P2 | DRAFT | T01 | 0.5–1 |
| [T06](T06-所有甘特图改用数据库日期.md) | 所有甘特图改用数据库日期 | P1 | IN_PROGRESS | - | 1.5–2.5 |
| [T07](T07-项目汇总延期天数按查询当天计算.md) | 项目汇总延期天数按查询当天计算 | P1 | READY | - | 1–1.5 |

## Definition of Ready

- [x] 配置键、逻辑字段、默认列已写明  - [x] 只改前端  - [x] 入口和走查已写  - [x] 依赖已列出  - [x] 验收对应 TC22–TC25、TC32–TC34

## 完成标准

- [ ] TC22 证明三处现有甘特图在不配置时输出不变。
- [ ] TC23–TC25 页面走查通过，截图存入 `it/`。
- [ ] TC32 证明改用状态列后，今日线、延期天数和弹窗仍按数据库当天日期。
- [ ] TC33 证明项目汇总、`renderMode=board`、普通甘特图的今日线和“至今”都按数据库当天日期；数据源不是数据库时不画今日线；甘特相关文件里没有 `Date.now()`。
- [ ] TC34 证明执行看板屏的延期天数在查询时按数据库当天计算，建模当天和模型值一致。
