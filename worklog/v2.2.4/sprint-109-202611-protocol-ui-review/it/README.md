# 静态原型检查与评审状态

日期：2026-11-11。范围：隔离demo与Task文档，不修改产品代码、不实现后台。

既有39页、20组静态原型检查曾通过；用户明确完整界面交付约束后，完整菜单和页面覆盖仍为GAP，共同设计评审为PENDING。原型检查通过不表示144项Jira业务要求已完成。

## 检查环境与证据

- 本轮文档、静态原型及检查统一在远程鲲鹏开发目录 `/opt/prod/s10/v2.2.4`、分支 `v2.2.4` 完善；产品源码基线仍为 `4aa01440be38fc3a2e883a597297e05a2be4a1c7`。
- 浏览器检查使用远程产出文件的本地一致副本，通过 `file://` 离线打开；Chrome 156.0.8078.79，Playwright。没有通过部署容器验收。
- [静态完整性结果](static-verification.json)：37个业务视图、39个HTML、13个Story、147个Task；144项Jira唯一对应，95项有界面、49项非界面；内部链接可解析、原验收条件保留、无后台网络客户端。
- [浏览器结果](browser/browser-verification.json)：20组检查通过；未观察到控制台异常、失败HTTP资源或后台/外部网络请求。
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
- Task：完整UI约束明确后，原型工程T01/T02恢复IN_PROGRESS，补齐基线和整体原型；T03待共同评审。95个有界面事项仍IN_PROGRESS，49个非界面事项仍DRAFT；Feature保持IN_PROGRESS，Jira状态不变。

## Review 修订验证

前轮5项静态设计和交互修复已进入 `ba210835d`。本轮进一步核对37页菜单归属、嵌入模型三步、明确提案和编码准备条件。修改在远程 v2.2.4 开发目录完成，浏览器使用与远程逐文件SHA-256一致的本地副本，通过file://运行。

- 当前20组检查通过，19张截图归档；新增三步走查、37页菜单归属检查。前轮新增文件控件的失败重现属于17组历史记录。
- GitNexus原产品索引未收录这批原型，使用远程临时原型脚本索引做影响分析；单符号均LOW，累计2个脚本、9个符号、3条原型流程，风险MEDIUM，无产品执行流程纳入本次变更。
- [修订验证及受测文件SHA-256](review-fix-verification.json)记录当前受测文件和目录；[17组历史采集记录](history/review-fix-verification-17-groups-v223.json)保留原目录事实。144项原始业务验收条件和任务状态未改，Feature仍等待共同评审。
- 文件选择只展示元信息，校验预览使用明确标注的固定示例；真实解析、内容校验、保存及权限处理仍待正式实现。
- DOC样例由既有静态DOCX样例转换，使用LibreOffice MS Word 97过滤器；DOC、DOCX、PDF下载均验证格式签名，不能据此认定产品导出或Office兼容验收通过。

## 本轮入口、目录与交付复核

- [37页入口与流程复核](../features/F1-协议差距界面补齐与评审/assets/page-navigation-audit.md)逐项记录宿主菜单、页内视图或新增提案、现有路由、组件及源码校验和。管理端、登录和顶栏入口单独标识。
- 模型列表可进入同一模型的“模型设计→加工配置→构建”，切换步骤保留已应用配置；构建步骤明确为未执行。窄屏算子和配置字段已走查。
- 静态检查默认只读，不再改写受版本控制的结果文件；需要保存报告时显式追加 `--write-report`。入口检查命令为 `python3 it/navigation-verify.py <仓库根目录>`，报告路径使用仓库相对路径。
- 95项界面Task仍为设计评审；正式开发前须分别补齐业务规则、具体字段、接口输入输出、权限审批、关键失败用例与责任人。局部走查不能替代全部需求验收。
- 冻结目录中的旧副本已按252个文件校验和归档移出，文件均有v2.2.4对应路径；原始副本完整保留，可恢复，归档位置见修订验证JSON。
- 本轮只提交本Sprint及根目录开发规则；ERP与PJM未提交修改保留。正式产品构建、容器部署、Jira在线状态与真实DTS业务验收未执行；Chrome95仍未实测，Feature保持共同评审PENDING。

