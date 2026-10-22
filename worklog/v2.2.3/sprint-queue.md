# v2.2.3 Sprint 队列

本文件是 v2.2.3 的 sprint 索引，2026-09-22 补建（此前缺失，导致 F12 等工作在 sprint 层不可见）。**各 sprint 的权威状态以其自身 README 为准**，本表只做索引与执行顺序；补建时按各 README 现有记载登记，未回溯重算历史统计。

## Sprint-102：数据质量自动化工作流闭环（202608）

**目录**：`worklog/v2.2.3/sprint-102-202608-data-quality-workflow-automation`
**时间盒**：2026-08-24 ～ 2026-09-11
**状态**：IN_PROGRESS
**目标**：把规则、运行策略、模型质量阶段、接入后验证、规则执行、问题处置和发布门禁收敛为同一条可追踪、可重试、可审计的数据质量工作流。

| Feature | 说明 |
|---|---|
| F0-交付基线与契约冻结 | G0 门槛 |
| F1-质量工作流账本与状态机 | 核心 |
| F2-运行策略与触发入口收敛 | |
| F3-建模与入湖事件接入 | |
| F4-重试问题与恢复闭环 | |
| F5-质量工作流前端 | |
| F6-集中验收与运维交接 | G3/G4 |

## Sprint-103：数据集成流程可视化与运行闭环（202608）

**目录**：`worklog/v2.2.3/sprint-103-202608-data-integration-flow-closure`
**时间**：2026-08-27 ～ 2026-09-30
**状态**：`PASS_WITH_ENV_NOTE` — 数据集成闭环已部署；独立编排入口退役变更已通过源码验收但未部署；Chrome 95 待现场复验。
**类型**：Architecture + UI Productization + Vertical Slice

| Feature | 说明 |
|---|---|
| F0-交付基线与契约冻结 | G0 |
| F1-任务配置与拓扑投影 | |
| F2-版本准入与调度发布 | |
| F3-任务级运行闭环 | |
| F4-治理迁移与集中验收 | G4 |

**已知风险**：Chrome 95 现场复验未完成；退役变更未部署。

## Sprint-104：通用建模契约与物化一致性整改（202609）

**目录**：`worklog/v2.2.3/sprint-104-202609-modeling-contract-consistency`
**状态**：IN_PROGRESS
**目标**：用户能先设计 ODS→DWD→DWS→ADS，以"设计→实现配置→物化"完成建模；数据接入、资产形成与治理、分析准备在数据模块办理；各模块复用同一模型/资产身份和版本证据。

| Feature | 优先级 | Task 数 | 状态 |
|---|---|---|---|
| F1-通用建模契约与物化一致性 | P1 | 8 | IN_PROGRESS |
| F2-模型交付与资产治理贯通 | P1 | 6 | IN_PROGRESS |
| F3-全层建模与数据模块边界简化 | P1 | 6 | IN_PROGRESS |
| F4-模型工作台性能与交付状态稳定性 | — | — | 见 sprint README §F4 |
| F5-建模状态语义与上游引用准入收敛 | — | — | 见 sprint README §F5 |
| F6-指标计算口径与资产BI协作闭环 | — | — | 见 sprint README §F6 |
| F7-首次建模初始化与菜单授权一致性 | — | — | 见 sprint README §F7 |
| F8-质量规则运行契约与失败反馈重构 | — | — | 见 sprint README §F8 |
| F9-部门公共层与ADS共享权限链收敛 | — | — | 见 sprint README §F9 |
| F10-菜单信息架构按实施主线收敛 | — | — | 见 sprint README §F10 |
| F11-权限模型统一与RBAC重构 | — | — | 见 sprint README §F11 |
| **F12-业务应用ZIP全链路导入** | **P1** | **8** | **IN_PROGRESS**（T01 DONE、T02 IN_PROGRESS、T03–T08 DRAFT） |
| **F13-发布质量处理与失败恢复** | **P1** | **9** | **IN_PROGRESS**（后端实施中；F13-T03、F14-T02/T03 已开工） |
| **F14-模型构建与失败恢复** | **P0** | **8** | **IN_PROGRESS**（后端实施中；F13-T03、F14-T02/T03 已开工） |
| **[F15-建模职责收口与模块解耦](sprint-104-202609-modeling-contract-consistency/features/F15-构建与发布分离及交付状态解耦/README.md)** | **P0** | **6** | **DRAFT**（T01 契约核对 READY，T02–T06 DRAFT；六类职责、查询隔离、可靠交接及发布/运行分离已设计；18 项验收 NOT_RUN，仅文档完善） |

