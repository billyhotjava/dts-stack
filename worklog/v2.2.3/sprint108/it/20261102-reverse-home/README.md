# 逆向建模首页与导入历史

本次仅调整现有 `/data-modeling/dimensions/reverse` 页面，开发位置为远程鲲鹏 `/opt/prod/s10/v2.2.3`，分支 `v2.2.3`。修改前基线为 `7093a04175bc6895f8ed36c86cdf16fae1b7b15b`；验证期间其他会话提交了 ODS 修复 `36f8a27fc`，本次未改动其后端源码。

## 行为

- 未开始导入时，入口最小高度由 560px 改为 240px，增加内容内边距，保留快速开始及权限提示。
- 导入历史使用独立卡片，默认展开，标题、说明与刷新/展开/收起操作分开排列。
- 复用 CompactTable 展示导入时间、批次编号、模型数、预览状态及查看批次进度。时间使用 `YYYY-MM-DD HH:mm:ss` 的本地时间格式。
- 每页默认 10 条，切换每页条数重置到第 1 页；窄屏由表格内部横向滚动。
- 补充加载、无历史、读取失败和重试状态；切换规划或收起面板时丢弃旧请求的响应。
- 历史接口 `GET /modeling/model-spec-imports/delivery-history` 只返回最近 50 条有执行记录的批次；`status` 来自预览 run，取值 PREVIEWED/BLOCKED/EXPIRED，因此明确标为“预览状态”，不将其展示为导入成功。具体模型处理进度仍打开既有批次详情。

## 验证

| 阶段 | 结果 | 证据 |
|---|---|---|
| 源码/测试 | PASS | 4 文件 18 项 Vitest；TypeScript `tsc --noEmit`；Biome format；`git diff --check` |
| 浏览器源码预览 | PASS，模拟 API | Chromium 156.0.8078.4，1366×768 与 768×900，7 个场景，见下方截图和 `browser-evidence.json` |
| Chrome 95 实机 | NOT_RUN | 环境未提供对应浏览器，仅核对本次未引入不兼容 CSS/浏览器 API |
| 前端构建 | PASS | 干净工作区，源码提交 `27352b8002d8b052a0aa64bf3a0bea02a4c6f3ac`；仓库 `pnpm build`（LEGACY_BROWSER_BUILD=1）退出码 0，耗时 1m43s |
| 正式镜像/交付包 | NOT_RUN | 未构建或发布 DTS 镜像和正式交付包 |
| 容器部署 | NOT_RUN | 未更改 `/data/dts-stack`、镜像、容器或业务数据库 |
| 部署后真实页面验收 | NOT_RUN | 源码浏览器预览使用模拟接口，不代表部署后真实业务验收 |

远程命令在 `source/dts-platform-webapp` 执行，使用已安装 pnpm 10.28.0：

```sh
pnpm exec vitest run src/pages/data-modeling/prototype/ReverseImportDeliveryHistory.test.tsx src/pages/data-modeling/prototype/ReverseModelingPage.layout.source-contract.test.ts src/pages/data-modeling/prototype/ReverseModelingPage.planBootstrap.test.tsx src/pages/data-modeling/prototype/ReverseModelingPage.repreview.test.tsx
pnpm exec tsc --noEmit
```

测试、类型与构建日志：远程 `/tmp/reverse-home-regression.log`、`/tmp/reverse-home-tsc.log`、`/tmp/reverse-home-build.log`。构建前后源码 SHA 一致且工作区干净；存在既有 Browserslist 数据过期、混合静态/动态导入及大 chunk 提示，无构建错误。测试中的 jsdom 伪元素测量提示属于已有组件测试环境限制，18 项断言均通过。

浏览器使用远程 Vite 源码服务，只读 HTTP 预览桥接，不修改 SSH 配置；API 在浏览器侧模拟并隔离。预览桥接不传输 Vite HMR WebSocket，相关连接失败单独记录为开发服务器限制；应用脚本错误和 HTTP 失败请求均为 0。正式上线仍需干净工作区、正式交付包和用户部署确认。

![桌面首页](desktop-history.png)

![窄屏历史表格](narrow-history.png)

## 影响范围

编辑前 GitNexus `impact ReverseImportDeliveryHistory --direction upstream` 为 LOW：直接调用者 1 个（ReverseModelingPage），上游 3 个符号，已索引执行流 0 个。本次不修改导入检查、预览、应用或批次处理接口。

索引刷新完成后，提交前最终 staged detect-changes 为 8 文件、17 符号、0 条已索引执行流、LOW 风险，与组件及测试变更范围一致。日志：远程 `/tmp/reverse-home-staged-detect.log`。本次源码提交为 `27352b8002d8b052a0aa64bf3a0bea02a4c6f3ac`；本次后续提交只更新本验证记录，运行代码不变。
