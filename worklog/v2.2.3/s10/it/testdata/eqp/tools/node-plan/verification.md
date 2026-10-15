# 离线节点计划转换工具验收记录

日期：2026-10-15。范围：本目录独立工具及上一级的单文件 HTML 交付物。

## 源码与测试

入口：`node --test --experimental-test-coverage worklog/v2.2.3/s10/202610/offline-node-plan/converter.test.cjs`。

- 12 项测试全部通过。转换核心 `converter.js` 行覆盖率 98.99%、分支覆盖率 93.53%、函数覆盖率 100%；第三方库不计入业务代码覆盖率。
- 真实输入 `../test/原始信息表.xlsx`：20 个设备行、83 条导入记录、57 个双空节点跳过、1 条待核对记录。
- 按设备编号及节点名称逐项对照原始 CSV，所有计划及实际日期一致；输出序号连续，名称来自客户填写的宽表。
- 覆盖上级自身节点、仅实际完成日期、编号前导零、空名称、月份取月末、闰年、1900/1904 日期系统、重复执行不追加、空表、非法日期、重复/缺失编号、公式/错误单元格、数据区合并、额外列、格式和文件大小限制。
- `node --check` 检查业务脚本、构建脚本及测试脚本通过；浏览器脚本和内嵌库通过 ECMAScript 2021 语法解析。
- GitNexus 暂存范围检查为 low；变更范围只在新增工具目录，未识别到受影响的已索引执行流程。浏览器检查函数和测试数据准备函数的上游影响检查均为 LOW。

## 正式构建与交付

入口：`node worklog/v2.2.3/s10/202610/offline-node-plan/build.cjs /tmp/node-plan-release/项目节点计划转换.html`。

- 构建入口要求 `v2.2.3` 分支及干净工作区；已验证未提交改动时拒绝正式打包，且不创建交付 HTML。
- 单文件内嵌 SheetJS CE 0.20.3、业务脚本、样式及完整 Apache 2.0 许可，无外部资源依赖。
- CSP 限制禁止网络连接及动态脚本执行，只允许已计算 SHA256 的内联脚本和样式。
- 正式文件和 `.manifest.json` 位于上一级目录；清单记录实际构建源码提交 SHA、HTML 校验和、字节数和依赖版本。正式构建 HTML 与通过浏览器验收的临时预览逐字节一致。

## 浏览器真实操作与文件验收

使用 Playwright Core 1.52.0，在断网浏览器中通过 `file://` 打开单文件 HTML，未启动 Web 服务。

| 环境 | 结果 |
|---|---|
| Chromium 95.0.4638.0（Linux x64），1366×768 / 375×812 | 全部操作通过；外部请求 0，页面及控制台错误 0 |
| Chrome 154.0.8037.97，1366×768 / 375×812 | 全部操作通过；外部请求 0，页面及控制台错误 0 |
| Chromium 97.0.4666.0，1366×768 / 375×812 | 全部操作通过；外部请求 0，页面及控制台错误 0 |

操作包括选择真实 Excel、显示数量和异常、预览、下载 83 条记录、错误扩展名清除旧结果、非法日期阻止下载、含 HTML 的文件名和设备名称作为普通文字显示、月份取月末、取消选择清除结果。下载文件只有目标 sheet，没有公式、宏或外部链接。原输入文件未修改。

2026-10-15 补充 Chrome 95 内核实测：使用 Google 官方快照 `Linux_x64/920005`，以浏览器实际版本输出 `95.0.4638.0` 确认版本，未伪装 User-Agent。通过 `file://` 打开已经交付的 HTML，在断网状态完成全流程。下载 Excel 的 83 个节点及所有计划/实际日期再由 Python 标准库独立解析 OOXML，与原始 CSV 逐项匹配。桌面及窄屏截图检查通过，无空白页、控件重叠或页面横向溢出；窄屏预览表在自身容器内横向滚动。

证据：[浏览器报告](chrome95-evidence/browser-report.json)、[1366×768 页面截图](chrome95-evidence/desktop.png)、[375×812 页面截图](chrome95-evidence/mobile.png)。报告记录浏览器实际版本、官方浏览器包来源及 SHA256、被测 Git 提交和 HTML SHA256。被测文件校验和为 `45ce5aaf23291e9fb0f8af0492b89be9fbee6e5ec1c4b8e6d2b90c5035d3ad50`，与原正式交付清单一致。本次仅补充验收证据，不改动 HTML 或转换代码，不重新打包。

复跑 Chrome 95 验收时，将 `NODE_PLAN_CHROME` 指向实际 95 版本浏览器：

```sh
NODE_PATH=/tmp/s10-node-plan-qa/node_modules NODE_PLAN_CHROME=/tmp/s10-node-plan-qa/chromium95-920005/chrome-linux/chrome node worklog/v2.2.3/s10/202610/offline-node-plan/browser-smoke.cjs worklog/v2.2.3/s10/202610/项目节点计划转换.html /tmp/s10-node-plan-qa/evidence-real-chrome95
```

使用 Python 标准库独立解析下载文件的 OOXML，83 个节点及日期与 CSV 完全一致。LibreOffice 24.2 原生打开并重新保存后，84 行（含表头）、6 列的全部值及空日期一致。

浏览器操作证据生成在运行 `browser-smoke.cjs` 时指定的目录，包含桌面/窄屏截图、下载 Excel 和 `browser-report.json`。复跑示例（Playwright 依赖只用于研发验收，现场无需安装）：

```sh
NODE_PATH=/tmp/s10-node-plan-qa/node_modules node worklog/v2.2.3/s10/202610/offline-node-plan/browser-smoke.cjs /tmp/node-plan-release/项目节点计划转换.html /tmp/node-plan-release/evidence
```

## 执行边界

- 平台正式构建包、镜像及容器部署：本次不涉及，未执行。
- 平台实际导入和模型运行：本次未执行。
- 客户现场 WPS 保存文件及客户机器上的浏览器实机验收：未执行。已完成 Linux x64 环境下 Chromium 95.0.4638.0 内核的真实离线浏览器验收。