**F12 统计**：DRAFT=6，IN_PROGRESS=1，DONE=1，BLOCKED=0。估算 31 人日，无人员容量或工期承诺。
**F12 执行顺序**：T02 主路径 → T08 建模重置/同包重导 → T03 包契约与生产 → T04/T05 领域适配（T06 运行基础先于 T04/T05 真实写入集成）→ T07 分片验收。单代理实施。
**F12 关键决策**：Q1–Q6 见[架构与包契约](sprint-104-202609-modeling-contract-consistency/features/F12-业务应用ZIP全链路导入/架构与包契约.md)；Q7 跨服务传输复用 `AnalyticsSemanticPublishClient`，不新建出站客户端；Q8 领域载荷须按目标契约实测对照修订后方可冻结 Schema。
**F12 已知风险**：
- 下游三类载荷与 dts-analytics 目标契约不同构（SCREEN 需整体重做），G1 契约链为 GAP，T04/T05 在对齐前不得转 READY。
- 重置能力未实现：43 个 PJM 草稿删除被追加写保护拒绝，用户同规划手工重导需求仍未闭环（T08）。
- Chrome 95、1366×768/768 窄屏真实浏览器验收未执行。

**F13/F14 联合统计**：共16Task；READY=2、DRAFT=11、IN_PROGRESS=3、DONE=0、BLOCKED=0。每个Feature各8Task，T01 READY；F13-T03、F14-T02/T03 IN_PROGRESS，其余DRAFT。F13原11人日估算失效，M0后重估联合开发/测试/交付容量，无工期承诺。
**联合执行顺序**：F13-T01与F14-T01分别核对后完成M0 → M1构建到质量的最早集成切片 → M2并发与故障恢复 → M3统一界面 → M4同批制品与双环境验收。详见[联合设计](sprint-104-202609-modeling-contract-consistency/assests/F13-F14-联合设计与实施顺序.md)。2026-09-24 已按用户确认启动两个Feature首批后端，见[实施记录](sprint-104-202609-modeling-contract-consistency/assests/F13-F14-首批编码与测试记录.md)。
**职责**：F14负责构建前检查、执行、关系核验与结果回写恢复；F13负责构建后的资产登记与发布质量处理。复用现有派发、身份、台账和页面，不另建调度器。F13自身缺陷仍由F13修复，不转移到F14后计完成。
**设计入口**：[F13](sprint-104-202609-modeling-contract-consistency/assests/F13-release-quality-reconcile-contract.md)、[F14](sprint-104-202609-modeling-contract-consistency/assests/F14-模型构建与失败恢复设计.md)。保留原refresh使候选失效语义；新增立即检查与构建恢复命令按M0确定。登记根因先真实复现，不预设候选版本变化必然失败。
**验证**：原F13-IT-01–21、F14-IT-01–20保留；新增F13 16项、F14 17项单元用例及[12项联合系统场景](sprint-104-202609-modeling-contract-consistency/it/F13-F14-系统测试用例.md)，ST细化IT，不重复累计覆盖。首批源码与定向测试证据单独见实施记录，整体IT/ST仍NOT_RUN；正式包、部署、页面验收未执行。G0/G1=GAP，G2/G3/G4=PENDING。
**2026-09-24架构修订**：统一写入职责和持久交接；恢复operation隔离原失败任务；质量轮次绑定构建/规则/runId；复用平台ADVISORY/BLOCKING，不修改现场配置，保留已通过候选的冻结策略。M2完成T06后端，M3完成其页面联调。
**主要风险**：终态恢复的合法转换、运行文件保留、唤醒与领取并发、原发起人撤权、Java/Airflow版本兼容和在途操作回退；由两个T01冻结，不凭空放宽。评审流程重构另行登记，不在本次范围。

