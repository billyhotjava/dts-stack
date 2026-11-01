# T01：编辑组件配置 JSON

归属：[F1 大屏重构](../../README.md) → [S2 组件配置直接编辑与跨大屏复制](README.md)；任务ID：F1/S2/T01；历史别名：F2-T01。

**优先级**：P1
**状态**：IN_PROGRESS（源码/测试已完成，见 [记录](../../../../it/20261028-F2-T01-编辑组件配置JSON.md)；TC19 等部署）
**依赖**：无

## 目标

在属性面板里直接编辑选中组件的 JSON，应用前看到改动预览和校验结果，应用后可以撤销。

## 技术设计

- **新文件** `components/propertyPanel/ComponentJsonEditor.tsx`：一个按钮加一个弹窗。`PropertyPanel.tsx` 只在“高级”分组末尾加一处引用。
- **编辑内容**：组件对象去掉 `id`、`type`，按 2 空格缩进序列化。
- **编辑器控件**：先查 `SqlQueryDraftEditor.tsx` 用的是什么编辑控件，能复用就复用；没有合适的就用等宽字体的 `textarea`，不为这个功能引入新的依赖（离线打包）。
- **校验流程**（每次编辑后 300 ms 执行）：
  1. `JSON.parse`，失败时报行列号；
  2. 结果必须是对象；如果出现 `id` 或 `type` 键，提示“不能在这里修改”，“应用”不可用；
  3. 拼回 `{ ...parsed, id, type }`，经过 `normalizeComponent`（`screenSpec.ts:177`，需要时导出）规范化；规范化产生的 warning 都显示出来；
  4. 改动预览：把原组件和新组件分别放进只有一个组件的 `ScreenConfig`，用 `diffScreenConfigs`（L5）比较，列出 `propertyChanges`；
  5. 未知配置项提示：`config` 中不在这个组件类型的 `configSchema` 字段里、也不在默认配置里的键，提示“编辑器不认识，可能无效”。只提示，不阻止。
- **应用**：`UPDATE_COMPONENT`，`updates` 是规范化后的整个对象；原来有、现在没有的顶层键设为 `undefined`。撤销历史由 reducer 处理（L6 同一套 `pushHistory`）。
- **只读**：`editorReadonly` 时按钮置灰。

## 错误处理

见 S2 README 四种状态表。

## 影响范围

- 新增 `components/propertyPanel/ComponentJsonEditor.tsx`（配测试）
- `components/propertyPanel/PropertyPanel.tsx`（一处引用）
- 需要时导出 `screenSpec.ts` 的 `normalizeComponent`。导出前跑 `gitnexus_impact`
- 同步 `PropertyPanel.*-source.test.ts` 中受影响的测试（B7）

## 验证

- [ ] 组件测试：语法错误、改 `type` 被拒、未知键提示、预览内容、应用后 `UPDATE_COMPONENT` 的参数。
- [ ] TC19（页面，Chrome 95）：S2 README 走查第 1–3 步。

## Definition of Done

- [ ] 测试全绿，tsc、biome 通过，TC19 截图存入 `it/`。