复核报告以文件SHA-256标识本轮受测内容，采集基线为提交前的父提交；最终提交号由本次Git提交和远端核验给出，不将父提交误称为本轮交付提交。

## 完整界面约束更新后的检查边界

此前20组检查对应 `01938df52` 中的受测快照，仍是局部静态行为证据。`review-fix-verification.json` 中的文件哈希也对应该历史快照；本次文档更新后不能将其解释成当前文档及完整UI均已通过。

当前完整UI覆盖仍为GAP：数仓规划五个现有入口及完整内容已在本轮恢复，其他模块的完整导航和页面尚待补齐。后续按完整菜单、全部原有页面与功能区、增量补充和最终整体效果重新建立基线并验证。在此之前，文件数、144项需求映射和局部浏览器通过均不代表完整界面交付完成。

## 2026-11-11 数仓规划完善验证

本轮只完善数仓规划模块及全部业务侧栏中的数仓规划分组。结构、字段、原有维护动作和状态来自现有源码；其他模块仍需全量基线，不宣称全站已完成。

- [数仓规划专项脚本](planning-smoke.mjs)：13组通过，覆盖五入口、默认及PG直达、分类范围、搜索排序分页、新建编辑删除、下级引用反馈、业务过程停用、内置分层只读、自定义分层派生与编码不复用、集市确认发布和退役、集市内主题维护、主题域归属、未保存退出、权限状态和窄屏操作。
- 原 [browser-smoke.mjs](browser-smoke.mjs) 20组重新通过。39个HTML文件不变，新增4个数仓规划URL视图，合计41个业务视图。新增专项在1366、768、390宽度检查5个视图，归档10张截图。
- [本轮验证与受测文件哈希](planning-verification.json)、[专项浏览器结果](planning-browser/planning-verification.json)、[本轮原回归结果](planning-browser/regression-verification.json)。旧 `browser/` 和 `review-fix-verification.json` 继续作为历史快照，不替代本轮证据。
- 源码及静态检查PASS；Chrome95实际运行NOT_RUN；正式产品测试、构建、部署、Jira在线核验和客户业务验收均未执行，共同设计评审PENDING。

```sh
node worklog/v2.2.4/sprint-109-202611-protocol-ui-review/it/planning-smoke.mjs
```

浏览器依赖沿用前述环境变量和已有安装。截图检查发现并修正了分类表按钮换行及窄屏分层分组标题位置；宽表仍在表格区域内滚动，不造成页面横向溢出。

## 本批数据集成完善验证

远程鲲鹏v2.2.4产出静态文件，本地一致副本用Chrome156通过file://验证。[数据集成专项](integration-smoke.mjs)18组、数仓规划13组和原回归20组通过；全部8个菜单页面在1366、768、390宽度检查，主页面截图16张，另有2张窄屏表单/映射截图。静态检查继续保留144项唯一映射和原验收条件。源码RowActions固定操作列，驱动校验/启用/禁用保持源码中的禁用原因；文件任务样例已校正为全量方式。

证据：[本轮受测文件哈希与范围](integration-verification.json)、[18组专项结果](integration-browser/integration-verification.json)、[本轮20组回归](integration-browser/regression-verification.json)、[本轮数仓规划回归](integration-browser/planning-regression.json)。此前 `browser/`、`planning-browser/` 和对应修订JSON继续作为历史快照；不能将旧哈希当作当前全站验收证据。

```sh
node worklog/v2.2.4/sprint-109-202611-protocol-ui-review/it/integration-smoke.mjs
```

专项覆盖列表筛选排序分页、三类入口和三步向导、返回保留输入、API相对路径与预览失效、文件重选与映射、重建确认、模型归档、任务等待及删除只读、动态连接表单、JSON失败反馈、凭据不回显、默认数据湖保护、连接器缺驱动限制、未开放驱动动作以及只读状态。全量UI覆盖仍为GAP；真实页面对照、Chrome95实测、产品测试、正式构建、部署和客户验收未执行，共同设计评审PENDING。

