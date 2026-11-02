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


## Sprint107：逆向建模、构建稳定性、升级迁移、大屏部门数据隔离与部门编码统一

**目录**：[worklog/v2.2.3/sprint107](sprint107/README.md)
**规划日期**：2026-10-21；**F2 改为升级迁移防死锁**：2026-10-23。远程开发目录 `116.204.84.99:/opt/prod/s10/v2.2.3`，分支 `v2.2.3`；F1 原审查基线 `4fb0cbfda`，F2 依据 `dc4ba4e9c`。
**状态**：规划 DRAFT；时间盒、人员和可用容量待排期。F3 本轮仅新增方案与评审；F1/F2 的实际执行以任务单和 sprint107/it/ 分批报告为准，历史未执行说明不代表当前运行状态。
**目标**：F1 按操作阶段和模型类型简化逆向导入、稳定构建与恢复；F2 以现场已使用的 v3 升级脚本为前提，首批修复升级后旧大屏被整体锁死（旧大屏按原密级生成快照、平台旧密级自动迁移、管理页显示密级待处理、升级脚本核对），第二批消除升级时 Liquibase 死锁链路并修正两项相关缺陷。独立数据库方案推迟，移入 [tbd](tbd/README.md)。

| Feature | 产品能力 | Task 数 | 状态 |
|---|---|---|---|
| [F1-逆向建模简化与构建稳定性优化](sprint107/features/F1-逆向建模简化与构建稳定性优化/README.md) | DTS-REVERSE-MODELING | 14 | DRAFT |
| [F2-升级迁移防死锁与升级后大屏恢复](sprint107/features/F2-升级迁移防死锁/README.md) | DTS-UPGRADE-MIGRATION-SAFETY | 18 | IN_PROGRESS |
| [F3-同一大屏按部门显示数据](sprint107/features/F3-同一大屏按部门显示数据/README.md) | DTS-SCREEN-DEPARTMENT-DATA-SCOPE | 8 | DRAFT |
| [F4-全平台统一部门编码](sprint107/features/F4-全平台统一部门编码/README.md) | DTS-DEPARTMENT-CODE-UNIFICATION | 7 | DRAFT |

**统计**：4 Feature、47 Task。F1/F2 原台账共 32 项（F2 于 2026-10-25 新增 T13–T17，2026-10-26 新增 T18），实际状态见任务单及 IT 报告；F3 新增 8 项，READY=2（T01/T06，设计），DRAFT=6；F4 新增 7 项，READY=2（T01 只读画像、T06 测试设计），DRAFT=5；F3/F4 均无 IN_PROGRESS/DONE/BLOCKED。F1/F2 初估 52.5–89.5 人日，不含 F3/F4；F4 初估 20.5–28.5 人日，T01 后复核；F3 待其 T01 后另核容量。均不能据此承诺工期。
**F1 顺序**：既有 T01/T02/T11 → M1 快速修正 → 最早小包集成与恢复 → 规模/故障验证 → 正式交付及 QA/验收。以当前源码消费 S104/S105/S106 能力，不重复建设。
**F2 顺序**：首批大屏恢复（T07 复现 → T09/T10/T12、T11 → T07 回归 → T08 首批包与现场恢复）；第二批防死锁（T01 → T02–T06 → T07 → T08）；第三条线 PJM 数据重建（T13 → T14 → T15 → T16，T17 推迟 P2）。
**关键决策**：D16 分库推迟（tbd）；D22 旧大屏按原密级生成快照、D24 平台旧密级升级后自动迁移（用户已同意）；D23/D25 已同意；D17–D21 为建议，开工前确认。
**已知风险**：现场大屏不可见，需等首批正式包升级恢复；数仓表从未定级，兜底快照只是过渡，后续需业务定级；卡锁证据尚未取得（F2/T01）；GitNexus 不可用。
**Gate**：G0/G1=GAP，G2/G3/G4=PENDING。TC69–TC83 为草案且全部 NOT_RUN；正式包、容器部署、页面/业务验收 NOT_RUN；部署/升级/重跑 init 需用户确认。

