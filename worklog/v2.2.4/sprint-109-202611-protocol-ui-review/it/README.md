# 静态原型检查与评审状态

日期：2026-11-10。范围：隔离demo与Task文档，不修改产品代码、不实现后台。

静态完整性和浏览器检查已通过；共同设计评审仍为PENDING。原型检查通过不表示144项Jira业务要求已完成。

## 检查环境与证据

- 文档与静态页面在远程鲲鹏开发目录 `/opt/prod/s10/v2.2.3` 生成和检查；只读产品基线 `4aa01440be38fc3a2e883a597297e05a2be4a1c7`。
- 浏览器检查使用远程产出文件的本地一致副本，通过 `file://` 离线打开；Chrome 156.0.8078.79，Playwright。没有通过部署容器验收。
- [静态完整性结果](static-verification.json)：37个业务视图、39个HTML、13个Story、147个Task；144项Jira唯一对应，95项有界面、49项非界面；内部链接可解析、原验收条件保留、无后台网络客户端。
- [浏览器结果](browser/browser-verification.json)：17组检查通过；未观察到控制台异常、失败HTTP资源或后台/外部网络请求。
- 全部39页在1366×768与768×768窗口检查加载和全页横向溢出；另检查8个代表页面在390×844窗口的布局。宽表和阶段导航保留区域内横向滚动。
- Chrome95：兼容性静态扫描PASS；**Chrome95实际运行NOT_RUN**，不能用Chrome156的结果代替。

## 已走查行为

1. 144项检索、Jira/Task关联与单项跳转到对应页面。
2. 文件维护必填校验、待审批反馈、Escape关闭和焦点返回。
3. 填报设计新增及修改字段、任务下发、金额小数填写及提交示例。
4. 12类图形加工算子及其专用字段、配置保存、节点切换后保留与预览。
5. 生命周期审批反馈，数据量以行计且与资产数量分开。
6. API四种类型和JSON/XML/CSV响应样例。
7. 大屏交互配置、组件显隐及详情页切换。
8. Word、Excel、PDF本地样例下载及文件格式签名。
9. 加载、空数据、禁用、失败及重试、权限、成功反馈。
10. USBKey示例登录反馈、PIN清空；过程无后台请求。
11. 永久销毁与还原分别进入正确操作；永久销毁进入待审批。
12. 制度文件必选文件、错误扩展名提示、删除免选文件，以及DOC/DOCX/PDF固定样例下载。
13. 填报模板、文件选择、固定校验预览、错误行下载、换文件后重新校验和有效行草稿。
14. 只读禁止行内维护及算子修改；查看、预览及返回正常状态可用；URL直接进入只读同样适用。

## 代表截图

| 页面 | 桌面 | 窄屏 |
|---|---|---|
| 评审目录 | [1366](browser/index-1366.png) | [390](browser/index-390.png) |
| 文件接入 | [1366](browser/file-import-1366.png) | [390](browser/file-import-390.png) |
| 填报设计 | [1366](browser/fill-forms-1366.png) | 本次未单独截取 |
| 图形加工 | [1366](browser/model-editor-1366.png) | [390](browser/model-editor-390.png) |
| 生命周期 | [1366](browser/lifecycle-1366.png) | [390](browser/lifecycle-390.png) |
| 大屏编辑 | [1366](browser/screen-editor-1366.png) | [390](browser/screen-editor-390.png) |
| 报表导出 | [1366](browser/reports-1366.png) | [390](browser/reports-390.png) |
| 制度文件 | [1366](browser/standards-1366.png) | [390](browser/standards-390.png) |
| 填报汇总 | [1366](browser/fill-summary-1366.png) | [390](browser/fill-summary-390.png) |
| 制度文件维护抽屉 | 本次未单独截取 | [390](browser/document-drawer-390.png) |
| 填报导入错误行抽屉 | 本次未单独截取 | [390](browser/fill-import-drawer-390.png) |

## 复核入口

无需安装依赖，直接打开Feature下的 [demo/index.html](../features/F1-协议差距界面补齐与评审/demo/index.html) 即可评审。页面均为静态示例，刷新会重置交互状态。

自动检查脚本：[static-verify.py](static-verify.py)、[browser-smoke.mjs](browser-smoke.mjs)。静态脚本仅依赖Python3标准库，参数为仓库根目录；浏览器脚本需要现有Playwright和Chrome，默认解析本Feature的离线demo路径。

```sh
python3 worklog/v2.2.4/sprint-109-202611-protocol-ui-review/it/static-verify.py "$PWD"
node worklog/v2.2.4/sprint-109-202611-protocol-ui-review/it/browser-smoke.mjs
```

浏览器依赖不在本次原型中安装或打包。可用 `DTS_REVIEW_PLAYWRIGHT` 指向现有Playwright模块，`DTS_REVIEW_CHROME` 指向浏览器，`DTS_REVIEW_BASE` 指定demo地址，`DTS_REVIEW_EVIDENCE` 指定输出目录。默认截图输出在 `/tmp/dts-protocol-ui-browser`。

## 阶段边界

- 静态源码/原型检查：PASS；产品单测、集成、性能测试：NOT_RUN。
- 正式产品构建和交付包：N/A；容器部署：未执行。
- 真实DTS业务与客户验收：NOT_RUN；用户共同界面评审：PENDING。
- Task：原型工程T01/T02已完成；T03待共同评审。95个有界面事项仍IN_PROGRESS，49个非界面事项仍DRAFT；Feature保持IN_PROGRESS，Jira状态不变。

## Review 修订验证

本轮修复评审发现的5项静态设计和交互问题。修改在远程开发目录完成，浏览器使用与远程逐文件SHA-256一致的本地副本，通过file://运行。

- 新增用例先在旧稿失败：文件维护缺少“选择文件”控件。修订后17组检查通过，19张截图已归档。
- GitNexus原产品索引未收录这批原型，使用远程临时原型脚本索引做影响分析；单符号均LOW，累计2个脚本、9个符号、3条原型流程，风险MEDIUM，无产品执行流程纳入本次变更。
- [修订验证及受测文件SHA-256](review-fix-verification.json)记录了受测文件；144项原始业务验收条件和任务状态未改，Feature仍等待共同评审。
- 文件选择只展示元信息，校验预览使用明确标注的固定示例；真实解析、内容校验、保存及权限处理仍待正式实现。
- DOC样例由既有静态DOCX样例转换，使用LibreOffice MS Word 97过滤器；DOC、DOCX、PDF下载均验证格式签名，不能据此认定产品导出或Office兼容验收通过。