## 数据建模与旧内核补充验证（2026-11-11）

- 新增 19 个正式建模入口，完整宿主页面与本轮补充内容一起走查；27 项关联 Task 已替换为具体步骤，原验收文字保持不变。
- Chrome 156.0.8078.79：建模 20、接入 18、规划 13、原有回归 20 组通过。Chromium 95.0.4638.0：相同四组脚本分别 20/18/13/20 组通过。没有业务后台请求或控制台异常。
- 已修正检查发现的动态按钮 ARIA 状态、加工步骤配置丢失和窄屏模型列表溢出。
- 官方 Chromium 95 快照使用隔离的 playwright-core 1.40.1 驱动；新版驱动调用旧浏览器没有的 checkVisibility，因此不用于该旧内核运行。没有给页面加入该 API 补丁。
- [总报告、受测文件校验和与阶段边界](modeling-verification.json)，[Chrome 156 详情](modeling-browser/modeling-verification.json)，[Chromium 95 详情](modeling-browser/chromium95/modeling-verification.json)。截图同目录。
- Chromium 95 验证补充旧内核证据，客户现场特定 Chrome 95 构建仍为 NOT_RUN。真实页面逐项比对、共同评审、后台、正式构建和部署均未完成。
- 历史规划和接入总报告保留其当时文件校验和；共同文件本批变化，以本次总报告为最新静态验证记录。

GitNexus 提交前检查：索引更新后，显式指定 `--branch v2.2.4` 的 staged 检查通过，118 个文件、90 个符号、0 个受影响执行流程，LOW。未指定分支的首次调用退出139，未将该失败调用当成通过。Git 暂存路径与70份受测输入校验和也已核对。

## 开发与运维完整静态基线（2026-11-11）

- 六个正式菜单：脚本开发、即席查询、运行概览、实例监控、告警记录、补数管理；五个已有内页：日志、事件、审计证据链、发布治理、ELT控制台。没有新增产品菜单或修改产品源码。
- SQL IDE按源码默认V2复核，保留旧版开启/未启用两个实际配置分支。脚本按最新已保存版本演示运行，保存查询/历史恢复保留数据源；模型运行失败不改变发布版本和构建修订。
- 本批Chrome 156.0.8078.79、Chromium 95.0.4638.0分别通过：开发运维21、建模20、接入18、规划13、原回归20组，共各92组。结果表在三宽度检查滚动、分页和表头；XLSX为真实OOXML结构的12行固定样例。
- 21组脚本启动时移除旧报告，只在全部通过后写出新报告。导出菜单检查已收窄，不把评审辅助工具误作导出菜单。
- [总报告与全部受测输入校验和](development-verification.json)，[Chrome156专项报告](development-browser/development-verification.json)，[Chromium95专项报告](development-browser/chromium95/development-verification.json)；截图和其他模块回归报告在同目录。
- Chromium95使用此前官方快照与独立playwright-core 1.40.1，不向产品加入兼容补丁。客户现场特定Chrome95构建仍未实测，完整UI其余模块仍为GAP，共同评审和真实业务验收仍未完成。
- 本次总报告接替旧建模总报告作为最新静态内容校验记录，历史记录保留当时受测文件哈希。构建、交付包、部署均未执行。

## 资产治理与血缘完整静态基线（2026-11-11）