**2026-10-24 F3 新增范围与评审**：共用项目执行屏和地址，按可信登录人部门授权范围取数；复用平台权限与分析网关，dbt 保留组织编码及业务粒度，Airflow 不按用户拆作业。责任部门口径及动态授权契约未冻结，保持 DRAFT。顺序为 T01/T06 → T02/T04 → T03/T05 → T08 源码集成 → T07 正式包 → T08 正式验收。[F3 评审](sprint107/it/20261024-f3-design-review.md)已把旧 SQL 旁路、规则未接通、缓存撤权、聚合和安全回退纳入范围。[F3 测试](sprint107/it/f3-test-plan.md) 20 项全部 NOT_RUN；G0/G1=GAP，G2–G4=PENDING。本轮仅文档，不覆盖上方 F1/F2 的历史状态；其最新执行证据见 sprint107/it/，历史 GitNexus 不可用描述不能当作当前工具结论。

**2026-10-25 F2 PJM 数据重建与发布**：

- 导入旧库后 10 个 PJM ODS 因结构不符阻断构建。决定：退役旧 ODS，按新包重建，原始 Excel 各导入一次（D26–D32 已确认）。
- T14–T16 对账、退役、核对命令已提交（隔离 PG 20 项通过）。
- T13 与 S10DC-193 随 `8f5438245` 出包，84.99 只重建 analytics、admin。
- 页面验收与 TC87 演练 NOT_RUN。详见 [发布记录](sprint107/it/20261025-f2-t13-deployment.md)。

**2026-10-26 F4 全平台统一部门编码**：

- 起因：[F3 草稿复核](sprint107/it/20261025-f3-draft-review.md) 发现部门编码与组织节点 ID 混用（v2.2.1 起各版本都有）；用户决定现场必须接 MDM，DTS 后续在所内提供主数据服务，按完整统一、不留缺陷的方式处理；MDM 范围是集团，DTS 范围是研究所（二级单位）。
- 范围：admin、platform、Keycloak、analytics、ingestion 只用唯一的 `deptCode`；MDM 推送的本所组织由 MDM 维护，DTS 可在本所根下新建本地部门（`DTS-` 本地编码）与本地人员（如实习生）；人员有来源标记，MDM 停用期间部门由 DTS 维护；MDM 人员以 `userCode`（区分大小写）为 ID，同名不自动接管、由管理员确认；实习生转正、返聘等小概率情况由管理员手工处理；推送中未出现的组织只报告；35+4+1 张表及 Keycloak 用户的存量迁移用升级脚本加备份表完成（只读报告、整库执行、从备份回滚）；删除全部编码与 ID 混用的兼容代码；强制重新登录；不修改 PKI 登录；确定组织主数据约定。2026-10-26 按用户要求精简。
- 顺序：FR01 身份头伪造修复 → T01 只读画像 + T06 → T02 → T03/T04 → T05 → T07。F3 编码在 F4/T04 之后开始，F3 现场启用在 F4 升级 COMPLETE 之后。
- 状态：R36–R44、D33–D45（D33–D37、D41–D45 已定；D38–D40 待 T01 确认）；F4-TC01–TC23 全部 NOT_RUN；G0/G1=GAP，G2–G4=PENDING。仅文档，未改代码、未构建或部署。

**2026-10-26 F3/F4 精简方案复核补充**：F3 增加角色撤销及通知失败保护（核对改读 admin 库，缓存 1 分钟），受限账号只执行已发布大屏里保存的查询（D-F3-08）；F4 补齐逐行处理、重复授权字段比较、升级停机执行与迁移列回滚，清理目录 ID 补值和 admin 后端按 ID 查部门的回退。沿用原 Feature/Task，状态不变；F3 用例 25 项、F4 用例 23 项，全部 NOT_RUN。无账号转移或通用迁移框架，F4 初步预算 20.5–28.5 人日待画像复核，F3 待清单估算；本轮仅修改文档。


## Sprint108：大屏重构与数据建模完善（202610）