**F4–F11 说明**：sprint README 的「Feature 与执行顺序」表历史上只登记 F1–F3，F4–F11 状态分散在各自章节。本次补建队列时按现状索引，不回溯补全，避免制造未经核对的状态。

## Sprint-105：建模内核简化与稳固性重构（202610）

**目录**：`worklog/v2.2.3/sprint-105-202610-modeling-kernel-simplification`
**规划日期**：2026-10-12（同日按 Sprint-104 复审修订为第 2 版）；**源码基线**：`c9377b342`
**状态**：DRAFT（规划完成；Q1–Q4 已于 2026-10-12 决策，全部按推荐方案 A；待评审与容量排期）
**类型**：Architecture Refactoring（减法式重构，不新增业务能力，不新建平行台账、状态机或流程引擎）
**目标**：继承 S104 已确认的决策（F15 模块职责、F13/F14 A01–A05、质量策略默认 ADVISORY），接手 S104 未完成的重构：tbd 版本语义改造阶段 0–5、评审 D3 错误码目录、R4 测试白名单遗漏；候选单收窄为发布单；统一判定与新鲜度裁决；dbt 单向生成（Q2 = A）；legacy 清退；API 收敛，前端契约改为生成。
**复审记录**：[Sprint-104 复审与对齐](sprint-105-202610-modeling-kernel-simplification/assets/Sprint104复审与对齐-20261012.md)
**依赖 S104**：F13/F14 M0 冻结前 F3 不改代码；F14-T04/T05 合入前 F3-T01 不改派发和回调路径；F3-T03 依赖 F13/F14 M4 和 F15-T05；F3-T02 依赖 F11 身份结论；F4-T04 依赖 F12-T02。

| Feature | 优先级 | Task 数 | 状态 |
|---|---|---|---|
| [F0-交付基线复杂度度量与冻结](sprint-105-202610-modeling-kernel-simplification/features/F0-交付基线复杂度度量与冻结/README.md) | P0 | 5 | DRAFT |
| [F1-建模领域对象与职责契约](sprint-105-202610-modeling-kernel-simplification/features/F1-建模领域对象与职责契约/README.md) | P0 | 4 | DRAFT |
| [F2-状态机收敛与门禁Checks化](sprint-105-202610-modeling-kernel-simplification/features/F2-状态机收敛与门禁Checks化/README.md) | P0 | 5 | DRAFT |
| [F3-构建尝试身份统一与发布单职责收窄](sprint-105-202610-modeling-kernel-simplification/features/F3-构建尝试身份统一与发布单职责收窄/README.md) | P0 | 6 | DRAFT |
| [F4-dbt单向生成与实现模式收敛](sprint-105-202610-modeling-kernel-simplification/features/F4-dbt单向生成与实现模式收敛/README.md) | P1 | 5 | DRAFT |
| [F5-规范检查Lint化与规划层解耦](sprint-105-202610-modeling-kernel-simplification/features/F5-规范检查Lint化与规划层解耦/README.md) | P1 | 4 | DRAFT |
| [F6-Legacy与迁移代码限期清退](sprint-105-202610-modeling-kernel-simplification/features/F6-Legacy与迁移代码限期清退/README.md) | P1 | 4 | DRAFT |
| [F7-API资源收敛与前端契约生成](sprint-105-202610-modeling-kernel-simplification/features/F7-API资源收敛与前端契约生成/README.md) | P2 | 5 | DRAFT |
| [F8-测试策略重构](sprint-105-202610-modeling-kernel-simplification/features/F8-测试策略重构/README.md) | P0（T05）/P1 | 5 | DRAFT |
| [F9-集中验收与交付](sprint-105-202610-modeling-kernel-simplification/features/F9-集中验收与交付/README.md) | P0 | 4 | DRAFT |

