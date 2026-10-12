# F7-T04：前端目录转正与 schema 驱动表单

**状态**：DRAFT；**类型**：开发；**优先级**：P2；**估算**：L
**负责人**：建模前端，人员待定
**依赖**：F7-T03、F4-T01、F2-T05；**消费方**：F9

## 目标

把 `pages/data-modeling/prototype` 转为正式结构；表单字段按 `kind` 的元数据驱动，减少为每种模型类型重复编写的分支组件。

## 工作内容

1. 目录调整：`pages/data-modeling/prototype/*` → `features/modeling/{workbench,catalog,plan,run,checks,standards}`；路由保持不变。每个 PR 只做移动（与后端 F1-T03 相同的原则）。
2. 表单元数据：每个 `kind` 有哪些区块、哪些字段、必填规则来自后端（OpenAPI schema 加 `x-ui` 扩展，或单独的 kind 描述接口），前端提供通用渲染器；确实需要定制的区块（可视化映射、字段来源）保留专用组件。
3. 精简 `modelWorkbenchService.ts`（1,479 行）：移除状态推导和 legacy 兼容；数据访问使用生成的类型。
4. 大文件拆分：`ModelingWorkbenchPage.tsx`（900 行）、`ModelPublishDialog.tsx`（777 行）等按职责拆分；构建弹窗和发布弹窗沿用 F15 已拆分的形态，不新增页面。
5. **不得重新聚合跨业务流程**（S104 H12）：资产页、工作台都不能重新出现"一个面板办理登记、质量、发布、分析"的设计；`ModelDataOperationsPanel` 的拆分由 S104 F15-T04/T05 负责。

## 完成标准（DoD）

- [ ] `prototype` 目录删除；路由和深链接回归通过。
- [ ] 新增一个 `kind` 的字段时，只需修改后端元数据（用一个示例字段演示，并在 PR 中证明）。
- [ ] 前端建模代码量下降 25% 以上（F0-T01 度量，不含生成文件）。
- [ ] Chrome 95（1366、820 宽）截图和组件测试通过。

## 实际结果

NOT_RUN。