**目录**：[worklog/v2.2.3/sprint108](sprint108/README.md)
**状态**：IN_PROGRESS（2026-10-28 开始编码；源码/测试进度见 [it/README.md](sprint108/it/README.md)；未正式构建、部署，页面未验收）。
**目标**：现场导入新版大屏 JSON 时，自动保留现场在编辑器里做的调整，两边都改的逐条确认，大屏 ID、授权、公开链接不变；表单没有的配置项能直接改组件 JSON，组件能跨大屏复制；甘特图的取数列、状态规则、明细字段在编辑器里配置；2026-10-31新增S4，复用现有门户，支持领导默认总览→部门→明细的导航、受控传参和返回。 F2在现有建模流程中补齐dm原型的工作区、字段编辑、指标与规划标准协同、模型导入导出；同时完成ODS保留数据迁移，并提供显式重建、回补与下游恢复。
**依赖**：复用 `screenConfigDiff.ts`、`normalizeScreenConfig`、`ScreenResource` 的 PUT 写入步骤和编辑锁、`DatabaseIdPicker`、版本历史面板；只在 v2.2.3 实施（用户 2026-10-28：06patch 退役，以 v2.2.3 为主）。

| Feature（EPIC） | 优先级 | Story数 | Task数 | 状态 |
|---|---|---|---|---|
| [F1 大屏重构](sprint108/features/F1-大屏重构/README.md) | P0 | 4 | 20 | IN_PROGRESS |
| [F2 数据建模工作区完善与ODS迁移重建](sprint108/features/F2-ODS兼容迁移与重建/README.md) | S0/S1 P0，S2–S4 P1，S5 P2 | 6 | 24 | IN_PROGRESS；阶段以F2实施/发布记录为准 |
| [F3 大屏门户与管理一体化](sprint108/features/F3-大屏门户与管理一体化/README.md) | P1建议，待排期 | 2 | 12 | DRAFT；仅规划 |
| [F4 数据治理后续优化](sprint108/features/F4-数据治理后续优化/README.md) | 后续候选，未排期 | 0 | 0 | DRAFT |

Story当前归属：F1/S0–S3为4Story/20Task；原门户S4十Task迁为F3/S4，另新增F3/S0两Task。旧F0–F4与F1/S4历史编号仍可按各EPIC映射追溯。

**统计（2026-11-02 F3/F4调整）**：4Feature、12Story、56Task；DONE=3、IN_PROGRESS=35、READY=3、DRAFT=15、BLOCKED=0。F1的门户S4十项Task原状态迁入F3；仅新增F3/S0两项DRAFT。F2已有24Task状态不变，具体源码/测试/交付以最新F2报告为准。F4治理保持0Story/0Task。当前F1初估35–50.5；F3旧门户24–37与新增范围须重估，不作为Sprint工期承诺。
**执行顺序**：S0-T01 → S1-T01、S1-T02并行 → S1-T03 → S1-T04/T05/T06 → S1-T07；S2、S3可并行。S4-T01/T02 → T03/T04 → T05/T06最小配置到浏览路径 → T07下钻；T08方案提前准备、真实演练等实现 → T09联调 → T10 QA／业务与正式交付。S4不等待S1源码重做，但最终必须回归S1同ID合并／撤回。
**关键决策**：D1 导入新版合并到同一大屏，不新建；D2–D4 三份配置比较，在前端算，底稿存新表 `analytics_screen_import`；D8（已定）保留人工最低密级，实际密级合并后按新数据来源重新计算，不承诺不变；D18 双方新增同一 ID、连续撤回、历史底稿清理、并发保存四类边界；D12–D14 甘特图保留两种预设，新增字段对应、状态规则、明细字段配置；D19（已定）改用状态列后今日线、延期和弹窗仍按数据库当天日期；D20（已定）所有甘特图都改用数据库当天日期，数据源不是数据库时不画今日线；D21（已定）执行看板屏的延期天数在查询时按数据库当天算，模型不改；D15 大屏 JSON 改回 v2.2.3 `it/` 维护（开始时间待确认）。
**已知风险**：原现场画像Q1、升级日期Q6、未纳入的延期SQL及审计Q5仍未关闭；S4实际账号／三层内容／部门数据权限和可用容量未核实。当前GitNexus CLI可启动但门户定位有盲区，不能据此省略影响分析（L35）。
**Gate**：原G0=GAP、S1接口G1=PASS、非功能预算=GAP、G3/G4=PENDING；原TC01–TC34的分层实际结果见[it](sprint108/it/README.md)。新增S4 G0/G1=GAP、G2–G4=PENDING，TC35–TC58全部NOT_RUN，未实现／构建／部署／业务验收。

