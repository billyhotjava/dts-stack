# F2：专利ZIP导入时主题域为空（2026-11-01）

## 结论与处理

用户截图中的两条主题域均为“草稿”（DRAFT）。逆向导入只请求CURRENT主题域，再按所选数据集市ID筛选；模型保存时的后端引用校验也要求CURRENT且集市匹配。创建成功和确认发布是两个操作，因此该现象不是ZIP丢失主题域，也不是把草稿放入选项就能正确解决。

外部Chrome实测期间，现场两条主题域已由其他操作变为CURRENT（2026-11-01 17:04:32、17:04:40，Asia/Shanghai）。本会话只读主题域，没有确认、修改或退役这两条记录。

在现有部署中重新识别最新专利ZIP，选择项目管理数据集市后，主题域列表同时出现“专利主题域”和“项目管理进度主题域”；选择专利主题域，应用表行也继承同一ID。此步骤已实测，不依赖新提示代码部署。

当前操作方法：
1. 在“数仓规划→主题域”中打开草稿记录的“编辑”，点击“确认发布”。
2. 重新进入逆向建模并识别ZIP，先选所属数据集市，再选对应主题域。当前页面已读过的旧候选列表不会因另一页面确认而自动更新。
3. 保存主题域仍是草稿时不会进入可选项；不同集市和已退役记录也不应混入选择。

## 程序补充

- 整包主题域选择区区分“尚未选择数据集市”和“所选集市无已确认主题域”。
- 整包及逐模型设置在没有已确认候选时给出草稿确认说明，并提供新窗口打开的“主题域管理”链接；返回后重新进入导入以更新候选。
- 复用同一帮助组件，保留原选项筛选和后端校验；不自动发布、不更改集市归属、不修改ZIP或数据库结构。
- 本次是既有流程的说明/维护入口补充，不代表S3–S5工作区重构、ODS迁移或任一完整Story已完成。ODS22、DM24及前轮UI88结果不回填。

## 版本与验证

开发与测试位置：116.204.84.99:/opt/prod/s10/v2.2.3，分支v2.2.3。
初始源码HEAD为c83f64eebcd5657bdef0b410864ced13805c36fd。

| 阶段 | 结果与证据 |
|---|---|
| RED检查点 | 5fa62b4cd7d1012e5ab9d89321faf273397ed816；新增3个组件用例，实际运行2失败/1通过，失败是缺少空态原因/维护引导；[RED日志](red.txt) |
| GREEN修复 | 4d0c0e048595326492bead3cb4f4bd666cfca354；相关5个测试文件共19项通过；[GREEN摘要](green.txt) |
| 前端静态生产编译 | 干净工作区4d0c0e048；复用仓库package.json的build脚本，在Node20.17.0 Alpine ARM64容器内npm run build，LEGACY_BROWSER_BUILD=1；TypeScript+Vite退出0，Vite 1分52秒；[构建记录](build.json) |
| 当前部署页面 | 外部有界面Google Chrome156；上传并识别指定ZIP，验证列表/所选值/应用表继承；[服务端候选](live-confirmed-subject-response.json)、[选择结果](live-import-subject-selected.json)、[截图](live-subject-selected.png) |
| 正式应用镜像/交付包 | 未构建；静态编译验证不等于DTS镜像或离线交付包 |
| 容器部署/新提示页面验收 | 未执行；当前运行容器和源码修复是不同版本，见[runtime.json](runtime.json) |
| Chrome95/HTTP/离线产品验收 | 未执行；legacy静态构建和Chrome156不代替实际Chrome95验收 |

用包：worklog/v2.2.3/s10/it/patent/models/patent-dbt-model-20261101-r2-integrated.zip，
SHA256为3ab204f059685db59868b54a763dd1f5561455fc7df9cb18098bccb6719c1841。ZIP未修改。

本次只做包识别及主题域选择，没有生成模型预览、应用导入或构建ODS/下游表；不能据此声称整包导入/构建通过。识别还报告应用表缺少消费场景，本轮没有修改该独立信息。

## 影响范围与检查

编辑前已执行GitNexus upstream impact：ReverseImportBatchSettings直接调用方为ConfirmStep，ImportSemanticsTable直接调用方为ConfirmStep和其测试render；两者均LOW、同属ReverseModelingPage流程。初始索引落后7提交，先按要求重新analyze后再分析；重新索引生成的AGENTS/CLAUDE文案已撤销，仅保留代码所需改动。

GREEN提交前detect-changes退出0：3文件、5个已索引符号、0受影响流程，LOW；新增帮助函数需结合明确文件diff核对，不能将0流程视作绝对无影响。未修改其他程序符号，未改菜单/权限/模型导入执行链。后端hasCurrentSubjectDomain仍要求主题域和集市一致且status=CURRENT。

Biome已执行；宿主机glibc不兼容时使用已有glibc运行镜像执行同一格式器，恢复格式器对未修改旧代码的无关排版。正式静态编译用已有Node20镜像，在断网容器内完成，没有从网络补装依赖。构建包/镜像命名配置及部署目录未变更。

源码/测试及静态编译已验证；正式镜像、容器升级和新提示的真实页面验收保持未执行。操作和版本信息见[verification.json](verification.json)。