**统计**：10 个 Feature、47 个 Task；READY=0、DRAFT=47。M0/M1 为硬承诺（M0 第一项为 F8-T05 测试白名单修复），M2 以后按容量顺延。G0–G4=PENDING。

**第 3 版（2026-10-13）权限轨道**：按《DTS 数据平台权限方案（征求意见稿）》落地；第 17 章待客户确认事项按工作假设推进（A11–A14）。编号与 S104 F11–F15 同号不同义。

| Feature | 优先级 | Task 数 | 状态 |
|---|---|---|---|
| [F10-权限方案落地基线与承接对齐](sprint-105-202610-modeling-kernel-simplification/features/F10-权限方案落地基线与承接对齐/README.md) | P0 | 4 | DRAFT |
| [F11-统一授权底座](sprint-105-202610-modeling-kernel-simplification/features/F11-统一授权底座/README.md) | P0 | 6 | DRAFT |
| [F12-模型安全](sprint-105-202610-modeling-kernel-simplification/features/F12-模型安全/README.md) | P0 | 6 | DRAFT |
| [F13-数据安全](sprint-105-202610-modeling-kernel-simplification/features/F13-数据安全/README.md) | P0 | 6 | DRAFT |
| [F14-大屏与报表安全](sprint-105-202610-modeling-kernel-simplification/features/F14-大屏与报表安全/README.md) | P1 | 6 | DRAFT |
| [F15-密级贯通升级切换与权限验收](sprint-105-202610-modeling-kernel-simplification/features/F15-密级贯通升级切换与权限验收/README.md) | P0 | 4 | DRAFT |

**合计**：16 个 Feature、79 个 Task；READY=0、DRAFT=79。

## Sprint-106：批量逆向建模——离线 dbt 开发与 ZIP 导入优化（202611）

**目录**：`worklog/v2.2.3/sprint-106-202611-batch-reverse-modeling-dbt-zip`
**规划日期**：2026-10-13；**源码基线**：`b0b3435b1`
**状态**：DRAFT（Q1–Q5 待用户决策，按推荐方案编写）
**目标**：线下按平台导出的开发包编写 dbt 工程 → 离线校验 → ZIP 导入；逐模型语义随包携带、来源批量映射、千级模型异步导入、增量重导差异审核、按批次构建与发布。
**依赖**：S104 F12-T02/T06/T08；S105 F4-T04、F3、F12-T03。

| Feature | 优先级 | Task 数 | 状态 |
|---|---|---|---|
| [F0-规模基线与边界对齐](sprint-106-202611-batch-reverse-modeling-dbt-zip/features/F0-规模基线与边界对齐/README.md) | P0 | 3 | DRAFT |
| [F1-离线开发套件](sprint-106-202611-batch-reverse-modeling-dbt-zip/features/F1-离线开发套件/README.md) | P0 | 3 | DRAFT |
| [F2-包内语义驱动的批量配置](sprint-106-202611-batch-reverse-modeling-dbt-zip/features/F2-包内语义驱动的批量配置/README.md) | P0 | 5 | DRAFT |
| [F3-来源批量映射与登记](sprint-106-202611-batch-reverse-modeling-dbt-zip/features/F3-来源批量映射与登记/README.md) | P0 | 3 | DRAFT |
| [F4-大规模导入性能与异步化](sprint-106-202611-batch-reverse-modeling-dbt-zip/features/F4-大规模导入性能与异步化/README.md) | P0 | 4 | DRAFT |
| [F5-增量重导与差异审核](sprint-106-202611-batch-reverse-modeling-dbt-zip/features/F5-增量重导与差异审核/README.md) | P1 | 3 | DRAFT |
| [F6-导入后批量构建与发布](sprint-106-202611-batch-reverse-modeling-dbt-zip/features/F6-导入后批量构建与发布/README.md) | P1 | 3 | DRAFT |
| [F7-集中验收与交付](sprint-106-202611-batch-reverse-modeling-dbt-zip/features/F7-集中验收与交付/README.md) | P0 | 3 | DRAFT |