**2026-10-31新增范围**：R10–R15、D22–D26；详细[设计](sprint108/assets/02-数据门户分层浏览设计.md)和[验收计划](sprint108/it/F3-大屏门户与管理验收.md)已建立。保留既有数据域、目录／绑定／大屏ID、权限和旧链接，门户编排不授权；未共享屏仅创建人和系统管理员可查。仅文档，新增范围未锁定交付时间。部门参数路径显式依赖Sprint107-F3/F4的实际交付与编码统一启用（L42），24–37人日不含这些前置实现；前置未满足时完整S4不能DONE。

**2026-11-01 F2迁入**：原 Sprint107 ODS 候选方案正式纳入 Sprint108/F2，参考F1采用 Feature→Story→Task。
S0旧ODS画像与实施基线（2 Task）→S1保留数据兼容迁移（4）→S2目标表重建与数据回补（3）；来源覆盖文件/API/数据库，目标先支持PostgreSQL。
[共享设计](sprint108/assets/03-ODS兼容迁移与重建流程设计.md)和[验收计划](sprint108/it/F2-ODS兼容迁移与重建验收.md)已迁入；旧候选入口删除，ODS-T01–T09保留别名并映射为F2/Sx/Txx，ODS-R/ODS-TC稳定编号保留。
F2 G0/G1=GAP、G2–G4=PENDING，22个用例全部NOT_RUN；默认保留数据兼容迁移，重建逐表明确选择，先确认回补/恢复能力再开放。不借用F1或S10DC-194的通过记录；未编码、正式构建、部署或页面/业务验收。

**2026-11-01 F2 dm原型补齐**：按用户要求参照[dm原型](../prototype/dm/dataworks-kimball/README.md)，将目录/多标签/同页编辑、字段配置、指标三栏、规划标准/关系图/概览及模型Excel导入/字段识别/元数据导出/检查纳入同一F2；新增S3（6Task）、S4（5）、S5（4），原S0–S2及ODS编号/状态保留。
详见[设计04](sprint108/assets/04-dm原型差距与建模工作区补齐设计.md)和[审阅记录](sprint108/it/20261101-F2-dm原型差距/README.md)。原型多为静态/提示，已有真实标准/指标/代码/图能力不重复建设；默认覆盖表/FML/虚假成功不照搬。
DM-R01–R15、DM-TC01–TC24已建，24项NOT_RUN；ODS22和UI88结果不回填。新增范围只规划，源码/测试、正式制品、部署、真实页面/业务验收未执行；G0/G1=GAP，G2–G4=PENDING。

**2026-11-02 早先资源安排（F2后续全部实施授权见其最新记录）**：先完成[数仓规划整改](s10/datagovernance/01-planning/index.html)六项范围，承接 F2/S4/T01 的规划部分。新增治理标准、质量运营、责任与整改、SLA、血缘和保留制度移入 [F4](sprint108/features/F4-数据治理后续优化/README.md)，DRAFT、待排期、0Story/0Task。F1/F2原任务编号和状态保留，本次不增加开发工作量或工期承诺。

**F3规划与归属**：[优化设计](sprint108/assets/07-F3大屏门户与管理一体化设计.md)明确门户浏览/大屏管理、门户设置、快捷加入、入口查询、筛选统计及权限边界；S0只补列表接入/统计，原门户统一实现与QA迁为F3/S4。原治理F3已顺延F4，六项范围、DRAFT和NOT_RUN不变。
