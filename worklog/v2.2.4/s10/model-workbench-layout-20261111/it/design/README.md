# 第二步：模型设计职责与编辑关系重构

## 设计结论

沿用 `/data-modeling/dimensions/workbench`，在原有设计与字段区内整理为：

1. 业务定义：模型名称、数据域/业务过程/集市/主题域、业务定义、粒度、事实语义及应用场景。
2. 上游模型设计：设计依赖和明确选择的设计版本。SOURCE、DIMENSION 不人为增加不适用的上游设计区。
3. 字段设计：输出字段、类型、业务含义、标准关联，以及当前账号的字段显示偏好。

三块共用当前页签的同一个 ModelSpecDraft，沿用原保存入口和后端接口。实际输入来源、加工版本、关联条件和计算仍在加工配置确认。未增加菜单、页面、保存接口或另一套草稿状态。

## 行为变化

- 业务说明/应用场景并入业务定义，不再放在字段和上游设计之后。
- 正在编辑设计时，区块显示“编辑中”，消除点击“编辑业务定义”却不改变状态的重复入口。
- 从加工视图点击某块的编辑入口，会切回设计步骤并定位该区块；字段设计优先聚焦第一行字段名。
- 设计和加工之间切换保留同一份草稿中的业务、字段、上游修改，统一保存。
- 字段显示设置属于字段设计，置于禁用的数据 fieldset 之外；只读用户仍能调整显示偏好，不能修改业务内容。
- 上游引用增删使用既有 reconcileModelInputIdentity。删除第一个上游后，第二个上游的来源字段随索引变化而保持身份；被删除上游的映射保留为既有的失效标记，不静默指向其他模型。
- 设置面板按字段标题栏自身宽度定位并限宽，避免窄屏父容器裁掉文字。

## 实现范围

生产代码：ModelDefinitionForm.tsx、ModelingWorkbenchEditor.tsx、ModelLogicalDependencies.tsx、新增 ModelDesignSections.tsx，以及工作台专属 modelWorkbenchLayout.css。

测试：新增 ModelDesignSections.test.tsx；调整原编辑器的只读显示偏好断言；增加上游删除后的字段来源身份回归。

## 影响分析

编辑前刷新远程 GitNexus。ModelDefinitionForm、FieldsPanel、DimensionDraftForm、CompatibilityDraftForm、ModelingWorkbenchEditor 的 upstream impact 均为 LOW。直接调用集中在设计表单与编辑器，关联工作台的 9 条页面流程。

ModelLogicalDependencies 的分析为 CRITICAL，已在修改前告知用户。context/cypher 显示一个 id/name/filePath 全空的 CALLS 节点，造成扩散到分析模块；源码全文引用检查确认只有 CompatibilityDraftForm 一个生产调用方。保留这一工具风险，未把异常图结果当作不存在；实际改动保持组件接口原有参数，只有可选的嵌入展示参数新增。未修改分析模块。

最终 detect-changes 对整个未提交工作区报告 HIGH；包含原有接入、后端和 Demo 改动。本轮未改这些文件，未提交或推送。

## 验证

远程开发目录：`116.204.84.99:/opt/prod/s10/v2.2.4`，分支 v2.2.4。

- 先新增行为测试：重构前 5 项失败，证实旧结构未满足目标。
- 重构后 8 个文件 / 109 项回归通过，包括三块草稿一致性、编辑定位、只读控制、来源重排、保存服务、模型页签、新建模型和源代码/布局契约。
- TypeScript `tsc --noEmit` 通过；`git diff --check` 通过。
- 新组件、新测试和 CSS 使用 Biome；未格式化无关的既有代码。Biome 有测试非空断言及互不重叠选择器的样式告警，无错误。

主要命令（在 source/dts-platform-webapp）：

```sh
node node_modules/vitest/vitest.mjs run src/pages/data-modeling/prototype/ModelDesignSections.test.tsx src/pages/data-modeling/prototype/ModelingWorkbenchEditor.test.tsx src/pages/data-modeling/prototype/ModelLogicalDependencies.test.tsx src/pages/data-modeling/prototype/services/modelDefinitionCreation.test.ts src/pages/data-modeling/prototype/ModelWorkbenchTabs.test.tsx src/pages/data-modeling/prototype/ModelingWorkbenchPage.create.test.tsx src/pages/data-modeling/prototype/DataModelingSurface.layout.source-contract.test.ts src/pages/data-modeling/prototypeReplacement.source-contract.test.ts --maxWorkers=2
node node_modules/typescript/bin/tsc --noEmit
```

浏览器使用远程源码只读镜像中的实际页面组件，控制器/API 为标注的示例数据；本机仅进行浏览器验证。Chrome 156 与 Chromium 95 覆盖 1587、1366、768、390 宽度，高度 768。验证：

- 三块内容归属和顺序、统一保存回调收到三类修改。
- 从加工配置返回字段设计，字段获得焦点，已有修改保留。
- 页面无横向溢出；目录折叠、设置面板、共享抽屉和只读显示偏好保持可用。
- 设置面板的四边不超出视口，且不被任一有裁剪/滚动行为的祖先横向裁掉。
- 控制台和 HTTP 错误为 0（示例 API）。

## 阶段边界

源码/测试和隔离组件浏览器验证通过。正式构建/交付包、容器部署、已部署真实页面及后端持久化验收均未执行。本轮不据此宣称用户报告的真实后端“编辑不生效”问题已整体修复。工作区仍有其他未提交改动，未产出正式交付包。
