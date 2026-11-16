# F1 ETL / ELT 静态界面补齐验证（2026-11-14）

本批在开发服务器 `116.204.84.99:/opt/prod/s10/v2.2.4` 的 `v2.2.4` 工作区修改 F1 Demo。Git 基线为 `4cabec8b7ba5b37995a712464e867fe1fda2d385`，存在其他会话的未提交变更；浏览器使用从远程同步的静态副本，受测文件逐项 SHA-256 见 [验证清单](etl-ui-verification-20261114.json)。本记录只评价本批静态 UI。

## 页面与交互

[入口与走查步骤](../features/F1-协议差距界面补齐与评审/demo/ETL-ELT-界面走查.md)。保留三个修改页面原有 62 个平台菜单，导航目标、层级与顺序逐项比较通过，没有新增 HTML 页面或生产菜单。

- 图形加工：12 类算子的表单、应用与当前节点结果；稳定去重、合并去重/保留全部、首次匹配多分支拆分、空值排序、关联和聚合、批次计划。显示输入/输出/排除量及分支结果，未应用修改清除旧结果，错误不冒充零条成功。
- 脚本：JSON 参数、环境匹配、超时预算；运行固定保存版本与参数，分别展开成功/失败/超时/取消/服务不可用场景；未保存内容不参与本次示例。旧补充页不再依据脚本中的异常关键字推断结果。
- ELT 控制台：保留原总览，增加独立场景区；最近尝试与已提交批次分开，零行与未知分开，结构部署、加工、质量和资产分别展示。
- 本批只修改 Demo、专项测试和说明。没有为静态样例实现后台引擎，没有更改 F1/F2/F3 产品任务状态。

## 已执行验证

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| 远程 JavaScript 语法与文件行数 | PASS；4 个本批 JS，均低于 800 行 | [静态检查](etl-ui-static-20261114.json) |
| 三个修改 HTML 的原菜单逐项比较 | PASS；每页 62 个平台菜单，顺序和目标一致 | 同上 |
| Chrome 156.0.8078.79 | PASS；18 组专项；1366×768、390×844 | [JSON](etl-ui-browser/chrome156/etl-ui-verification.json) |
| Chromium 95.0.4638.0 | PASS；18 组专项；1366×768、390×844 | [JSON](etl-ui-browser/chromium95/etl-ui-verification.json) |
| 原开发运维专项 | PASS；Chrome 156 / Chromium 95 各 21 组 | [Chrome156](etl-ui-browser/regressions/development156.json)、[Chromium95](etl-ui-browser/regressions/development95.json) |
| 三页桌面和窄屏截图 | 已人工检查；表格在区块内横向滚动，页面不横向溢出 | [算子](etl-ui-browser/chromium95/operator-1366.png)、[脚本](etl-ui-browser/chromium95/script-1366.png)、[ELT](etl-ui-browser/chromium95/elt-1366.png)、[窄屏](etl-ui-browser/chromium95/operator-390.png) |

18 组专项检查包括：12 算子可预览；转换数值随配置变化；未应用修改失效；并列更新时间的去重稳定保留；合并 4/3 条；拆分 1+3+2=6；正常零行/错误区分；空值排序；关联/聚合/批次；设计检查与保存只读；宿主切步恢复；参数校验；脚本版本/环境/参数固定；五类结果；只读；旧脚本入口；接入场景；菜单与响应布局。两种浏览器均无控制台错误、404 或业务后台请求。

## 整站检查的未通过项

本批没有将整站回归记为通过，也没有更新审计哈希来绕过失败：

| 检查 | 观察到的失败 | 范围 |
| --- | --- | --- |
| `static-verify.py` / `navigation-verify.py` | 导航快照记录的 `AssetLifecycleWorkbenchDrawer.tsx` SHA 与当前产品源码不一致，需要重新核查该页面 | 本批未修改该产品文件或导航快照 |
| `browser-smoke.mjs` | 制度文件页由只读恢复正常后，“维护申请”仍禁用；本批算子原预览弹窗及 12 类字段场景已通过 | 全站旧回归未通过，保留具体失败 |
| `modeling-smoke.mjs` | 最新同步快照中旧 `delivery-wait/build` 动作不存在；前 10 组及宿主算子切步恢复通过 | 并行模型生命周期改版后的旧场景需对齐；早期 Chrome156 曾通过20组，不作为最新快照的全套通过依据 |
| `implementation-smoke.mjs` | 旧 `delivery-result/ready` 动作不存在 | 同上；不为旧测试恢复已被改版替换的动作 |

本批没有改写其他会话的模型生命周期实现或旧测试来获取通过。最终整站验收应在并行修改收敛后统一执行。

## 图谱与执行边界

编辑前针对 `showOperator`、`runSample` 运行上游 impact，均为 LOW，各解析到 1 个直接文件调用者，无产品执行流程。新增节点预览继续分析后，UI 预览与样例处理分别解析到 5/7 个上游节点，LOW，涉及本地预览和配置校验流程。开发中心 `D.scripts` / `D.elt` 的对象属性未由索引解析，结果为 UNKNOWN；另按文本核对 `development.js` 渲染分发及 `development-ops.js` 的脚本动作，不能将零调用数当作无影响。

图谱证据来自隔离的 Demo JavaScript 索引，不是全仓图谱通过；没有执行 Git 提交。本轮未执行产品构建、正式打包、容器部署、真实 SQL/DDL/Python/Spark、客户现场 Chrome95 或业务数据验收，均为 NOT_RUN。

## 复现

从 F1 目录用静态服务器提供 `demo`，运行 [etl-ui-smoke.mjs](etl-ui-smoke.mjs)：

```sh
DTS_REVIEW_BASE=http://127.0.0.1:8765/demo \
DTS_REVIEW_PLAYWRIGHT=/path/to/playwright-core \
DTS_REVIEW_CHROME=/path/to/chrome \
DTS_REVIEW_EVIDENCE=/tmp/s109-etl-ui \
node worklog/v2.2.4/sprint-109-202611-protocol-ui-review/it/etl-ui-smoke.mjs
```

Chromium95 使用隔离的 `playwright-core 1.40.1`，不向页面注入现代 API 补丁。仅浏览器静态验证可使用本机同步副本；开发修改与构建仍遵守远程目录边界。