**统计**：8 个 Feature、27 个 Task；READY=0、IN_PROGRESS=1（F0-T02）、DRAFT=26。N0/N1 为硬承诺。
**现场样例**：`s10/v4/pjm/pjm-dbt-model.zip`（用户确认基本满足客户要求），画像见 sprint-106 `assets/PJM样例画像-20261013.md`。


## Sprint107：逆向建模流程简化与构建稳定性优化

**目录**：[worklog/v2.2.3/sprint107](sprint107/README.md)
**规划日期**：2026-10-21；**源码基线**：远程 `116.204.84.99:/opt/prod/s10/v2.2.3`，分支 `v2.2.3`，`4fb0cbfda30133c42342d7eb9400c683d474b8ef`。
**状态**：DRAFT（当前完成源码审查和优化规划；未启动业务实现、未构建/部署/页面验收）。时间盒、人员与可用容量待排期。
**目标**：按导入/编译/构建/发布阶段和模型类型明确必填；减少重复输入；稳固上下文失效、长任务恢复、依赖构建和结果回写。F2（2026-10-22 新增）：platform 与 ingestion 各用各的迁移跟踪表和锁，可任意顺序启动、互不等待，存量升级可回退；随后分 schema/角色、拆同步循环、分密钥。

| Feature | 产品能力 | Task数 | 状态 |
|---|---|---|---|
| [F1-逆向建模简化与构建稳定性优化](sprint107/features/F1-逆向建模简化与构建稳定性优化/README.md) | DTS-REVERSE-MODELING | 14 | DRAFT |
| [F2-platform与ingestion迁移与数据层解耦](sprint107/features/F2-platform与ingestion迁移与数据层解耦/README.md) | DTS-PLATFORM-INGESTION-DECOUPLING | 12 | DRAFT |

**统计**：2个Feature、26个Task；READY=7（F1：T01/T02/T11设计/探索/测试设计，T04开发；F2：T01/T02/T10探索/设计/测试设计），DRAFT=19，IN_PROGRESS=0，DONE=0，BLOCKED=0。粗估F1 30–54、F2 22–37，合计52–91人日，非人员/工期承诺。
**依赖与顺序**：以当前源码消费S104/S105/S106能力，不按历史DRAFT文档重复开发；T01/T02/T11 → M1快速修正（T04密级、A03环境前移、A05目录分页、A06饱和行为，不等D01/D02）→ T03–T09最早小包集成 → T10/T12规模和故障验证 → T13正式交付 → T14 QA/页面/业务验收。共享构建/权限接口边界在T02冻结。F2与F1无代码交集、可并行：N0（F2/T01/T02/T10）→ N1分锁表与历史引导（F2/T03–T05，可单独交付）→ N2分schema与角色（F2/T06）→ N3去同步循环与分密钥（F2/T07–T09）；容量不足时只做N1。
**关键风险**：混合字段密级误阻断（前端已修复，`2da3e4adb`）、密级入口折叠在高级选项、分类器与模型粒度键要求不同、多环境默认选择、目录首100条截断及依赖失败影响主上下文、应用池饱和回落HTTP线程、编译准备断线和物理成功回写恢复。均区分源码事实与待实验结论。F2：现场库历史归属未统计、会话锁扩展可行性未验证、N2需动正式库并要维护窗口。
**Gate**：G0/G1=GAP，G2/G3/G4=PENDING。源码静态审查完成，业务测试NOT_RUN；正式包NOT_RUN；容器部署NOT_RUN；真实页面/业务验收NOT_RUN。部署/升级/重跑init仍需用户确认。