- 本批9个正式菜单和3个已有内页；累计47/62个平台正式菜单，42个HTML文件、40个业务HTML、89个主评审URL。原37个补充页、95个界面事项及49个非界面事项不变，Feature保持IN_PROGRESS。
- 资产概览、目录、元数据治理、数据表七页签、生命周期、业务标签、结构采集和标准包三步导入/整包回滚均有具体走查；8个Task补充各自步骤，原验收文字保留。
- 血缘父入口和5个子页保留影响统计、分层、节点/关系、图谱、字段关系、来源同步及快照对比。当前样例缺少ODS证据，明确提示，不补造关系；时间筛选与快照不作为真实历史结果。
- 修复工具箱、资产详情及运维观测中不存在的lineage.html链接；静态验证增加脚本生成的字面量页面链接文件检查。元数据嵌入区保留送审动作，并传递只读状态；文件上传在390宽度内收敛。
- Chrome156.0.8078.79与Chromium95.0.4638.0：治理30、建模20、开发运维21、接入18、规划13、原回归20组，各122组全部通过；没有后台请求或控制台异常。
- [最新总报告及受测文件校验和](governance-verification.json)、[Chrome156专项报告](governance-browser/governance-verification.json)、[Chromium95专项报告](governance-browser/chromium95/governance-verification.json)。截图与各模块回归JSON在同目录。
- ZIP/CSV为明确标记的静态评审样例，未解析用户文件。未进行真实采集、定密、授权、审批、销毁、迁移、标准导入、后台测试、正式构建、交付包或部署；客户现场特定Chrome95和共同评审仍NOT_RUN。
- GitNexus通用名check曾返回CRITICAL（1个直接引用、12个流程、206个上游项）。本批保留建模测试helper与产品代码，通过治理专项添加跨模块入口用例；提交前另记录detect-changes真实运行结果，不将工具崩溃作为通过。

## 权限与分级分类完整静态基线（2026-11-11）

- 两个正式菜单与三个已有内页；平台正式菜单累计49/62，40个业务HTML、2个评审HTML、94个主评审URL。完整UI仍GAP，剩余13个正式菜单、管理端、公共页面和已记录关联流程继续。
- 严格策略由数据管理员代申请，普通员工不能自助申请；有效期1～180天，关闭深链申请清理参数。宽松策略、读取失败与加载中分别呈现。
- 八类操作矩阵审批前不生效，不能自批；他人申请批准后配置与申请调整值同步，待审批记录按当前范围更新。脱敏候选跳过已有规则，映射冲突阻止保存。没有执行真实权限、扫描、脱敏、备份或恢复。
- 授权查询输入框name由id改为assetId，避免遮蔽HTMLFormElement.id导致提交未被识别。提案标记放在补充内容区，原回归按宿主菜单核对，不把提案挂成生产侧栏菜单。
- Chrome156.0.8078.79及Chromium95.0.4638.0：权限21、治理30、建模20、开发运维21、接入18、规划13、原回归20组，各143组全部通过。三个宽度及代申请、映射、脱敏、授权四类390宽度抽屉布局和关闭均通过，CSV头部已核对，无后台请求或控制台异常。
- [最新总报告与受测文件校验和](security-verification.json)、[Chrome156专项报告](security-browser/security-verification.json)、[Chromium95专项报告](security-browser/chromium95/security-verification.json)。截图、CSV下载样例及六个模块的回归JSON在同目录。
- 6个Task已补具体走查步骤，原验收文字保留，原Jira与Feature没有关闭。客户现场特定Chrome95、共同评审、后台测试、正式构建、交付包、部署及真实业务验收仍未执行。

## 质量中心完整静态基线（2026-11-11）

