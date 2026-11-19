# 第三步：统一模型操作与缩短页面（2026-11-12）

开发位置：远程 `116.204.84.99:/opt/prod/s10/v2.2.4`，分支 v2.2.4，核对基线 `ccbf113b0`。本轮不修改部署目录或运行容器。

## 用户目标与最终设计

用户指出辅助按钮在顶部、主按钮在底部，设计与加工全部铺开导致页面过长。本轮统一为：

- 模型顶部的固定操作区：模型名称、修订/保存状态、返回列表，以及保存草稿、检查、构建。
- “更多操作”：发布版本、版本记录、操作记录、发布记录、刷新模型，以及原有规划维护、Excel 导入导出、负责人和编辑共享。保留既有处理函数、权限和忙碌状态，未保存新模型不能刷新。
- 设计与字段、加工配置、构建与检查仍沿用原有步骤入口。设计和加工只显示当前步骤，移除重复的编辑加工入口。
- 设计步骤内通过业务定义、上游模型设计、字段设计切换可见内容；字段数和已选上游数显示在区块入口。
- 三块设计表单保持挂载，使用原有同一份草稿；切换分区不丢输入。切到加工再返回时保留所选设计分区。字段校验失败会打开字段设计。
- 代码编辑原有保存、校验、提交按钮也进入同一个顶部操作位置；原回调和校验条件不变。
- 普通模型底部不再保留第二套操作栏和重复版本详情入口。概念维度与历史修订的专用流程保持原有行为。

## 实现说明

新增 ModelWorkbenchHeader.tsx，在工作台内部提供主操作、记录操作、状态的显示位置。编辑器仍拥有回调和权限计算，使用 React portal 改变按钮的呈现位置。辅助操作保留原有组件和弹窗状态。Excel 导入弹窗在统一操作栏模式下通过 portal 挂载到 document.body，遮罩覆盖宿主全局导航；其他调用默认保持原有挂载方式。

“更多操作”展开时按实际视口剩余空间选择向上或向下显示并限制高度，内容可滚动。记录按钮在调用原操作前关闭菜单；导入等辅助弹窗不会因关闭菜单而被隐藏。

固定操作区以宿主标题与横向导航的实际高度为顶部偏移。工作台挂载期间局部解除宿主 main 的 overflow 裁剪，离开时恢复原值；不修改共享布局源码。相关恢复行为有单元回归覆盖。

## 影响分析与改动面

编辑前 GitNexus 索引为最新。ModelingWorkbenchBody、ModelingWorkbenchEditor、ModelCompactEditorActions、ModelDesignSections、ModelCodeEditorActions、ModelWorkbenchTabs 的 upstream impact 均为 LOW，各有一个直接调用方，相关工作台链路最多关联 9 条页面流程。最后补充的 ModelMetadataActions upstream impact 同为 LOW，2 个直接调用方、6 个受影响节点、9 条关联流程。

最终 detect-changes 对整个工作区报告 HIGH，同时包括已有 AGENTS/CLAUDE、接入后端和前两步界面改动；本轮未改这些无关文件。未提交、推送或宣称全工作区干净。

## 源码验证

- 新增分区行为测试先红后绿，证明旧版同时显示设计/加工、不支持分区切换和错误定位。
- 10 个文件 / 122 项相关测试通过：分区保留草稿、统一保存、主操作只出现一次、记录菜单关闭、代码按钮进入同一操作区及权限禁用、宿主滚动样式恢复、新建模型、页签、弹窗刷新、布局与已有业务契约。
- 随后补充核对未保存新模型不可刷新，相关 5 项操作区测试通过。
- 导入弹窗遮罩修正后，统一操作区、新建模型及既有业务契约共 23 项针对性测试再次通过。
- TypeScript tsc --noEmit 通过，git diff --check 通过。
- 新组件、分区组件、新测试及专属 CSS 使用 Biome；没有格式化无关代码。

主要验证命令在 source/dts-platform-webapp：

```sh
node node_modules/vitest/vitest.mjs run src/pages/data-modeling/prototype/ModelWorkspaceConvergence.test.tsx src/pages/data-modeling/prototype/ModelDesignSections.test.tsx src/pages/data-modeling/prototype/ModelingWorkbenchEditor.test.tsx src/pages/data-modeling/prototype/ModelWorkbenchTabs.test.tsx src/pages/data-modeling/prototype/Sprint91DualMode.source-contract.test.ts src/pages/data-modeling/prototype/DataModelingSurface.layout.source-contract.test.ts src/pages/data-modeling/prototype/ModelingWorkbenchPage.create.test.tsx src/pages/data-modeling/prototype/ModelingWorkbenchPage.modal-refresh.test.tsx src/pages/data-modeling/prototype/ModelWizardEditorActions.test.tsx src/pages/data-modeling/prototypeReplacement.source-contract.test.ts --maxWorkers=2
node node_modules/typescript/bin/tsc --noEmit
```

## 隔离浏览器验证

使用远程源码只读镜像中的实际页面组件，控制器和 API 返回为明确标注的示例数据。本机仅作浏览器验证，预览模拟了宿主 sticky 标题与 main overflow 结构。

Chrome 156 与 Chromium 95 分别覆盖 1587、1366、768、390 宽度，高度为 768：

- 主操作区只有一处，底部没有重复保存按钮。
- 一次仅显示一个设计区，设计与加工不会同时铺开。
- 从加工返回时仍保留当前设计分区；业务、字段和上游修改统一传入保存回调。
- “更多操作”完整保留原入口，弹层四边不超出视口；Excel 导入弹窗可打开并关闭，实际命中检测确认遮罩覆盖宿主导航。
- 60 行字段表滚动 1000px 后，操作区固定在宿主标题下方（样例顶部 44px）。
- 只读账号不能保存，仍可调整字段显示偏好。
- 页面无横向溢出，控制台与 HTTP 错误为 0（示例 API）。

同目录保存两种浏览器的 JSON、桌面/窄屏、更多操作和长表滚动截图。统一操作组件、Excel 操作组件及专属 CSS 的远程源码与本机只读验证镜像 SHA-256 一致。

## 阶段边界

源码/测试与隔离组件浏览器验证完成。正式构建/交付包、容器部署、已部署真实页面及真实后端持久化验收均未执行；不据此宣称真实后端“编辑不生效”问题已经解决。工作区含其他未提交改动，本轮不产出正式交付包。
