# S1：导入新版保留现场调整

归属Feature（EPIC）：[F1 大屏重构](../../README.md)；Story ID：S1；历史别名：F1。

**优先级**：P0
**状态**：IN_PROGRESS（T01、T02 DONE；T03–T06 源码完成、等页面验收；T07 DRAFT）

## 目标

现场在编辑器里对一张已导入的大屏选择“导入新版”，系统比较底稿、现场版、新版三份配置：能自动合并的自动合并，两边都改的地方逐条确认，结果存入同一张大屏的草稿，可以撤回。列表页导入时，能认出“现场已有同一来源的大屏”并引导合并。导入时一次选好查询数据库。

## 约束（来自领域包和 sprint ADR）

- 人工最低密级不参与合并；实际密级在合并或撤回保存后按新数据来源重新计算，不承诺不变（D8，不变量 D1，[合并规则 §10.5](../../../../assets/01-合并规则与示例.md#105-密级)）。
- 双方新增同一 ID、连续撤回、历史底稿清理、并发保存按[合并规则 §10](../../../../assets/01-合并规则与示例.md#10-边界情况) 处理（D18）。
- 权限沿用 read/write/export：读导入记录要 read，导入合并和撤回要 write（不变量 D4）。
- 不加菜单和页面（B1）；`ScreensPage.tsx`、`ScreenHeader.tsx` 已超过 800 行，新逻辑放新文件（B5，L16）。
- 不依赖 `crypto.subtle` 和 `navigator.clipboard`（B6）。
- 保存走 PUT 的同一套写入步骤，不复制（A4）。

## 接口约定

### 数据：`analytics_screen_import`（迁移 `0056_screen_import.xml`）

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | bigint | pk | 主键生成方式和本模块现有表一致 |
| `screen_id` | bigint | not null，外键 → `analytics_screen(id)` | 删除大屏时的处理和 `analytics_screen_version` 一致 |
| `source_key` | varchar(128) | null | JSON 顶层 `id`；符合 D6 规则，不合规时存 null |
| `revision` | varchar(255) | null | 文件名去掉 `.json` |
| `file_name` | varchar(255) | not null | |
| `package_sha256` | char(64) | not null | 后端对 `package_text` 的 UTF-8 字节计算 |
| `package_text` | text | null | 原始文件文本，即底稿；清理规则见合并规则 §10.3 |
| `before_config_json` | text | null | 导入前的草稿，和 PUT 请求体同一结构，由后端从实体取（§10.2）；新建导入时为空；清理规则见 §10.3 |
| `base_import_id` | bigint | null | 这次合并用的底稿记录 |
| `base_source` | varchar(16) | not null，取值 `create`/`stored`/`file`/`none` | |
| `summary_json` | text | null | 计数、冲突选择，以及后端写入的密级前后值 `classification`（§10.5） |
| `after_config_sha256` | char(64) | not null | 导入保存后草稿内容（和 `before_config_json` 同一结构，键排序后序列化）的 sha256。撤回时核对草稿有没有再改过；不用 `updated_at`，因为发布等操作可能也会更新它 |
| `imported_by` / `imported_at` | bigint / 时间 | not null | |
| `reverted_by` / `reverted_at` | bigint / 时间 | null | |

索引：`idx_screen_import_screen(screen_id, id desc)`、`idx_screen_import_source(source_key)`。

“当前底稿”指这张屏最新一条 `reverted_at is null` 的记录。`revertible` 由后端计算：只有当前底稿那一条可能为 true，条件见合并规则 §10.2。

### REST（前缀 `/api/screens`，L17）

| 接口 | 权限 | 请求 | 响应 | 错误 |
|---|---|---|---|---|
| `GET /{id}/imports/latest` | read | - | 当前底稿的 `ImportRecord` + `packageText`（原始文件已清理时为 null，`packageAvailable=false`） | 404 `NO_IMPORT`：没有导入记录，或全部已撤回 |
| `GET /{id}/imports?page=0&size=10` | read | - | `{ items: ImportRecord[], total }`（不含两段 JSON） | - |
| `POST /{id}/imports` | write | `MergeImportRequest` | `{ import: ImportRecord, screen: 与 GET /{id} 相同 }` | 400 JSON 无效或校验失败（格式同 PUT）；403；404；409 `SCREEN_CHANGED`/`BASE_CHANGED`/`SCREEN_EDIT_LOCKED`；413 超过 2 MB |
| `POST /{id}/imports/{importId}/revert` | write | - | `{ import, screen }`；`import.revertClassification` 是撤回前后的密级 | 409 `NOT_LATEST`（不是当前底稿或已撤回）/`SCREEN_CHANGED`（草稿改过）/`NOT_REVERTIBLE`（新建记录或导入前草稿已清理，响应带 `reason`）/`EDIT_LOCKED` |
| `GET /import-sources/{sourceKey}` | read（逐屏过滤） | - | `[{ screenId, screenName, revision, importedAt }]`，最多 20 条 | 400 sourceKey 不合规 |
| `POST /`（已有，扩展） | 同现有 | 现有请求体加可选 `importSource: { fileName, packageText }` | 同现有 | 同现有；`importSource` 无效时 400 |

```jsonc
// ImportRecord
{ "id": 12, "screenId": 34, "sourceKey": "gpmc-eqp-tracking",
  "revision": "gpmc-eqp-tracking-20261026-r3", "fileName": "gpmc-eqp-tracking-20261026-r3.json",
  "packageSha256": "<64 位十六进制>", "baseSource": "create", "baseImportId": null,
  "importedAt": "2026-10-26T05:20:00Z", "importedBy": { "id": 5, "name": "张三" },
  "summary": { "takeIncoming": 0, "keepLocal": 0, "conflicts": 0, "added": 38, "removedIncoming": 0, "localOnly": 0,
               "classification": { "manualFloor": "INTERNAL", "effectiveBefore": null, "effectiveAfter": "INTERNAL",
                                   "status": "OK", "reason": null } },  // 后端写入；status 为 OK 或 BLOCKED_*
  "packageAvailable": true, "revertedAt": null, "revertible": false }

// MergeImportRequest
{ "fileName": "gpmc-eqp-tracking-20261028-r4.json",
  "packageText": "<原始文件文本>",
  "baseImportId": 12,                 // 用户另选底稿或没有底稿时为 null
  "baseSource": "stored",             // stored | file | none
  "expectedUpdatedAt": "2026-10-28T08:00:00Z",
  "mergedConfig": { /* 与 PUT /api/screens/{id} 相同的请求体 */ },
  "summary": { "takeIncoming": 2, "keepLocal": 3, "conflicts": 1, "added": 0, "removedIncoming": 0, "localOnly": 0,
               "choices": [{ "key": "component:eqp-gantt:name", "choice": "local" }] } }
```

后端处理 `POST /{id}/imports`（一个事务内）：

1. 权限 write。
2. 锁大屏这一行（`SELECT ... FOR UPDATE`，合并规则 §10.4）。
3. 编辑锁检查同 PUT（`ScreenResource.java:896`）。
4. `expectedUpdatedAt` 必须等于大屏的 `updated_at`，否则 409 `SCREEN_CHANGED`。
5. `baseSource=stored` 时 `baseImportId` 必填（缺少返回 400），并且必须等于当前底稿的 id，否则 409 `BASE_CHANGED`。
6. 解析 `packageText`，计算 sha256，取顶层 `id` 作为 `sourceKey`。
7. 从实体取当前草稿作为 `before_config_json`，记下合并前的实际密级。
8. 用共用写入步骤保存 `mergedConfig`：`validateForWrite` 和 PUT 一致；请求体里即使有 `classification` 也忽略；保存后按新数据来源重新计算实际密级（L29）。
9. 从保存后的实体算 `after_config_sha256`；把密级前后值写进 `summary_json.classification`；插入导入记录，写审计 `screen.import.merge`。
10. 按合并规则 §10.3 清理旧记录。

后端处理 `POST /{id}/imports/{importId}/revert`（一个事务内）：

1. 权限 write；锁大屏这一行；编辑锁检查同 PUT。
2. 记录必须是当前底稿（否则 `NOT_LATEST`），不是新建记录、`before_config_json` 还在（否则 `NOT_REVERTIBLE`）。
3. 当前草稿内容的 sha256 必须等于记录的 `after_config_sha256`（否则 `SCREEN_CHANGED`）。
4. 用共用写入步骤写回 `before_config_json`，重新计算实际密级；写 `reverted_by`/`reverted_at`，密级前后值记进审计 `screen.import.revert`。

### 前端

| 位置 | 函数/组件 | 说明 |
|---|---|---|
| `screens/screenConfigMerge.ts` | `mergeScreenConfigs`、`applyMergeChoices`、`categorizePath` | 规则见[合并规则](../../../../assets/01-合并规则与示例.md) |
| `screens/screenImportFile.ts` | `parseScreenImportFile(file) → { text, raw, normalized, validation, sourceKey, revision, fileName, placeholderCount }` | 从 `ScreensPage.tsx` 现有解析逻辑（`:495` 附近）抽出，列表页和编辑器共用 |
| `analytics/api/analyticsApi.ts` | `getLatestScreenImport`、`listScreenImports`、`mergeScreenImport`、`revertScreenImport`、`findScreenImportSources` | 和现有大屏接口写在一起 |
| `screens/components/screenHeader/ImportNewRevisionAction.tsx` | 编辑器“更多 → 导入新版”入口和流程 | |
| `screens/components/ImportMergeDrawer.tsx` | 合并确认抽屉 | |
| `screens/components/ImportRecordsTab.tsx` | 版本历史面板里的“导入记录”页签 | |

## UI/UX 规格

### 入口

1. **编辑器**：顶部“更多”菜单 → “导入新版…”（有 write 权限才显示；编辑器只读时置灰）。
2. **列表页**：现有“导入”。解析文件后，按 `sourceKey` 查到同来源大屏时，导入预览弹窗多出一段“现场已有同来源大屏”，并给出“合并到该大屏”按钮。
3. **版本历史面板**：新增页签“导入记录”。

### 合并确认抽屉（编辑器右侧，宽 720px）

```
┌ 导入新版：gpmc-eqp-tracking-20261028-r4.json ─────────────────── [×] ┐
│ 底稿：上次导入 r3（2026-10-26 13:20，张三）            [更换底稿]   │
│ ┌ 汇总 ─────────────────────────────────────────────────────────┐   │
│ │ 自动用新版 12 处 · 保留现场 7 处 · 需确认 2 处                │   │
│ │ 新增组件 1 个（已按本屏数据库绑定） · 新版删除 0 个 · 现场新增 1 个 │ │
│ └───────────────────────────────────────────────────────────────┘   │
│ [只看需确认 ▣] 批量：位置大小[用现场▾] 外观文字[用现场▾] 数据[用新版▾] │
│ ┌ 设备采购甘特  eqp-gantt ──────────────────────────────────────┐   │
│ │ ⚠ 名称       底稿：设备采购甘特  现场：设备甘特  新版：采购甘特 │   │
│ │              (•) 用现场   ( ) 用新版                           │   │
│ │ ✓ 数据·SQL   新版已改，自动采用                    [看差异]    │   │
│ │ ✓ 位置·y     现场已改，保留（330 → 300）                       │   │
│ └───────────────────────────────────────────────────────────────┘   │
│ ┌ 合并金额卡  eqp-kpi-contract ─────────────────────────────────┐   │
│ │ ...                                                            │   │
│ └───────────────────────────────────────────────────────────────┘   │
│ ☐ 我已检查需确认的 2 处                                              │
│                                   [取消]  [合并到草稿]               │
└──────────────────────────────────────────────────────────────────────┘
```

- 属性显示为“类别·中文名”。中文名优先取配置表单里的 label（`configSchema`），找不到就显示路径。
- “看差异”：长文本（SQL）弹出左右对比。
- 顶部固定一行灰色说明：“合并保留本屏的人工最低密级（Y）；保存后会按新的数据来源重新计算实际密级，结果可能变化。”
- 新版文件标注的密级高于人工最低密级时，再加黄色提示：“新版文件标注的密级为 X，高于本屏人工最低密级 Y。合并不会自动提高，如需调整请到密级设置。”
- 双方新增同一 ID 且类型不同（合并规则 §10.1）：该组件显示三个选项“用现场 / 用新版 / 两个都保留（现场的改用新 ID）”，没有默认选中；变量和页面只有前两个选项。未选完时合并按钮不可用。
- 没有底稿时，“底稿”一行显示：“没有找到上次导入记录。[选择上一版 JSON 作为底稿] 或直接逐项确认。”此时所有差异都算需确认。
- 当前底稿的原始文件已清理（`packageAvailable=false`）时显示：“上次导入 r3 的原始文件已清理。[选择 r3 文件作为底稿] 或直接逐项确认。”

### 四种状态

| 状态 | 表现 |
|---|---|
| 加载 | 依次显示“读取文件…”“读取底稿…”“比较中…” |
| 空 | 新版和现场完全一致：“没有需要合并的变化”，合并按钮置灰 |
| 错误 | 文件无效：列出校验错误，不能继续。读不到底稿：提示后可以选“更换底稿”或“不用底稿”。保存返回 409：`SCREEN_CHANGED` 提示“大屏刚被修改过（可能是别人保存、发布或改了密级），请刷新后重新导入”；`BASE_CHANGED` 提示“有人刚导入过新版，请刷新后重新导入”；`EDIT_LOCKED` 显示锁定人。413：提示文件超过 2 MB |
| 成功 | 抽屉关闭，画布重新加载合并结果；提示“已合并到草稿（自动 12、保留 7、确认 2）。可在 版本历史 → 导入记录 撤回”；发布照常需要手动操作。提示里同时写实际密级：不变时“实际密级：内部（未变）”；变化时“实际密级：内部 → 机密（按新的数据来源重新计算）”；受阻时用黄色写“密级未能确定：<原因>，导出已暂停，请补全数据来源” |

### 关键交互

- 编辑器有未保存的改动时，点“导入新版”先弹出提示：“请先保存当前改动”，提供[保存并继续] [取消]。
- 需确认数大于 0 时，必须勾选“我已检查”，合并按钮才可用。
- 批量下拉只改同类别的冲突项，单条选择可以再改。
- 新增组件的数据库：自动绑定时在汇总里说明；需要选择时，汇总下方显示数据库选择框，选好之前合并按钮不可用。

### 操作走查（验收脚本）

1. 打开已导入 r3 的设备跟踪屏编辑器，把甘特图往上移 30px，改名为“设备甘特”，保存。
2. 更多 → 导入新版…，选择 r4 文件（r4 改了甘特 SQL 和名称）。
3. 抽屉显示：底稿 r3；自动用新版 ≥ 1（SQL）；保留现场 ≥ 1（y）；需确认 1（名称）。
4. 名称选“用现场”，勾选“我已检查”，点“合并到草稿”。
5. 画布刷新：甘特图位置是现场的，SQL 是新版的，名称是“设备甘特”。成功提示里有实际密级；密级设置里人工最低密级和导入前一样。
6. 预览：数据正常。发布。
7. 用发布前的公开链接访问，仍然能打开，显示新内容；授权用户仍然能访问。
8. 版本历史 → 导入记录：最新一条显示 r4，带“撤回”按钮（发布不改草稿内容，所以仍可撤回）。点撤回并确认，草稿回到第 1 步保存后的状态；已发布的版本不变，要恢复线上内容需再发布一次。

### 兼容

Chrome 95；抽屉在 1366 宽的屏幕上不出现横向滚动。

## Task 列表

| ID | Task | 优先级 | 状态 | 依赖 | 初估 |
|---|---|---|---|---|---|
| [T01](T01-三份配置比较合并函数.md) | 三份配置比较合并函数 | P0 | DONE | S0-T01（规范化稳定） | 3–4 |
| [T02](T02-导入记录表与接口.md) | 导入记录表与接口 | P0 | DONE | - | 4–5.5 |
| [T03](T03-编辑器导入新版与冲突确认.md) | 编辑器导入新版与冲突确认 | P0 | IN_PROGRESS | T01、T02 | 4–5.5 |
| [T04](T04-列表页按来源提示合并.md) | 列表页按来源提示合并 | P1 | IN_PROGRESS | T02、T03 | 1–1.5 |
| [T05](T05-导入记录与撤回.md) | 导入记录与撤回 | P1 | IN_PROGRESS | T02 | 1–1.5 |
| [T06](T06-导入时统一选择查询数据库.md) | 导入时统一选择查询数据库 | P1 | IN_PROGRESS | T02（新建时写导入记录） | 1–1.5 |
| [T07](T07-联调QA与正式交付.md) | 联调、QA 与正式交付 | P0 | DRAFT | T01–T06、S0-T03、Q6 | 3–4 |

## Definition of Ready

- [x] 接口、表、前端函数已写明
- [x] 主流程从界面到数据已理清（sprint README §7）
- [x] 界面入口已命名，并有走查步骤
- [x] 依赖已列出
- [x] 验收对应到 TC05–TC18、TC26–TC31

## 完成标准

- [ ] TC05–TC18、TC27–TC31 通过。
- [ ] TC26 在 84.99 的正式部署上走查通过，证据存入 `it/`。
- [ ] `assets/release-plan.md`、`assets/runbook.md` 写好。