- 质量管控、质量报告两个正式菜单及17个已有内页；七个工作台入口、大盘并排趋势/排行和报告全宽结构按源码恢复。平台正式菜单累计51/62，共113个主评审URL，40个业务HTML加2个评审页。
- 批量创建发布、去噪、通知订阅、报告模板及定时发送、SQL修复/清洗按源码保留暂未开放；三个原补充稿放回宿主，新增要求保留提案标记。标准变更自动同步、真实预警到达、复检和责任人派发回填未执行。
- 规则版本与历史定义保留，执行条件为启用/已发布/绑定资产。SQL校验和试跑明确为固定评审反馈，不解析或执行任意输入；无精确统计不显示通过率或质量分，样本读取失败不抹去确认违规。
- 问题单按运行创建，查询失败禁用创建；认领、意见、解决、关闭分开。即时报告保留资产与7/30/90天选择，预览保留上下文；Excel下载为固定XLSX示例，不随筛选变化。
- Chrome156.0.8078.79与Chromium95.0.4638.0：质量26、权限21、治理30、建模20、开发运维21、接入18、规划13、原回归20，各169组全部通过；19页三个宽度和390模板抽屉通过，无后台请求及控制台异常。XLSX可解包、XML均可解析、固定范围与免责声明已核对。
- [最新总报告与受测文件校验和](quality-verification.json)、[Chrome156专项报告](quality-browser/quality-verification.json)、[Chromium95专项报告](quality-browser/chromium95/quality-verification.json)。截图、Excel样例和七个模块的回归JSON在同目录。
- 4个Task已补具体步骤，原验收文字、状态与Jira不变。完整UI仍GAP，剩余服务分析8、工作台2、大屏1、管理端、公共页及已记录关联流程；客户现场Chrome95、共同评审、真实后台测试、正式构建、交付包、部署均未执行。

提交前GitNexus报CRITICAL、53条流程，原始结果与人工复核见[影响复核](quality-impact-check.txt)。实际暂存改动仅Sprint 109静态稿与测试，产品源码无引用；工具把静态aliases数组关联到不相符的产品导入/大屏流程，未将此检查宣称为自动通过。浏览器和静态验证结果独立记录。

## 数据服务四个菜单完整静态基线（2026-11-11）

- 数据API管理、资产数据产品、数据推送、共享交换四个正式菜单分别按源码恢复；资产产品卡片按原页面的两项统计、三种标记、部门/SLA/消费入口及成员指标预览呈现。数据推送菜单当前仍复用另一套数据产品/版本页面，保留现状，不擅自合并或发明推送任务。
- API测试分等待、读取失败与固定响应，不访问配置路径；启用、审计及数据推送的独立发布/下线未开放。新令牌仅一次展示无效占位值，关闭后不保留完整值；原API四类开放要求和三种格式留在宿主补充稿中。
- Chrome156.0.8078.79与Chromium95.0.4638.0：服务15、质量26、权限21、治理30、建模20、开发运维21、接入18、规划13、原回归20，各184组通过。四页三宽度和三类390抽屉、只读与未开放状态通过，无后台请求或控制台异常。
- [最新总报告与输入校验和](services-verification.json)、[Chrome156专项](services-browser/services-verification.json)、[Chromium95专项](services-browser/chromium95/services-verification.json)。截图和八套既有回归JSON在同目录。
- 5个API/交换Task已补具体走查，原验收及Jira状态不变；未执行真实发布、数据交换或有效令牌创建。平台正式菜单55/62、117个主评审URL，完整UI仍GAP；剩余BI分析4、工作台2、大屏1、管理端、公共页及已记录关联流程继续。

## BI数据集与治理分析核心静态基线（2026-11-11）

- 已发布DWS/ADS数据集目录、分析列表与两个编辑视图。数据集筛选与分页写入URL，创建带datasetId/version/checksum，缺失或不匹配拒绝进入。无单独条款的已有基线不误关联到资产或报表输出Jira。
- 字段/货架与图表/配置三栏；全选、HTML拖放、六种图表、配色与样式、20派生、50筛选、10排序及1～10000行数。派生表达式不执行，查询反馈明确固定；等待、空、截断、权限、超时、繁忙、失败和取消分开。
- 发布前保存当前草稿，范围至少选部门或角色、密级不降低、期限不在过去，目录异常不能绕过；范围变化清除通过资格。发布后只读，历史版本创建独立草稿，发布不自动授予导出权限。CSV/XLSX均标注固定范围，不随筛选或表达式变化。
- Chrome156.0.8078.79与Chromium95.0.4638.0各22组专项，加既有184组，各206组全部通过；三宽度及390发布抽屉、取消离开、固定XLSX归档/XML可解析和免责声明通过，无后台请求或控制台异常。
- [最新总报告与受测文件校验和](bi-core-verification.json)、[Chrome156专项](bi-core-browser/bi-core-verification.json)、[Chromium95专项](bi-core-browser/chromium95/bi-core-verification.json)。截图、CSV/XLSX和九套既有回归JSON在同目录。
- 平台正式菜单57/62、121个主评审URL；完整UI仍GAP。看板与门户2、工作台2、大屏1、其他既有BI内页/兼容路由、管理端、公共页及共享流程继续。产品源码、真实查询/发布/授权、正式构建、包、部署与客户验收未执行。

