# T02：编辑全局变量 JSON

归属：[F1 大屏重构](../../README.md) → [S2 组件配置直接编辑与跨大屏复制](README.md)；任务ID：F1/S2/T02；历史别名：F2-T02。

**优先级**：P2
**状态**：IN_PROGRESS（源码/测试已完成，见 [记录](../../../../it/20261028-F2-T02-编辑全局变量JSON.md)；TC20 等部署）
**依赖**：S0-T01（`normalizeGlobalVariables` 保留 `dependsOn`）

## 目标

在全局变量管理里整体编辑变量数组的 JSON，能设置表单里没有的字段（例如 `dependsOn`）。

## 技术设计

- `components/GlobalVariableManager.tsx` 加页签“JSON”，内容放在新文件 `components/GlobalVariableJsonTab.tsx`。
- 校验：
  - `JSON.parse` 的结果必须是数组；
  - 经过 `normalizeGlobalVariables` 规范化（需要时导出）；
  - `key` 不能重复；
  - `dependsOn` 必须指向存在的变量，且不能形成循环；
  - 被组件引用的变量删掉时给出提示（引用检查和 T03 共用 `findVariableReferences`）。
- 预览：用 `diffScreenConfigs` 的变量比较部分。
- 应用：沿用 `GlobalVariableManager` 现有的保存方式，并进入撤销历史。

## 影响范围

- `components/GlobalVariableManager.tsx`（只加页签）
- 新增 `components/GlobalVariableJsonTab.tsx`
- `screenSpec.ts`（需要时导出函数，导出前跑 `gitnexus_impact`）

## 验证

- [ ] 组件测试：非数组、key 重复、`dependsOn` 指向不存在的变量、循环依赖。
- [ ] TC20（页面）：设置 `dependsOn` → 保存 → 刷新 → 仍然存在，并且联动生效。

## Definition of Done

- [ ] 测试全绿，TC20 截图存入 `it/`。
