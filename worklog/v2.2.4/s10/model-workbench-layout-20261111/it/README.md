# 模型工作台布局整理（2026-11-11）

本轮处理用户截图中的界面层级与空间分配。开发目录为远程 `116.204.84.99:/opt/prod/s10/v2.2.4`，分支 `v2.2.4`；验证结束时 HEAD 为 `19177935c`，本轮改动尚未提交。未更改生命周期、保存接口、权限规则、菜单或路由。

## 页面与能力核对

| 页面 | 入口与来源 | 组件 | 本轮保留的能力 | 验收边界 |
| --- | --- | --- | --- | --- |
| 模型工作台 | `/data-modeling/dimensions/workbench`；`portal-menu-seed.json` 维度建模 / 模型工作台；`static-routes.tsx` 的 DataModelingPage | ModelingWorkbenchPage → ModelWorkbenchTabs → ModelingWorkbenchBody → ModelingWorkbenchEditor | 部门选择、多模型页签、目录搜索与分类、规划维护、Excel 字段导入与修订导出、编辑共享、设计与字段、加工配置、构建检查、保存草稿、版本/发布/操作记录、只读状态、字段显示偏好 | PARTIAL：布局已做隔离验证；用户报告的“编辑不生效”留待下一步骤排查 |

## 改动

- 打开模型后移除重复的“维度建模”大标题，保留宿主导航和模型名称、状态、修订号。
- 将规划、Excel 和共享操作集中到辅助栏；将业务定义标题、编辑按钮、字段显示设置排成同一栏。
- 为嵌套 fieldset 设置 `min-width: 0` 并移除浏览器默认边框和间距，避免编辑表格撑开页面。
- 目录名称限宽省略，按钮保留原有完整 title；页签同样提供完整名称提示。保留原有收起/展开目录入口。
- 将字段显示面板放到设置按钮附近，限制宽度和高度；显示偏好仍位于禁用的数据表单之外。
- 归属提醒保留完整信息并压缩段落留白。所有新增样式限定在工作台或编辑状态。

## 源码与测试

在远程开发目录执行：

```sh
cd /opt/prod/s10/v2.2.4/source/dts-platform-webapp
node node_modules/vitest/vitest.mjs run \
  src/pages/data-modeling/prototype/ModelWorkbenchTabs.test.tsx \
  src/pages/data-modeling/prototype/ModelingWorkbenchEditor.test.tsx \
  src/pages/data-modeling/prototype/DataModelingSurface.layout.source-contract.test.ts \
  src/pages/data-modeling/prototype/ModelingWorkbenchPage.create.test.tsx \
  src/pages/data-modeling/prototype/ModelingWorkbenchPage.modal-refresh.test.tsx --maxWorkers=2
node node_modules/typescript/bin/tsc --noEmit
```

结果：5 个测试文件 / 82 项通过，TypeScript 无错误。最终样式调整后单独重跑布局契约 4 项，通过。`git diff --check` 通过。新增 CSS 已使用 Biome 格式化。

编辑前刷新 GitNexus 并对三个组件执行 upstream impact（指定源码文件消除测试替身歧义），均为 LOW，各有 1 个直接调用方。Editor 关联 Body 的 9 条页面流程。`detect-changes --scope unstaged` 对整个工作区报告 HIGH，同时包含本轮开始前已存在的接入与后端改动；本轮未触碰这些文件。

## 浏览器布局验证

使用远程源码的只读镜像和实际工作台组件作隔离预览，控制器与 API 返回为明确标注的示例数据。本机只用于浏览器验证。未在部署目录修改文件或改动运行容器。

- Chrome `156.0.8078.79` 与 Chromium `95.0.4638.0`。
- 每个浏览器覆盖 `1587×768`、`1366×768`、`768×768`、`390×768`。
- 页面无横向溢出；目录展开/折叠正常；长目录名称省略；设置面板和共享抽屉处于视口内。
- 只读模型的业务编辑禁用，字段显示偏好仍可操作。
- 控制台错误与 HTTP 错误均为 0（示例 API）。
- 同目录保存两个浏览器的 verification JSON，以及 Chrome 95 桌面与窄屏截图。

## 阶段结论

| 阶段 | 结果 |
| --- | --- |
| 源码 / 相关测试 / TypeScript | 通过 |
| 实际页面组件的隔离浏览器布局验证 | 通过，使用示例数据 |
| 正式构建 / 交付包 | 未执行；工作区存在其他未提交改动，不产出正式包 |
| 容器部署 | 未执行 |
| 已部署真实页面与后端保存验收 | 未执行；不据此宣称“编辑不生效”已修复 |