提交前GitNexus报CRITICAL、53条流程，原始结果与人工复核见[影响复核](bi-core-impact-check.txt)。实际暂存改动仅Sprint 109静态稿与测试，产品源码无引用；工具把测试脚本局部base地址关联到不相符的产品导入/大屏流程，未将此检查宣称为自动通过。浏览器和静态验证结果独立记录。

## 分析看板、数据门户与报表工厂完整静态基线（2026-11-11）

- 两个正式菜单及七个已有内页/兼容入口；完整三栏12列看板编辑、已发布分析库、50组件/20参数、拖动/缩放/替换、映射/范围筛选/联动、版本/发布/注册，以及多级门户编排与报表工厂。
- 发布先保存草稿，目录/范围/密级/有效期/依赖校验后等待注册；已发布只读、版本可创建独立草稿。门户只展示可用发布内容，不回落其他对象或草稿。报表保留已有HTML/Markdown，Word/Excel/PDF扩展继续待评审。
- 三个Task具体走查已补齐，144条原验收文字不变。三类原生宿主不再默认展开无关的数据集成菜单，由现有脚本展开当前菜单。
- Chrome156.0.8078.79和Chromium95.0.4638.0各33组专项，加既有206组，各239组通过；1366/768/390与390发布/门户编排抽屉、真实下载及全部旧回归通过，无后台请求或控制台异常。
- [最新报告与受测文件校验和](dashboard-verification.json)、[Chrome156专项](dashboard-browser/dashboard-verification.json)、[Chromium95专项](dashboard-browser/chromium95/dashboard-verification.json)；截图、HTML/MD样例和十套旧回归JSON在同目录。
- 平台正式菜单59/62、130个主评审URL；完整UI仍GAP。工作台2、大屏1、其他BI内页/兼容路由、管理端、公共页与共享流程继续。真实发布/注册/分享/报告生成分发、产品测试、正式构建/包/部署及客户验收未执行。

本批提交前GitNexus报CRITICAL、53条流程，原始结果及人工边界见[影响复核](dashboard-impact-check.txt)。工具把测试局部Node require关联到产品流程；没有产品源码变更或静态脚本被产品引用，未将自动影响检查记为通过。

## 工作台完整静态基线（2026-11-11）

- 我的概览、待办事项两个正式菜单，消费发布和首单两个现有内页。完整组件个性化、角色概览、发布大屏/资产入口、待办筛选排序与权限、八阶段交付/六分层/十组资料及现场主题状态。
- 两个示例账号配置独立、取消不保存；失败保留输入。无权链接标记禁用且键盘触发仍不能跳转。编号只表示待验证上下文，下载资料不包含业务验收通过或签认。
- PG-137/138/139具体步骤补齐，144条原验收文字不改。服务返回与消费入口已连接完整工作台；门户编排双栏补正占满桌面表单宽度。
- Chrome156.0.8078.79与Chromium95.0.4638.0各23组专项，加既有239组，各262组通过；1366/768/390及390组件和打印预览抽屉通过，无后台请求或控制台异常。
- [最新报告与受测输入校验和](workbench-verification.json)、[Chrome156专项](workbench-browser/workbench-verification.json)、[Chromium95专项](workbench-browser/chromium95/workbench-verification.json)。截图、固定资料JSON及十一套旧回归JSON在同目录。
- 平台正式菜单61/62、134个主评审URL；完整UI仍GAP。大屏、其他BI内页/兼容路由、管理端、公共页与共享流程继续；产品测试、真实偏好/身份/待办/通知/验收、正式构建/包/部署未执行。

## 数据大屏完整静态基线（2026-11-11）

- 种子单一“数据大屏”菜单、四个现有新建/设计/预览/导出内页；不新增“大屏管理”子菜单。完整列表、数据域、密级、三栏设计器、五属性页签、多页和版本/权限/导入流程。
- 94组件预设、68配置定义、1027字段、153条件字段与30内置模板来自已记录的源码定义；数据、复杂效果与插件使用固定示意，未执行真实数据源或组件效果验收。
- PG-050～056/130/131九个Task补齐具体步骤，144条原验收文字不改。门户与工作台共用当前页面的本地发布快照；发布后草稿可继续编辑，失败保留输入和旧版本。
- Chrome156.0.8078.79与Chromium95.0.4638.0各32组专项，加既有262组，各294组通过；1366/768/390、导入/变量/条件可见/合并/回滚、ZIP/PNG/PDF文件均通过，无后台请求或控制台异常。
- [最新报告与受测输入校验和](screens-verification.json)、[Chrome156专项](screens-browser/screens-verification.json)、[Chromium95专项](screens-browser/chromium95/screens-verification.json)、[源码定义检查](screens-source-verification.json)、[重新生成方式与许可证](screen-source-fixtures/README.md)。截图、固定下载样例及十二套既有回归JSON在同目录。
- 自动影响告警和人工范围核对保留在[screens-impact-check.txt](screens-impact-check.txt)，不将工具的CRITICAL或UNKNOWN改写为LOW或自动通过。
- 平台正式菜单62/62、139个主评审URL；完整UI仍GAP。其他BI内页/兼容路由、管理端、公共页与共享流程继续；产品测试、真实数据/锁/授权/发布/模板/合并/验收、正式构建/包/部署未执行。

## 2026-11-13 全量静态原型核查与回归修复

- 对照`v2.2.4`最新源码提交（`6a2b4ce6f`）逐项复核144个前端变更文件：确认平台62/62正式菜单与158个业务视图（含后续合入的BI语义6、BI目录9、增强分析工具3、项目驾驶舱1）路由及宿主菜单未变；在离线文件接入向导同步补齐`6374d61fc`新增的`replace/append`写入模式（替换本任务批次/追加保留历史文件，且与全量重建原表互斥），在`implementation-source-verify.py`对齐`fe7ef6b6b`建模单行页签分节契约。
- 修复`bi-extra-data.js`独立加载时对`window.DTS_PROJECT_BUDGET`的未保护引用；统一`orders`（`项目付款明细`）与`demo.dws_project_payment`在安全审批、漂移工单、增强分析工具及`bi-library`、`bi-semantic`、`screens`、`security`、`services`五套回归脚本中的场景样例名称与卡片计数。
- 对照技术协议原文补齐静态评审页展示细节：制度文件页补充九类数据管理制度与平台流程落地对照（2.3.1.1 / 2.3.2.1-2），元数据管理页补充四类标准元模型定义页签（2.3.2.4-4 / 2.4-成果1），生命周期页明确去重共享资产统计口径（PG-034）与`relaxed=true`放行门禁提示，并在`共同评审记录.md`新增R05/R06待确认项。
- 验证结果：8套静态/源码契约检查（`static-verify.py`、`navigation-verify.py`、`bi-cockpit-source-verify.mjs`、`bi-semantic-source-verify.mjs`、`implementation-source-verify.py`、`model-input-source-verify.py`、`model-relations-source-verify.py`、`screens-source-verify.mjs`）及全部32套Playwright浏览器专项脚本（Chrome 156，含修改项在Chromium 95.0.4638.0下复测）全部PASS。管理端其余三员菜单、平台独立公共页、客户现场Chrome95、产品测试、正式构建、部署与真实业务验收仍保持GAP / NOT_RUN。
