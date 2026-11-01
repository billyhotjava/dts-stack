# Sprint107：逆向建模、构建稳定性、升级迁移、大屏部门数据隔离与部门编码统一

版本：`v2.2.3`；规划日期：2026-10-21；状态：**DRAFT**。初始规划状态保留；F1/F2 当前执行结果以任务单及 it/ 报告为准。2026-10-21 按 review 意见修订；2026-10-22 新增 F2；2026-10-23 先改为独立数据库草案，随后分库推迟并移入 [tbd](../tbd/README.md)，F2 改为升级迁移防死锁，见 §10。

目标：用户导入 dbt 工程时，只处理当前阶段真正缺少的信息；能够知道每一步为什么可继续、为什么被阻止；从检查、预览、导入到依赖构建，刷新、超时、重试和服务重启后仍能找到原任务及准确结果。

本 Sprint 包含四个 Feature，分别跟踪能力与交付，共享影响面由后续评审核对；各自包含设计、开发及相关单元测试、联调、测试设计、QA、缺陷确认、正式交付和验收支持，不另建 F0 或验收 Feature：

- **F1-逆向建模简化与构建稳定性优化**：上面的目标。
- **F2-升级迁移防死锁与升级后大屏恢复**（2026-10-23 建立并扩充）：以现场已使用的 v3 升级脚本为前提，分两批：首批修复升级后旧大屏被整体锁死（旧大屏按原密级生成快照、补算失败重试、平台旧密级自动迁移、管理页显示密级待处理、升级脚本核对），第二批在共享库 `dts_platform` 上消除升级时 Liquibase 死锁链路并修正两项相关缺陷。独立数据库方案已推迟，移入 [tbd](../tbd/README.md)。
- **F3-同一大屏按部门显示数据**（2026-10-24 新增草案）：共用项目执行屏和访问地址，平台确定授权范围，分析服务按责任部门过滤后计算指标；覆盖直接查询旁路、缓存、下钻/导出和安全回退。2026-10-26 按复核与用户决定修订：首批只做项目执行屏 13 个查询和驾驶舱接口；受限账号只执行已发布大屏里保存的查询，其他大屏照常可用，自写 SQL 等入口拒绝；研究所领导和研究所数据管理员看全所；部门/角色/密级变更后撤销会话，查询前核对当前身份；现场启用以 F4 升级完成为前提。
- **F4-全平台统一部门编码**（2026-10-26 新增草案）：admin、platform、Keycloak、analytics、ingestion 只用唯一的 `deptCode`（MDM 编码，或研究所在 DTS 中补充的本地部门编码）；v2.2.1 起遗留的节点 ID 值全部迁移，迁移可预览、可回滚；不保留编码与 ID 混用的兼容逻辑；确定组织主数据约定，供 DTS 后续在所内提供主数据服务。F3 的部门数据范围依赖本 Feature。

## 1. 阅读入口与结论

| 文档 | 回答的问题 |
|---|---|
| [现状审查与证据](assets/01-现状审查与证据.md) | 当前代码已经做了什么，哪些问题有直接证据，哪些仍需运行验证 |
| [必填可选与阶段规则](assets/02-必填可选与阶段规则.md) | 哪些值必须存在、哪些需要人工确认、哪些可继承、哪些到构建或发布时才检查 |
| [步骤上下文与界面简化设计](assets/03-步骤上下文与界面简化设计.md) | 每一步判断什么上下文，怎么回退、失效和恢复，页面怎么减少操作 |
| [构建稳定性与恢复设计](assets/04-构建稳定性与恢复设计.md) | 如何防止重复写入、版本错用、长时间挂起、部分成功丢失和错误重跑 |
| [ODS 兼容迁移与重建：候选流程设计](assets/05-ODS兼容迁移与重建流程设计.md) | 2026-11-01 按现有建模/逆向页面规划：先保留数据迁移，再显式重建；覆盖文件/API/数据库。DRAFT，未排入已有 Feature/Task 统计 |
| [非功能预算](assets/nfr-budget.md) | 限额、并发、超时、查询、恢复、安全与兼容性如何验证 |
| [F1 Feature 与 Task](features/F1-逆向建模简化与构建稳定性优化/README.md) | F1 的范围、实施顺序与任务完成标准 |
| [F2 Feature 与 Task](features/F2-升级迁移防死锁/README.md) | F2 的前提（基于 v3 升级脚本）、死锁链路、对策、决策与任务完成标准 |
| [F3 Feature 与 Task](features/F3-同一大屏按部门显示数据/README.md) | 同一屏如何按登录人显示部门数据，业务规则、八项任务和兼容边界 |
| [F3 测试方案](it/f3-test-plan.md) / [方案评审](it/20261024-f3-design-review.md) / [草稿复核](it/20261025-f3-draft-review.md) | 25 个未执行用例、源码缺口、影响及继续实施条件；复核发现的身份头伪造、驾驶舱旁路与部门键混用 |
| [F4 Feature 与 Task](features/F4-全平台统一部门编码/README.md) / [F4 测试方案](it/f4-test-plan.md) | 部门编码如何在各服务统一、MDM 与本地部门及人员如何分工、存量如何迁移与回退、组织主数据约定；23 个未执行用例 |
| [待定：分库](../tbd/README.md) | 推迟的独立数据库方案、推迟原因与重启条件 |
| [测试方案与用例](it/README.md) | 怎样判断业务效果和异常恢复真的达标（F1：TC01–TC40；F2：TC69–TC92；TC41–TC68 随分库移入 tbd） |
| [交付验收基线](it/baseline.md) | 本次已验证和未验证的边界 |

核心判断：**必填应按操作阶段和模型类型判断，不应按页面上有多少输入框判断。** 值已经由包或有效的显式映射提供时，展示结果和来源，不要求重复手填。业务归属可暂缺不代表技术定义可以缺失；能导入草稿不代表能编译、执行加工或发布。

当前优先修正六类问题：
- 混合字段密级被误判为未确认（前端已修复，`2da3e4adb`，见 C04）；
- 字段密级入口折叠在“高级选项”里，未确认时也不展开（A10）；
- 导入分类器与模型规则的粒度键要求不同；
- 默认选择导入环境且选择器出现过晚；
- 可选目录加载拖累主流程，集市/主题域只取 100 条；
- 应用线程池饱和时退回 HTTP 请求线程。

其中密级、环境、目录分页和线程池几项规则明确，不依赖 D01/D02，作为 M1 快速修正先交付（§4）。后台持久任务、预览校验、逐模型事务、版本检查与派发恢复已经存在，应在现有实现上补齐，不能重建一套导入器或调度器。

## 2. 基线与范围

- 唯一开发、审查、测试和构建目录：远程 `root@116.204.84.99:/opt/prod/s10/v2.2.3`。
- 审查分支：`v2.2.3`；源码 SHA：`4fb0cbfda30133c42342d7eb9400c683d474b8ef`；开始审查时工作区干净。
- 页面入口：`/data-modeling/dimensions/reverse`；构建继续复用现有批次对话框与模型工作台。
- 涉及：`dts-platform-webapp` 逆向向导、上下文与批次构建交互；`dts-platform` 导入分类/预览/应用及现有构建接口的局部完善。运行文件、DAG、dbt 镜像仅在 T08/T10 证明确有缺口时纳入正式交付。
- 不新增菜单或页面，不拓展到任意数据库执行引擎，不改客户的全局质量策略，不把来源表接入变成逆向向导内的数据同步，不承担 S104/S105 全面内核与权限重构。
- 只新增本目录和队列索引。此次没有修改业务代码、镜像配置或 `/data/dts-stack`，没有启动第二套同用途容器。

## 3. 需求与业务结果

| 需求 | 结果与验收方向 |
|---|---|
| R01 阶段化必填 | 草稿归属缺失只提示后续补齐；非法技术定义不能绕过；完整规则见必填矩阵 |
| R02 精简交互 | 已有效提供的信息不重复输入；先展示待处理事项；多个导入环境需明确选择 |
| R03 上下文一致 | 切环境、切包、改类型、改来源、改密级和修改差异选择后，旧结果不会被继续使用 |
| R04 长任务可恢复 | 检查/预览可找回；应用保留已完成项；网络超时先查原任务；取消与失去权限有明确结果 |
| R05 依赖构建可靠 | 用户确认根模型及补建上游，按当前版本、执行目标和真实关系证据构建；不会重复派发 |
| R06 状态准确 | 导入、编译、执行加工、结果核验、质量处理及发布分别呈现，不将其中一个成功写成全链成功 |
| R07 有界运行 | 规模、并发、配额、可选依赖故障和离线运行均有可执行验证 |
| R08–R15 | 分库需求，2026-10-23 随分库移入 [tbd](../tbd/分库-platform与ingestion独立数据库/需求与追溯.md)，编号不复用 |
| R16 升级迁移不被无界阻塞（F2） | ingestion 后台/启动作业的数据库事务不包含外部调用；新增 changeset 不含 `CONCURRENTLY` |
| R17 残留锁可判定（F2） | 持锁 JVM 退出后 PG 后端在预算内结束，v3 判为无人持有后按现有条件释放；在线查询不受影响 |
| R18 卡住时看得见（F2） | 诊断给出等待会话、阻塞会话所属服务、事务时长与下一步；只读 |
| R19 预检执行失败不判通过（F2） | 规则执行异常计为未执行，整体 FAILED 并说明原因；正常结果不变 |
| R20 升级启动不误判执行（F2） | Airflow 暂时不可达时启动恢复保持原状态，恢复后按真实 run 更新 |
| R21 升级后旧大屏可用（F2） | 有原密级的旧大屏升级后都有当前快照，密级不低于原密级；上游定级后只上调 |
| R22 无快照的大屏可被处理（F2） | 创建者/管理员在管理页看到“密级待处理”并可编辑、重定级；消费仍拒绝 |
| R23 升级保留平台旧密级并如实报告（F2） | 平台旧密级自动转为快照，不丢不降；v3 有问题时不写 `COMPLETE` |
| R45 被共享的大屏升级后照常可见（F2） | 在共享名单里（或创建人、公开）就能在列表、门户、预览中打开，卡片组件正常出数；不看人员密级与大屏密级状态；导出仍按原规则 |
| R24–R31（F3） | 同屏按可信身份授权范围取数；部门编码、资源/密级同时校验、所有读取入口、指标/缓存/撤权、存量转换与回退要求见 F3 |
| R36 部门唯一键（F4） | 各服务的库表、Keycloak、令牌、请求头和接口中的部门值都是 MDM `deptCode`；组织节点 ID 只作 dts-admin 内部外键 |
| R37 组织按来源维护（F4） | MDM 推送的本所组织，其编码、名称、上级只由 MDM 维护；DTS 可新建本地部门，只能位于本所根之下（可多层），使用 `DTS-` 本地编码；MDM 同步不影响本地部门；所有编码不可修改、不可复用 |
| R38 人员部门稳定（F4） | 任何写入路径只写编码；同一用户的部门值不再在编码和 ID 之间变化；每个人员有来源标记；MDM 人员在 MDM 启用时部门由 MDM 维护，MDM 停用时由 DTS 维护，MDM 重新启用时收回并留审计；本地人员（如实习生）的部门在 DTS 维护 |
| R39 写入校验（F4） | 客户端提交的部门值必须是有效编码，否则 422；能从登录上下文取得的部门由服务端取值 |
| R40 存量迁移（F4） | v2.2.1 起遗留的 ID 值全部换算为编码：先出只读报告，ID 与编码重合的值和未知值经人工处理后才能执行；每个库整体执行，改前备份，可从备份恢复；日志表保留原值 |
| R41 无兼容残留（F4） | 发布后不存在“编码或 ID 都认”的匹配逻辑；旧令牌经强制重新登录失效 |
| R42 升级与回退（F4） | 升级按顺序执行，门禁不过不写完成；可从备份回滚并回到旧包运行 |
| R43 组织主数据约定（F4） | 研究所级组织目录（MDM 本所数据加 DTS 本地部门）的字段、两个编码空间、稳定与唯一规则确定成文，可供后续对外主数据服务使用；本期不发布对外 API |
| R44 人员身份不误合并（F4） | MDM 人员以 `userCode`（区分大小写）为 ID，登录名由现有分配器生成；MDM 同步遇到同名的本地账号不自动接管，报告冲突，由管理员确认 |

业务示例、例外与精确预期见 F1 和测试方案；源码当前行为与优化建议分别标注。

## 4. 时间盒、人员与容量

时间盒：**起止日期待排期**，2026-10-21 是规划日期。时间盒尚未结束；交付目标尚未评估。

人员：产品/业务负责人、前端、后端、测试、交付运维均待指派，允许同一人承担多个角色。未获得人员可用时间和历史吞吐，不能承诺完成日期。

粗估：14 个 Task 合计 **30–54 人日**，是基于当前代码面的首轮范围估算，包含设计、开发含相关单元测试、联调、QA、缺陷确认和交付支持；不包括客户等待时间和额外扩展数据库适配。T01/T02 完成后用实际工具链、数据画像和团队吞吐重估。并行安排不等于总人日可以直接折算工期。

| 本期 ID | 产品能力标识 | 本期切片 | 负责人 | 估算 | 状态 |
|---|---|---|---|---|---|
| [F1](features/F1-逆向建模简化与构建稳定性优化/README.md) | `DTS-REVERSE-MODELING`（本次追溯标识） | 既有逆向链路的减操作、规则一致与故障恢复 | 待指派 | 30–54 人日 | DRAFT |
| [F2](features/F2-升级迁移防死锁/README.md) | `DTS-UPGRADE-MIGRATION-SAFETY`（本次追溯标识） | 基于 v3 升级脚本：升级后大屏恢复（首批）与升级迁移防死锁（第二批） | 待指派 | 13.5–22.5 人日 | DRAFT |
| [F3](features/F3-同一大屏按部门显示数据/README.md) | DTS-SCREEN-DEPARTMENT-DATA-SCOPE | 项目执行屏首批按责任部门显示，补齐查询及数据范围控制 | 待指派 | 待 T01 后估算 | DRAFT |
| [F4](features/F4-全平台统一部门编码/README.md) | DTS-DEPARTMENT-CODE-UNIFICATION | 各服务统一部门编码（MDM 编码与 DTS 本地编码）、存量迁移与回退、组织主数据约定 | 待指派 | 20.5–28.5 人日（T01 后复核） | DRAFT |

执行分批：

- **M0 规则与环境基线**：T01/T02/T11。
- **M1 快速修正**：用户看得见、规则已明确、不依赖 D01/D02 的改动，T01 工具核对完成后即可开始：
  - T04 全部（密级完整性；前端主体已提交 `2da3e4adb`，剩余入口展开、未确认计数和后端复核）；
  - T03 中的导入环境前移（A03），同时按 B5 先拆分 `ReverseModelingPage.tsx`；
  - T06 中的集市/主题域分页或搜索（A05）；
  - T07 中的应用线程池饱和行为（A06），T02 只需先定“排队还是拒绝”这一条（D05）。
- **M2 薄切片与规则统一**：T05（D01 粒度键）、T03/T06 其余部分，以及一个小包从确认到导入及构建的真实薄切片，包含正常与失败各一条链路；T07/T08/T09 补到依赖构建和失败恢复。
- **M3 规模、恢复与交付**：T10 容量、T12 故障验证、T13 正式制品、T14 页面与业务验收。

容量不足时减少规模扩展或批次自动拆分候选范围；不取消故障恢复和必要测试，不将未实现项改写为完成。

F2 顺序（见 F2 README §5）：首批大屏恢复——T07 先复现 TC79–TC83 → T09/T10/T12 并行、T11 待 D23 → T07 回归 → T08 首批正式包与现场恢复；第二批防死锁——T01 → T03/T04 与 T02/T05/T06 → T07 回归 → T08；第三条线 PJM 数据重建——T13 → T14 → T15 → T16（T17 推迟 P2）。F1/F2 合计 32 个 Task、52.5–89.5 人日（F1 30–54、F2 22.5–35.5，初估），不是工期承诺。新增 F3 的 8 个 Task 尚未纳入该人日，需另核定容量。F4 的 7 个 Task 初估 20.5–28.5 人日，同样不计入上述合计；顺序为 FR01 修复 → T01 + T06 → T02 → T03/T04 → T05 → T07，F3 的 T02 及之后的编码在 F4/T04 完成后开始。

## 5. Context Ledger

| # | 事实/假设/未决项 | 证据（均锚定上述 SHA） | 影响 |
|---|---|---|---|
| C01 事实 | 当前页面为四步，导入后进入已有构建对话框 | 证据 E01/E02/E10 | T02/T03/T08/T09 |
| C02 事实 | 数据域、明细业务过程、应用集市/主题域的缺失可作为导入草稿警告 | E04，`validateDraftImportCreate` | T02；不能把它们一律改成导入必填 |
| C03 事实 | 维度定义 code 在包级仍必需；未绑定数据域时可暂缓落地定义引用 | E04/E05 | T02/T05 |
| C04 事实（已修复，`2da3e4adb`） | 基线 SHA 上前端要求全部字段同级才算已确认。2026-10-20 按 Codex 复审修复，2026-10-21 提交为 `2da3e4adb`：新增 `modelFieldsClassified`，把“每列都已确认”和“全部同级”分开；混合值显示“按字段设置”；各入口统一按合规下限校验 | E03；S106 F2-T05 文档“2026-10-20：统一密级入口规则（Codex 复审）”一节（同一提交） | T04 只剩入口展开、未确认计数和后端复核 |
| C05 事实 | 分类器统一要求粒度键，模型规则按类型/加载方式判断 | E05 | T02/T05 |
| C06 事实 | 检查/预览任务已持久化，带租约和恢复扫描；应用逐候选事务和失败重试已存在 | E07/E08 | T07；禁止重复建设 |
| C07 事实 | 预览配置冻结和包暂存引用已接入 API；应用再核对预览与当前版本 | E06/E08 | T06 |
| C08 事实 | 构建计划有依赖闭包和 BUILD/REUSE；前端编译并发 5；批次根模型上限 500 | E10/E11 | T08/T10 |
| C09 事实 | 派发已实现结果补查、有限重试、迟到回调隔离相关路径 | E12 | T08/T09/T12；不能直接声称“尚无恢复” |
| C10 事实 | 集市/主题域各只读取前 100 条；可选目录失败会使整份上下文加载失败 | E09 | T03/T06/T10 |
| C11 待验证 | 客户规模、字段脏数据、真实失败率、查询耗时和故障后的最终状态 | 本次未读取业务数据或执行故障注入 | T01/T10/T11/T12 |
| C12 工具缺口 | 未暴露 GitNexus MCP；远程索引登记的 Node/CLI 路径已不存在，未产生图查询证据。前端测试已有可用方式：构建机上用 Docker `node:22-alpine` 容器执行，data-modeling 目录的既有失败已记入基线 | 现状审查 §8；[交付验收基线](it/baseline.md) | 本次仅文档；编码前 T01 恢复 GitNexus 与后端工具、刷新索引并执行 impact；提交前 detect_changes |
| C13 待确认 | 是否允许全量明细无业务键、发布归属的阻断时点、大批次构建准备方式、应用线程池满载时排队还是拒绝 | 规则文档 §6 的 D01/D02/D04/D05（D05 为 M1 先定） | T02；维持现有安全检查直到设计冻结 |
| C14 已决定 | D03 字段密级：只守合规下限。下限 = max(包内声明下限, 上游封存密级)；页面、整包/数据域默认、批量设置、CSV、逐字段确认都只拦低于下限的值；下限以上可显式调高或调低；整包默认不改写单项已确认值 | 用户 2026-10-20 决定；规则文档 §4、§6 | T04/T06；TC16 |
| C15 事实 | 字段密级确认与 CSV 放在“高级选项”里，只有存在重命名映射时才默认展开；密级未确认时用户只看到“请确认发布密级”，找不到入口。由 `2b96e4ec4` 折叠高级选项时引入 | `ReverseModelingInspectionSteps.tsx:461`；现状审查 A10 | T04 |
| C16 事实 | 第二步切换规划只清空映射和归属，不重新检查；而检查任务绑定 planId | `ReverseModelingPage.tsx:633` 的 `onPlanId`；现状审查 A03 | T06 决定换规划时重新检查还是由服务端拒绝旧凭据 |

C17–C27 为 F2 的勘察结果，锚定源码 `9edb9c2f89c413fe4af722fb69877b5106eb2267`（2026-10-22）。

| # | 事实/假设/未决项 | 证据 | 影响 |
|---|---|---|---|
| C17 事实 | platform 与 ingestion 连同一个库 `dts_platform`，同一账号 | `docker-compose.legacy.yml:463-464`（platform）、`:609-610`（ingestion）；`dts-ingestion/.../application.yml:8` | F2/T03/T06 |
| C18 事实 | 两者都用 Liquibase 默认跟踪表；ingestion 只配置了 change-log；platform 从属性读取跟踪表名，两者都能用 `spring.liquibase.database-change-log(-lock)-table` 改名 | `dts-ingestion/.../application.yml:11-12`；`dts-platform/.../config/LiquibaseConfiguration.java:75-76` | F2/T03 |
| C19 事实（84.99 部署库只读统计） | `databasechangelog` 517 行，按 jar 中 changelog 路径归属：ingestion 58 行（orderexecuted 1–358）、platform 459 行（39–519）、不明 0 行；两 jar 仅 `config/liquibase/master.xml` 同路径且都不含 changeset；`filename` 存为 `config/liquibase/changelog/<文件>.xml` | 2026-10-22 只读 SQL，见 `it/baseline.md` F2 节 | F2/T01/T03（D07） |
| C20 事实 | 表无重叠：platform changelog 建 258 张、ingestion 建 18 张；ingestion 主代码不引用 platform 表；platform 只在 `GoldenChainIngestionTaskNormalizer.java:38` 以字符串标签出现 `ingestion_task`，无 SQL | changelog `createTable` 统计；源码检索 | F2/T06；只覆盖管理表/静态命名，动态暂存数据见 C29 |
| C21 事实 | platform 在 Compose 中依赖 ingestion `service_healthy`，由 `96cd6f071`（2026-03-24）从 `service_started` 收紧；platform 启动时没有调用 ingestion 的 runner | `docker-compose.legacy.yml:444-445`；`git log -S` | F2/T05 |
| C22 事实 | 双向同步 HTTP：platform→ingestion `IngestionServiceClient.java`（68 处调用，`/api/ingestion/...`）；ingestion→platform `PlatformInfraClient.java` `:76` 数据源运行时详情、`:103` 回滚完成（已有 `RollbackCompletionOutboxService`）、`:140` 质量预检、`:185/:232` 质量运行、`:312` 血缘、`:449` OpenLineage；`AirflowExecutionSyncService.java:99` 就绪后同步调用 platform | 源码 | F2/T07/T08 |
| C23 事实 | `DTS_INFRA_ENCRYPTION_KEY` 由 6 个服务以环境变量共享，ingestion 用于 `InfraSettingsCryptoService`；与 domain-dts D6 冲突（既有问题） | `docker-compose.legacy.yml:539/661/1018/1080/1160/1212` | F2/T09 |
| C24 事实 | Liquibase 4.29.2：锁是表中一行，每 10 秒轮询、5 分钟超时；持锁进程非正常退出不释放；等锁进程每次轮询后 ROLLBACK | 构建机 `liquibase-core-4.29.2.jar` 反汇编 `StandardLockService` | F2/T04 |
| C25 事实 | 升级工具 v3 的探测、释放、诊断只认 `public.databasechangeloglock` | `upgrade/v3/sql/migration-probe.sql`、`release-stale-lock.sql`、`diagnose.sh` 第 5 段 | F2/T05 |
| C26 待验证 | 现场库的历史归属统计；同库 `CREATE INDEX CONCURRENTLY` 被长事务阻塞是否在现场发生过；`liquibase-sessionlock` 的离线打包、许可证及与 4.29.2 的兼容性 | 未取得现场库副本；未引入依赖 | F2/T01/T04 |
| C27 工具缺口 | GitNexus 仍不可用，同 C12 | 同 C12 | F2 编码前须恢复或记录替代证据 |

C28–C34 为 2026-10-23 本轮 Feature/Task 修订输入，源码观察锚定 `dc4ba4e9c744af8208efd49997410218e537838e`；不是完整影响评审结论。

| # | 事实/规则/待评审项 | 证据 | 消费方 |
|---|---|---|---|
| C28 用户已确认 | ingestion 与 platform 各用独立数据库；不采用同库分 schema 作为最终目标 | 用户 2026-10-23 指示 | F2/T02–T06 |
| C29 源码观察 | ingestion 动态建 `tmp_ingestion_*`，platform 经本地 JdbcTemplate 查询；预检异常有捕获后继续汇总路径 | `StagingTableService:86`、`IngestionQualityBridge:94/121`、`PgStatementExecutor:35` | F2/T01/T13 |
| C30 待评审 | 跨库复制需完整对象和历史核对；非空历史表、保留旧历史或只换镜像均不足以证明可升级/回退 | 本轮需求约束，待现场画像与版本评审验证 | F2/T02/T06/T15 |
| C31 源码观察 | 启动恢复与定时同步有事务内循环和外部调用；无法查询 Airflow 后有进入失败处理的路径 | `AirflowExecutionSyncService:99/154/192/415` | F2/T14 |
| C32 现有机制 | 客户端已有超时/熔断/重试；回滚通知有 outbox；质量触发有持久化尝试、幂等与 after-commit | `IngestionServiceClient`、`PlatformInfraClient`、`RollbackCompletionOutboxService`、`PostIngestionQualityWorkflow*` | F2/T07/T08/T14；避免重建 |
| C33 默认建议 | 原库当前默认 `dts_platform`；新库默认建议 `dts_ingestion`，具体配置键及现场自定义名兼容待评审 | 源码/Compose；用户给出的库名为示例 | F2/T02/T03 |
| C34 工作边界 | 本轮仅更新 Feature/Task 及相关规划引用；随后再评审影响程度与升级方案 | 用户本轮指示 | F2/T02/T15；无代码/运行操作 |

2026-10-23 分库推迟后：C17–C34 保留为已采集事实，“影响/消费方”列中的 `F2/Txx` 指移入 [tbd](../tbd/分库-platform与ingestion独立数据库/README.md) 的原编号；C28 的独立数据库目标已被 C35 推迟。新 F2 使用 C35–C50，源码锚定 `dc4ba4e9c744af8208efd49997410218e537838e`，为静态核对。

| # | 事实/决定 | 证据 | 消费方 |
|---|---|---|---|
| C35 用户决定 | 客户没有服务间隔离、独立部署或单独备份的要求，当前卡点只是升级时的 Liquibase 死锁；分库推迟并移入 tbd，F2 改为共享库上的防死锁 | 用户 2026-10-23 指示 | F2 全部 |
| C36 事实 | ingestion 三个方法在数据库事务内调用外部 HTTP：`AirflowExecutionSyncService.java:99-101`（启动恢复，`:131` 调 Airflow）、`:192-194`（15 秒同步，`:242`）、`:282-284`（60 秒）；`markExecution`（`:340`）在 `:415` 调 platform 血缘，`resolveAirflowFailureMessage`（`:479`）调 Airflow 任务实例/日志 | 源码 | F2/T02 |
| C37 事实 | 启动恢复中 Airflow 查询抛异常（`:154`）后，`:160-177` 把超过阈值（默认 60 分钟）的 running/preparing 执行标为 failed；v3 升级默认 Airflow 保持停止，升级时会触发 | 源码 | F2/T02（D21） |
| C38 事实 | 8 个已发布 changeset 使用 `CONCURRENTLY`（`runInTransaction="false"`）：platform 5 个（`20260724_05`、`20260725_02`、`20260731_01`、`20260815_01`、`20260819_01`），ingestion 3 个（`20260801_01`、`20260801_05`、`20260828_01`）；这类建索引要等同库中更早开始的事务结束 | changelog 检索 | F2/T03/T07 |
| C39 事实 | 三套 Compose 的 dts-pg 未设置 `client_connection_check_interval`、`idle_in_transaction_session_timeout`：`docker-compose-app.yml:1139`、`docker-compose.legacy.yml:150`、`docker-compose.dev.yml` 约 `:1327` | Compose | F2/T04 |
| C40 事实 | platform 依赖 ingestion `service_healthy`（`docker-compose-app.yml:1343-1344`，legacy 见 C21）；v3 apply 与 `steps/07-start.sh` 先 ingestion 后 platform | Compose；v3 | F2 链路分析 |
| C41 事实 | v3 探测 SQL 已输出工作会话等待事件（S 行）与阻塞者（B 行，`pg_blocking_pids`）：`upgrade/v3/sql/migration-probe.sql:3-4,15`；`diagnose.sh:138` 第 5 段按 Liquibase 锁解读 | v3 源码 | F2/T06 |
| C42 事实 | 预检链路 ingestion `IngestionPreCheckResource.java:185` → `PlatformInfraClient.preCheckStagingData` → platform `GovernanceResource.java:1488` → `IngestionQualityBridge.preCheck`；`:121` 规则异常只记 warn，`PreCheckResult` 无未执行计数；ingestion 以 `failedRows > 0` 或 `failedRules > 0` 判 FAILED（约 `:235`）；`pre_check_status` 取值 PENDING/CHECKING/PASSED/FAILED（`IngestionTask.java:125-126`） | 源码 | F2/T05 |
| C43 用户反馈 | 现场已用 v3 脚本（`dc4ba4e9c`）完成升级；升级后大屏打开全是空白，提高用户密级后仍看不到 | 用户 2026-10-23 反馈 | F2/T01/T09 |
| C44 源码观察（被 C45–C50 取代） | 2026-10-23 初步怀疑：大屏无密级快照返回 409，老大屏由 `AnalyticsClassificationUpgradeWorker` 补算，未设密级或来源无法解析会被跳过/失败 | 源码 | 已由复现证据细化 |
| C45 复现事实 | 84.99 用 v3 升级后 8 个旧大屏仍保留原密级（`analytics_screen.classification` 与 `manual_classification_floor`：SECRET 4、CONFIDENTIAL 2、INTERNAL 2），均无 `classification_snapshot_id`；`analytics_screen_access` 为 0 行，创建者均为 gaoxin | `dts_analytics` 只读查询；`screen-clearance.tsv` | F2/T09/T11 |
| C46 源码事实 | 大屏所有权限判断先 `requireCurrentScreen`，失败即 `PermissionSnapshot.none()`，只对未解析来源的草稿给创建者例外（`ScreenPermissionService.java:203-221`）；列表 `GET /api/screens` 经 `listAccessibleScreenIds` 过滤（`ScreenResource.java:132-145`）；预览返回 409（`:2593-2603`）。日志 8 条 `screen_classification_guard_denied` | 源码；analytics 日志 16:48 | F2/T11 |
| C47 复现事实 | 补算：大屏 SQL 经 `/consumers/sql-sources` 解析成功（上游如 `source:a0000000-…-000000000001/schema:public/table:biz_ads_project_fund_kpi`），`/consumers/derive` 拒绝：`Consumer source classification is missing or pending`（`CatalogConsumerClassificationService.derive`）；platform 允许无上游 + `manualFloor` 的派生，无依赖快照不会被判过期（`requireCurrentConsumer`） | 两次接口调用（第二次被拒，未写入）；源码 | F2/T09 |
| C48 复现事实 | `dts_platform.catalog_classification_snapshot` 0 行；旧密级迁移 `catalog_classification_migration_run` 0 次（只有手工接口 `/api/catalog/classification-migrations`）；`catalog_dataset` 133 条、`catalog_table_schema` 99 条旧密级全空，升级前备份中 48 条数据集同样全空；`bi_report_link` 8 条带旧密级（SECRET 4、INTERNAL 2、CONFIDENTIAL 2） | 只读查询；升级前备份 | F2/T10 |
| C49 复现事实 | analytics 补算运行 `upgrade-v2.2.3-legacy-consumers` 状态 FAILED，8 项失败（“Platform classification contract call failed”）；失败项其实每分钟重试（`listPending` 含 FAILED，2026-10-23 读码更正），每次都被同样原因拒绝，迁移项不记录平台原因；`/consumers/*` 的业务拒绝走通用 500（`IngestionClassificationExceptionHandler` 只作用于 `IngestionTaskProxyResource`） | 只读查询；日志；源码 | F2/T09/T10 |
| C50 复现事实 | v3 结果 PASS 并写 `COMPLETE`；`screen-clearance.tsv` 只比较人员与大屏密级，6 个被锁死的大屏标 `OK`；服务 token 两侧一致，数据源关联正常（analytics 库 1 → platform `数仓 (biadmin)`） | `/data/dtsbackup/20261023/evidence/fix-platform-ingestion-apply-20261023-162115-2250983` | F2/T12 |

2026-10-24 新增 F3：C51–C58 锚定源码 97c295a402b978219f594efc8cfa0739f2caa412，与上述历史基线分别记录。细节及源码链接见 [F3 §3](features/F3-同一大屏按部门显示数据/README.md#3-当前架构证据与缺口)。

| # | 事实/假设/未决项 | 证据 | 影响 |
|---|---|---|---|
| C51 需求 | 不同部门人员共用一屏，按真实登录人显示授权数据 | 用户 2026-10-24 指示 | F3/R24–R31 |
| C52 源码事实 | 登录部门可传递，分析侧有单部门 EQ 策略规划基础 | F3/E01/E02 | F3/T01/T02 |
| C53 源码事实 | 发布 policyRefs 是密级快照 UUID，未接通部门规则 | F3/E03 | F3/T02/T03 |
| C54 源码事实 | 旧 SQL/dataset 查询只生成 legacy hash，不执行部门过滤规划 | F3/E04 | F3/T03/T05 |
| C55 源码事实 | 统一网关缓存已有身份上下文；预热仍有直接 runNative 路径 | F3/E05/E08 | F3/T03；不能假设全入口已隔离 |
| C56 源码事实 | 平台已有行过滤规则接口，但不能据此宣称自动绑定当前部门 | F3/E06 | F3/T02；复用现有权限真相 |
| C57 数据/规则待确认 | PJM 的部门名称、责任/协作关系和组织编码须映射；旧 ODS 缺列/缺表未解决 | F3 §2/§3；既有项目导入验收记录 | F3/T01/T04/T06 |
| C58 约束 | 密级、数据范围及大屏权限分别校验，安全回退不得重新开放全量 | F3/R26/R30；F3 评审 RV02/RV07 | F3/T02/T07/T08 |
| C59 复现事实 | 两次构建（candidate `7aba8df1…`、`ae8854da…`）中 `ods_*_v2` 共 10 个模型在 `dts_schema_only` 宏报 `MODEL_SCHEMA_STRUCTURE_MISMATCH: column count` 或 `: _dts_source_system`，stg/dwd/dws/ads 全部 SKIPPED；platform 记 `MODEL_DBT_BUILD_RESULT_FAILED` | 84.99 `dts-dbt:/opt/dbt/.dts-scoped-runs/<candidate>/target/run_results.json`；platform 日志 2026-10-24 11:21、18:21 | F2/T15 |
| C60 复现事实 | `biadmin.public` 中 10 张旧 ODS：业务字段的名称、顺序、类型与新包声明完全一致。budget、risk_info、risk_measure、tech_state_measure 4 张没有任何 `_dts_*` 字段，且 0 行；其余 6 张 `_dts_*` 全是 `varchar(500)` 并带 06patch 写入的常量默认值，各 10–50 行，最大值长度 64。宏要求复用表时结构完全一致（`services/dts-dbt/macros/dts_schema_only.sql:47-85`），规范见 `DtsOdsTechnicalColumns.java:79-97` | `biadmin` 只读查询；新包 `target/catalog.json` | F2/T15 |
| C61 复现事实 | 6 个 06patch 旧视图 `stg_pm__*_v2` 引用旧 ODS 的 `_dts_source_system`、`_dts_import_time`、`_dts_source_table`；改列类型或删表前须先处理这 6 个视图。没有其他对象依赖这 10 张表 | `pg_depend` 只读查询 | F2/T15 |
| C62 对比事实 | v4（`s10/v4/pjm/dbt_model`）对新包（`s10/it/pjm/models/current`），去掉 config 与注释：53 个 dim/dwd/dws/ads 完全相同；10 个 stg 只把 `source('pm_ods_v2', …)` 改为 `ref('ods_*')`、`parse_date_safe` 改名为 `pjm_parse_date`（宏体逐字节相同）；物化/alias/schema 配置 0 差异；其他宏相同；`dbt_project.yml` 只是 YAML 写法不同；yml 只有测试统一为 WARN。新增 10 个 ODS 模型（`dts_schema_only`） | 本地逐文件归一化比对 | F2/T14 |
| C63 复现事实 | 旧库 46 个 PJM 对象的列名、顺序、类型与新包 catalog 完全一致（旧库是 v4 构建）。用新包 manifest 中的编译 SQL 在旧库上逐层重算（每层读旧库现有上游，`BEGIN READ ONLY`），与旧表逐行比对：6 stg、18 dim、6 dwd、6 dws、10 ads 行数与内容全部一致，唯一差异是 dwd 的 `etl_time`；另 17 个模型旧库没有 | 84.99 只读对账（临时脚本，未入库；T14 正式化） | F2/T14/T16 |
| C64 复现事实 | 旧库从未构建出 budget、risk_info、risk_measure、tech_state_measure 四条链（stg 起全无），原因同 C60：旧 ODS 缺追踪字段且为空。“项目总览”大屏引用 `biz_dwd_budget_v2`、`biz_dws_risk_monthly_v2`，所用列在新模型中都存在；这些组件在旧版本里一直为空 | `dts_analytics.analytics_screen.components_json` 只读解析 | F2/T16 |
| C65 源码事实 | 8 张大屏只读 16 张 `biz_*` 表，不读 ODS/stg；dwd/dws/ads 全部 `materialized='table'`，每次构建从 ODS 全量重算并替换同名表；月份来自 Excel 业务日期（如 `plan_date`、`snapshot_date`），模型不按导入批次去重；10 个 dwd 用 `current_date` | 新包模型 SQL；大屏 JSON | F2/T16/T17 |
| C66 源码事实 | 文件接入只支持 `full_refresh`；但目标绑定模型时写入方式为 `append_existing_model`（`IngestionTaskService.java:1411-1416`），禁止自定义 `preSql`/`postSql`（`AddaxJobService.java:1465-1476`），全量刷新的旧批次清理被跳过（`AddaxJobService.java:152-153`）。同一份 Excel 导两次，行数翻倍。接入回滚第一级会清空任务目标表（`DataRollbackService.java:149-172`，`POST /api/ingestion/rollback/execute`） | 源码 | F2/T16 |
| C67 源码事实 | 平台目录 JDBC 同步扫描除系统 schema 外的全部 schema（`JdbcCatalogSyncService.java:1652-1676`）；旧 ODS 在 `dts_platform.catalog_dataset` 已有 51 条登记（`public` 34、`source` 17） | 源码；`dts_platform` 只读查询 | F2/T15 |
| C68 复现事实 | 构建规划只依据平台自己记录的关系证据（`ModelMaterializationPlanRelationPort`），不识别 06patch 留下的同名物理表；“缺失上游一并构建”会在 ODS 为空时把下游一起算出并替换 | 源码 `ModelMaterializationPlanService.java:92-140` | F2/T17 |
| C69 复现事实 | analytics 中 06patch 手工导入的“数据仓库 (biadmin)”（id 1，租户为空，`details_json` 带 `platformDataSourceId`，无数据湖标记）使数据湖初始化、语义发布目标与导入分析都报 `ANALYSIS_LEGACY_SOURCE_UNRESOLVED` | 84.99 analytics 日志与 `dts_analytics` 只读查询 | F2/T13 |
| C70 用户决定 | 现场是 v4，v3 不考虑；只处理 PJM；EQP 是 v2.2.3 新增且现场无数据，忽略；财务等现场重建 | 用户 2026-10-25 | F2/D26 |
| C71 数据事实 | 仓库 `s10/it/pjm/testdata/project-management/` 的 10 份 Excel 即旧库导入用的文件：抽查 3 份，SHA256 前 12 位与旧 ODS `_dts_file_hash` 一致（`e4ec4c15f7de`、`e9c3a98d2f08`、`5cf1c044a9dc`） | `sha256sum`；`biadmin` 只读查询 | F2/T16 演练 |
| C72 源码/数据事实 | 新包 stg 把 ODS 自增 `id` 映射为 `source_row_id`、`_dts_import_time` 映射为 `imported_at`；dwd 输出 `source_row_id`、`source_imported_at`、`source_system`、`source_table`，其中 `node_id`、`issue_id`、`risk_id`、`tech_state_id` 是“前缀 + `source_row_id`”（如 `biz_dwd_project_node_v2.sql:44`），其余 ID 由业务字段 md5 生成；dws/ads 不含这些列。重新导入后这些列必然变化；接入回滚第一级用普通 `TRUNCATE`，不重置自增序列。84.99 上大屏、卡片及 `biadmin`/`dts_analytics`/`dts_platform` 中 PJM 模型以外没有任何表或内容引用这些 ID；旧 ODS 的 `_dts_row_number` 全部有值 | 新包模型 SQL；三库只读查询 | F2/T14/T16，D31 |
| C73 源码/数据事实 | 只有 9 个 dwd 使用 `current_date`（预算 dwd 不用），10 个 dwd 都以 `now() AS etl_time` 记录构建时间；stg/dws/ads 不用日期函数。84.99 旧 dwd 的 `etl_time` 全部是 2026-10-23，库时区 `Asia/Shanghai` | 新包模型 SQL；`biadmin` 只读查询 | F2/T14/T16，D28 |
| C74 用户确认 | 现场没有外部系统引用 PJM 明细 ID（`node_id`、`issue_id`、`risk_id`、`tech_state_id` 等），重建后取新值可接受 | 用户 2026-10-25 | F2/D31 |

2026-10-26 新增 F4：C75–C90 锚定本地同步副本 `cfb56540b`。这些文件与 F3 基线 `97c295a` 相比没有变化。

| # | 事实/假设/未决项 | 证据 | 影响 |
|---|---|---|---|
| C75 源码事实 | Keycloak `dept_code` 有两条写入路径：MDM 同步写组织编码；DTS 新建、更新、审批用户时写组织节点 ID | `KeycloakUserProvisioningService.java:87`、`KeycloakUserAttributesMapper.java:32`；`AdminUserService.java:2490-2498`（调用处 3988/4097/4137/4202）；`user-management.modal.tsx:258-260` | F4/T03 |
| C76 历史事实 | 写 ID 的逻辑自 v2.2.1 起存在：前端 `d233b74d0`（2025-10-08）、后端 `bae89f31e`（2025-10-28）；v2.2.1、v2.2.2、06patch、v2.2.3 都有 | 各标签与分支的 `git grep` | F4/T05/T06 |
| C77 源码事实 | 手工新建组织与“未分配”节点不设编码；Keycloak 组属性只有 `dts_org_id` | `OrganizationService.java:199`、`:288`、`:718` | F4/T02 |
| C78 源码事实 | MDM 组织同步按编码更新或插入，不处理库中无编码的节点，也不处理 MDM 已删除的组织；`dts.mdm.gateway.enabled` 默认 `true`，上游地址默认是占位值，`root-code` 默认 `"90"` | `OrganizationService.java:99`；`MdmGatewayProperties.java:15/35/126` | F4/T02 |
| C79 源码事实 | `organization_node.dept_code` 为 `varchar(128)`；唯一约束 `uk_org_node_dept_code` 区分大小写，而同步时按大写去重 | `20251117-01_org_mdm_fields.xml:13/21`；`OrganizationService.java:103-113` | F4/T02 |
| C80 源码事实 | admin 用户镜像先按编码、再按 ID 解析部门，组织无编码时保留 ID；`scope_org_id`、`owner_org_id` 是节点 ID | `AdminUserService.java:2273-2295`；`AdminApiResource.java:7679` | F4/T03 |
| C81 源码事实 | 平台判断资产归属是字符串精确比较；另有四处“编码或 ID 都认”的兼容代码；06patch 中这两处行为相同（回退参考） | `AssetPermissionService.java:133`；`OrganizationVisibilityService.java:112-117`；`CatalogOwnerDirectory.java:90-103`；`governanceOwnerModel.ts:30-46`；`deptService.ts:24-31` | F4/T04/T06 |
| C82 结构事实 | 持久化部门值的表：admin 7 张、platform 41 张、analytics 6 张、ingestion 1 张（Liquibase 扫描，T01 对实际库复核） | 各服务 `config/liquibase` | F4/T05 |
| C83 源码事实 | 已有“预览、执行、回滚”迁移模式及接口 | `CatalogAssetNormalizationMigrationService.java:62/87/219`；`/api/catalog/asset-normalization-migrations` | F4/T05 |
| C84 源码事实 | 由客户端提交部门值的写入口：platform web/rest 约 25 处（如 `AssetOwnershipResource.java:137-139`、`CatalogResourceHelper.java:1003`）；analytics `ExploreSessionService.java:76` 从请求体取部门 | 静态检索 | F4/T04 |
| C85 源码事实 | forward-auth 原样输出 `X-DTS-Dept-Code`；`PlatformContext` 优先读可伪造的 `X-DTS-Dept`（FR01） | `ForwardAuthResource.java:124`；`PlatformContext.java:15` | F4/T04 |
| C86 用户决定 | 现场必须接入 MDM；DTS 后续在所内为其他应用提供主数据服务；F4 按完整统一、不留缺陷的方式规划 | 用户 2026-10-26 | F4/D33 |
| C87 用户决定 | 部门数据范围以 dts-admin 主数据为核心依据；admin、platform、Keycloak 统一用 `deptCode` | 用户 2026-10-25（D-F3-01/02） | F3；F4/D34 |
| C88 配置事实 | 库名与 realm 由部署配置决定：compose 中 admin 用 `PG_DB_DTADMIN`，platform 与 ingestion 同用 `PG_DB_DTPS`，analytics 用 `PG_DB_ANALYTICS`，Keycloak 用 `PG_DB_KEYCLOAK`；realm 来自 `KC_REALM` / `OIDC_ISSUER_URI`。现场使用 `docker-compose.legacy.yml`；脚本与 SQL 不得写死这些值 | `docker-compose-app.yml:90/618/811/867/1433`；`init.sh:1221-1260` | F4/T01/T05/T06 |
| C89 用户决定 / 源码事实 | MDM 的范围是整个集团 / 公司 / 研究院，DTS 的范围是研究所（二级单位）；DTS 可新建本地部门（不常用）和本地人员（如实习生）。源码中人员来源类型为 `PersonSourceType`（`MDM`/`MANUAL`/`EXCEL`/`API`），MDM 人员同步按用户名匹配 Keycloak 用户 | 用户 2026-10-26；`PersonSourceType.java`；`KeycloakUserProvisioningService.java:89`；`PersonnelImportService.java:481` | F4/D35/D36/D41/D42 |
| C90 用户决定 / 源码事实 | 用户 2026-10-26 答复：本地部门只在本所根下（可多层）；返聘人员在 MDM 停用期间部门由 DTS 维护；用户名即人员 ID，本地用户名与 MDM ID 分开、转正时手动关联；MDM 只推送本所数据；`DTS-` 前缀不冲突。源码：MDM 新建账号先禁用，MDM 状态只同步到 `mdm_enabled`、不决定登录；`person_profile.last_source_type` 只有 setter、无写入点；按用户存放的归属与授权列 admin 约 8 张表、platform 约 28 张、analytics 约 12 张（Liquibase 扫描，不含创建人等历史列） | 用户答复；`KeycloakUserProvisioningService.java:113-115`；`PersonnelImportService.java:520-536`；`PersonProfile.java:206`；各服务 `config/liquibase` | F4/D35/D36/D42/D43；F4/T03/T09 |
| C91 源码事实 / 用户决定 | Codex 复核 F4 后核对（2026-10-26）：① Keycloak 登录名由 `KeycloakUsernameAllocator` 从人员编码生成，现场约定只差大小写的 `userCode` 是两个账号，撞名者加 `.<36 进制>` 后缀；占用者没有人员编码时直接认领，带后缀的账号不能用原编码登录；`admin_keycloak_user.username`、`person_code` 均为 `varchar(64)`。② platform 只按 `portal_sessions` 校验令牌，会话默认 30 分钟滑动续期；会话带 Keycloak 刷新令牌时续期失败才会失效，不带时一直续期。③ realm `editUsernameAllowed=false`。④ `asset_grant` 唯一约束 `uq_asset_grant_asset_grantee_perm(asset_type, asset_id, grantee_type, grantee_id, permission)`。⑤ 下游部门列长度不一：多数为 `varchar(64)`，部分为 128，`organization_node.dept_code` 为 128。⑥ 现有 `syncFromMdm` 只新增和更新，不停用推送中未出现的组织。用户决定：D43 改为按人员 ID 判断同名；推送中未出现的组织只报告、不停用 | `KeycloakUsernameAllocator.java:61-79`、提交 `db17adfda`、`b5ad4f860`；`AdminKeycloakUser.java:29/58`；`PortalOpaqueTokenIntrospector.java:29`、`PortalSessionRegistry.java:34-39`、`KeycloakAuthResource.java:806-808`；`services/dts-keycloak/realm-dts.json`；platform liquibase `asset_grant`；各服务实体 `@Column`；`OrganizationService.java:99`；用户 2026-10-26 | F4/D38/D42/D43；F4/T02/T03/T05/T06/T09 |
| C92 用户决定 / 源码事实 | 2026-10-26：① 用户同意精简 F4：去掉本地人员关联转移（原 T09）、本地用户名规则和通用迁移框架，存量迁移用升级脚本加备份表（D44）；实习生转正、返聘属小概率事件，由管理员手工处理。② F3/F4 不修改 PKI 登录；生产只用证书登录，口令登录（`PLATFORM_WEBAPP_PASSWORD_LOGIN_ENABLED` / `ADMIN_WEBAPP_PASSWORD_LOGIN_ENABLED`）只在测试环境开启（D45）。③ 只差大小写的 `userCode` 是两个人，更正 `db17adfda` 与 C91 中“标记部门变更”的说法；Keycloak 26.3.4 用户名转小写保存、查找不区分大小写；PKI 登录取证书 CN 交给 Keycloak 换令牌，若 CN 区分大小写，第二个人会登录成第一个人，记为已知风险，F3/F4 不处理。④ DTS 部署在研究所，`ROLE_INST_LEADER` 为研究所领导、`ROLE_INST_DATA_OWNER` 为研究所数据管理员，平台资产权限已按全所授权。⑤ 返聘时管理员在 dts-admin 把 MDM 中为禁用的人设为可用；用户管理已有“账号状态 + 院级状态”筛选 | 用户 2026-10-26；84.99 容器内 `keycloak-model-jpa-26.3.4.jar`（`UserAdapter`、`JpaUserProvider`）与 Keycloak 库只读查询；`KeycloakApiResource.java:3420-3455`；`AssetPermissionService.java:118-129`；`KpiRow.tsx:13-15`；`user-management.tsx`（`595b18d3a`） | F4/D36/D41/D43–D45；F3 |
| C93 复现事实 | 06patch 共享正常：25.38 上 xiezm 把大屏 21 以“可管理”共享给 gaoxin 后 gaoxin 能修改和打开（审计 2026-10-26 14:09–14:21）。v2.2.3 收紧三处：密级快照不是最新的大屏只有创建人可见；所有共享与创建人都要人员密级 ≥ 大屏密级；大屏内卡片取数要人员密级 ≥ 卡片密级。84.99 大屏 2、4 升级时按老密级保留，编辑保存后变为 `BLOCKED_UPSTREAM`、快照为空 | `dts_admin.audit_entry`；`asset_grant`；`analytics_classification_migration_item`；`ScreenPermissionService.java:203-224`、`AnalyticsConsumerClassificationService.prepareScreenDraft` | F2/T18 |
| C94 用户决定 | 大屏访问不受人员密级限制，与 06patch 一致；卡片组件只在大屏内放开；导出保持现状；同日补充发布也放开 | 用户 2026-10-26 | F2/D46 |

## 6. 依赖、节奏与责任

| 依赖 | 输入与最晚到位点 | 责任/处置 |
|---|---|---|
| S106 的既有导入能力 | 以当前源码为准；持久任务、配置冻结和批次交付已经实现，不依据旧 DRAFT 文档重复开发 | T01 核对并记录实际边界；S106 未验收项不在此计完成 |
| S104 F13/F14/F15 与 S105 F3/F4/权限轨道 | 同一构建、候选、运行和维护权接口；在 T02 设计冻结前对齐 | 后端负责人待指派；只维护一份状态与写入职责 |
| 真实工具链与测试数据 | 远程 JDK/Maven、GitNexus、可重复使用数据库、账号及可操作测试模型；前端测试已可用（见 baseline） | T01/T11；最晚 T12 首条集成前 |
| 正式测试与部署环境 | 测试包、受测 SHA、登录、来源资产、Airflow/dbt、权限与回滚资料 | T13/T14；部署、升级或重跑 init 前用户确认 |
| 业务/运维验收参与者 | 明确验收人及可用时间 | T14；代理测试不能代替业务方签字 |
| F2 现场运行目录 | 现场 v3 运行目录与当时的诊断输出；最晚 F2/T02 开工前 | F2/T01；只读 |
| F2 隔离 PG | 84.99 独立 PG 17.6 容器与独立 Compose 项目，允许故障注入；最晚 F2/T07 复现前 | F2/T07；不在正式容器上注入故障 |
| F2 大屏复现数据 | 84.99 升级前备份与证据目录（`/data/dtsbackup/20261023/evidence`），已具备 | F2/T07；隔离项目使用，不动正式容器 |
| F2 正式部署与现场升级 | T02–T07 完成后的正式包；部署 `/data/dts-stack` 与现场升级前用户确认 | F2/T08 |
| F3 业务与数据基线 | 责任部门口径、双部门与研究所领导测试身份、PJM 部门名称对照、13 个查询清单、来源可用性；最晚相关编码/执行前 | F3/T01/T06，已有 gaoxin 登录不代表双账号验收基线 |
| F3 统一权限和正式包 | 结构化范围接口、首批两条路径与其他入口拒绝、部门变更撤销会话及安全回退；不额外建设授权体系 | F3/T02–T08；见 F3 分阶段顺序，部署另核对授权 |
| FR01 身份头伪造修复 | 独立修复，先于 F4/T04 与 F3；如未单独立项，则并入 F4/T04 | 见 [F3 草稿复核](it/20261025-f3-draft-review.md) FR01 |
| F4 现场只读画像 | 目标环境只读访问授权、MDM 编码格式与样本、存量规模（决定 D44 是否成立）；最晚在 F4/T02 编码前 | F4/T01；环境参数从运行配置读取（C88） |
| F4 正式交付与现场升级 | F4/T02–T05 完成后的正式包；现场升级、Keycloak 改写、强制重新登录与重启 dts-admin 前须经用户确认 | F4/T05/T07 |
| F3 启用依赖 F4 升级 | F3 在现场启用的前提是 F4 升级已写 `DEPT_CODE_UNIFIED=COMPLETE`；F4 回滚时 F3 的受限大屏同时停用 | F4/T05；F3/T07 |
| F3 依赖 F4 | F3/T02 及之后的编码以 F4 的编码约定与写入校验为准 | F4/T04 完成前 F3 不开始编码 |

F1 关键路径：T01/T02 → T05/T06 的其余实现 + T03 其余部分 → T07/T08/T09 → T12 → T13 → T14。M1 快速修正（T04、A03、A05、A06）不在关键路径上，T01 工具核对完成后即可开始，不等 D01/D02。T11 随设计启动，T10 的数据规模和查询基线与开发并行。实际集成依赖对应组件和授权测试环境；不要等全部任务完成后才第一次联调。

## 7. 需求—设计—任务—测试追溯

| 需求 | 设计依据 | Task | 用例 | 实际结果 |
|---|---|---|---|---|
| R01 | 必填规则、类型决策表 | T02/T04/T05 | TC03–TC11、TC15–TC16、TC18 | NOT_RUN |
| R02 | 界面简化、问题列表与上下文加载 | T03/T06 | TC01–TC02、TC12–TC14、TC40 | NOT_RUN |
| R03 | 上下文变化与失效表 | T05/T06 | TC02、TC10、TC17–TC26 | NOT_RUN |
| R04 | 事务、幂等和恢复表 | T07 | TC27–TC32 | NOT_RUN |
| R05 | 构建计划与派发恢复 | T08 | TC20、TC26、TC33–TC36 | NOT_RUN |
| R06 | 分阶段结果与恢复动作 | T09 | TC29、TC35–TC38 | NOT_RUN |
| R07 | 非功能预算、正式制品和回归 | T10–T14 | TC03、TC12–TC14、TC16、TC31、TC39–TC40 | NOT_RUN |
| R08–R15 | 分库，已移入 tbd | — | TC41–TC68（tbd） | 推迟 |
| R16 | F2 README §2 | F2/T02/T03/T07 | TC69–TC71 | NOT_RUN |
| R17 | F2 README §2 | F2/T04/T07 | TC72/TC73 | NOT_RUN |
| R18 | F2 README §2 | F2/T06 | TC74 | NOT_RUN |
| R19 | F2 README §2 | F2/T05 | TC75/TC76 | NOT_RUN |
| R20 | F2 README §2 | F2/T02 | TC77 | NOT_RUN |
| R21 | F2 README §2.1 | F2/T09/T10 | TC79/TC80 | NOT_RUN |
| R22 | F2 README §2.1 | F2/T11 | TC80 | NOT_RUN |
| R23 | F2 README §2.1 | F2/T10/T12 | TC81–TC83 | NOT_RUN |
| R16–R23 | 正式交付 | F2/T08 | TC78 | NOT_RUN |
| R32 | F2 README §3 | F2/T16 | TC87/TC91 | NOT_RUN |
| R33 | F2 README §3 | F2/T15/T16 | TC85/TC86/TC87/TC92 | 隔离 PG 通过（TC85 部分、TC86、TC92 主要状态）；84.99 演练 NOT_RUN |
| R34 | F2 README §3 | F2/T14/T16 | TC84/TC88/TC89 | TC84 84.99 只读 PASS + 隔离 PG；TC88/TC89 仅脚本侧通过 |
| R35 | F2 README §3 | F2/T13 | TC90 | 84.99 已部署，登记接管通过；大屏查询待页面验收 |
| R45 | F2 README §3 | F2/T18 | TC93 | 源码与单测通过；`27735cb71` 已出包并部署 84.99，接口冒烟通过；页面验收 NOT_RUN |
| R24–R31 | F3 README §2–§6 | F3/T01–T08 | F3-TC01–F3-TC25（it/f3-test-plan.md） | NOT_RUN |
| R36 | F4 README §2–§4 | F4/T02–T05 | F4-TC08/TC09/TC11/TC13（it/f4-test-plan.md） | NOT_RUN |
| R37 | F4 README §2/§4/§5 | F4/T02 | F4-TC01–TC03、TC20 | NOT_RUN |
| R38 | F4 README §2/§4/§5 | F4/T03/T05 | F4-TC05–TC07、TC14、TC21 | NOT_RUN |
| R39 | F4 README §4 | F4/T04 | F4-TC10 | NOT_RUN |
| R40 | F4 README §3/§4 | F4/T05 | F4-TC12–TC15、TC22、TC23 | NOT_RUN |
| R41 | F4 README §1/§4 | F4/T03/T04/T05 | F4-TC09/TC11 | NOT_RUN |
| R42 | F4 README §5 | F4/T05/T07 | F4-TC15–TC18 | NOT_RUN |
| R43 | F4 README §4 | F4/T02 | F4-TC04、TC20 | NOT_RUN |
| R44 | F4 README §2/§4/§5 | F4/T03 | F4-TC19 | NOT_RUN |

用例列为主要验证条件；完整覆盖按 IT 用例矩阵与 T10 细化结果核对（一个用例可对应多个需求）。

## 8. Gate Registry

| Gate | 内容 | 状态 | 当前证据 | 缺口与任务 |
|---|---|---|---|---|
| G0 | 需求、领域、运行及验收基线 | GAP | 当前源码审查与本计划；F2 有源码静态核对、用户反馈与 84.99 复现证据（C35–C50） | 工具、账号、可重复数据、真实运行基线未核验；T01/T11。F2：现场升级结果与卡锁证据未取得、GitNexus 缺口；F2/T01。F4：现场部门数据画像未执行；F4/T01 |
| G1 | 阶段规则、设计、容量、测试与预算 | GAP | 本目录提供设计初稿和测试条件；D03 已决定；F2 需求与 TC69–TC83 草案；D22 已同意 | D01/D02/D04/D05、容量、SLO/查询基线及接口细节待 T02/T10/T11 冻结。F2：D16 已决定，D17–D21 待开工前确认，预算阈值待 T07 实测。F4：D33–D37、D41–D45 已定，D38–D40、编码字符集与 D44 的前提（存量规模）待 F4/T01 确认 |
| G2 | 实现、开发验证、review | PENDING | 未实施 | T03–T10/T12；F2/T02–T06、T09–T12；F4/T02–T05 |
| G3 | 正式交付、兼容与恢复方案 | PENDING | 未构建/打包/发布 | T13；正式配置与同提交制品一致性。F2/T08：正式制品与手册。F4/T05：迁移脚本、升级顺序与回退 |
| G4 | QA、页面/业务验收及运维 | PENDING | 未执行 | T14；含缺陷确认、Chrome 95、运行手册。F2/T07/T08：隔离复现、现场升级验证与 `om.html`。F4/T07：页面验收与 84.99 升级演练 |

设计、探索与测试设计可在输入明确时开始；不依赖真实部署基线的文档工作可以继续。开发任务满足对应 Ready 条件后再启动，不将 G0/G1 缺口静默跳过。

## 9. 完成与本次交付记录

Sprint 结构统计：**4 Feature、47 Task**。F1/F2 共 32 项（F2 于 2026-10-25 增加 T13–T17，2026-10-26 增加 T18），状态以原任务单及既有 IT 执行记录为准，本轮不重新判定；F3 新增 8 项：READY=2（T01/T06，仅设计可开始），DRAFT=6，IN_PROGRESS/DONE/BLOCKED=0；F4 新增 7 项：READY=2（T01 只读画像、T06 测试设计），DRAFT=5，IN_PROGRESS/DONE/BLOCKED=0。不得把早期“未实施”规划说明覆盖到已形成的 F2 运行证据，也不得将 F3 方案写成已实现。

| 阶段 | 本次结果 |
|---|---|
| 源码/测试 | 已完成有边界的静态代码审查与规划文档；业务测试未执行 |
| 正式构建/交付包 | NOT_RUN |
| 容器部署 | NOT_RUN |
| 真实页面/业务验收 | NOT_RUN |

**2026-10-25 F2 PJM 数据重建与发布**（源码 `8f5438245`）：

| 阶段 | 结果 |
|---|---|
| 源码/测试 | T14–T16 已提交（v3 离线全套、隔离 PG 20 项通过）；T13 analytics 17 项、S10DC-193 admin 44 项在同一 SHA 复测通过 |
| 正式构建/交付包 | analytics + admin 单镜像交付包，`/data/dts-releases/s107-f2-t13-20261025-162241` |
| 容器部署 | 84.99 只重建 analytics、admin，均 healthy；T13 登记接管与 S10DC-193 菜单迁移核对通过 |
| 真实页面/业务验收 | NOT_RUN（菜单树、大屏查询、TC87 演练） |

详见 [发布记录](it/20261025-f2-t13-deployment.md)。

收尾时按真实结果更新：目标差异、未完成原 Task、缺陷及责任、后续时间盒、回顾行动。Task 完成数量不能代替 Feature 验收；旧 Sprint 的代码完成也不能代替本 Sprint 的运行证据。

## 10. 修订记录

**2026-10-21 按 review 意见修订**（仍为规划文档，未改业务代码）：

- 记录 T04 与本地未提交的密级修复的重叠（C04）：T04 缩为剩余项，估算 1–2 → 0.5–1 人日，状态改为 READY。
- 记录 D03 已决定（C14），并据此改写规则文档 §4/§6、步骤设计 S07、TC16 和非功能预算的密级条目。
- 新增现状审查 A10：字段密级入口被折叠（C15）。
- 新增决策 D05：应用线程池满载时排队还是拒绝，作为 M1 先定。
- 执行分批改为先交付 M1 快速修正（§4）。
- T03 计入 B5 文件行数约束和组件拆分，估算 3–5 → 3.5–6 人日。合计仍为 30–54 人日。
- A03 的“换环境是否需重检”改为源码事实（C16），交 T06 决定。
- 交付基线补充前端测试执行方式和 data-modeling 既有失败名单。
- 修正 §7 追溯表的用例归属。
- 14 个 Task 重复的通用约束移到 F1 README。

**2026-10-22 新增 F2-platform与ingestion迁移与数据层解耦**（仍为规划文档，未改业务代码）：

- 起因：用户提出“platform、ingestion 为什么绑定这么紧、怎么解耦”，现场升级反复卡在 Liquibase 锁。
- 新增解耦设计 `assets/05`、F2 README 与 12 个 Task、需求 R08–R13、账本 C17–C27、用例 TC41–TC56、F2 非功能预算与基线；§1、§3、§4、§6–§9 与队列同步。
- 原“本 Sprint 只放一个 Feature”的说明改为两个独立 Feature；F2 不在 F1 关键路径上。
- C19 来自 84.99 部署库的只读统计，未改动任何运行环境。

**2026-10-21 回填**：密级修复已在构建机开发目录提交并推送为 `2da3e4adb`；C04、A01、E03、规则 §4/§6、T04、F1 README、baseline 和队列中的“未提交”改为该 SHA。


**2026-10-23 F2 改为独立数据库 Feature/Task 草案**：

- 用户目标已确认：platform 保留原库，ingestion 使用独立库；默认名建议 `dts_ingestion`。原同库分锁表/分 schema 方案不再作为实施主线。
- 沿用 F2 产品标识与既有编号，重写 T01–T12 的目标、输入、工作内容和验收；T03/T06 文件名随职责调整。
- 新增 T13 跨库质量预检、T14 启动/Airflow 恢复、T15 后续升级方案评审；补 R14/R15、C28–C34 和 TC57–TC68，已有 F2 用例按独立库目标修订。
- 当前合计 29 Task；F2 15 项、30–52 人日为影响评审前初估，整体 60–106 人日，不是排期。
- 本轮仅编写规划文档；随后先评审影响程度，再评审升级方案。开发、测试、构建、部署和页面验收未在本轮执行。

**2026-10-23 分库推迟，F2 改为升级迁移防死锁**（规划文档，未改业务代码）：

- 起因：用户确认客户没有分库相关的强制要求，当前卡点只是升级时的 Liquibase 死锁。
- 新建 `worklog/v2.2.3/tbd/`，把独立数据库 Feature（README、T01–T15、`assets/05`、IT §6、nfr 与 baseline 的 F2 节、需求与追溯）整体移入 `tbd/分库-platform与ingestion独立数据库/`，附推迟前的评审意见。
- 新 F2：8 个 Task、7–11.5 人日；需求 R16–R20、决策 D16–D21、账本 C35–C42、用例 TC69–TC78。R08–R15、D06–D15、TC41–TC68 留给 tbd，不复用。
- Sprint 合计 22 Task、37–65.5 人日（初估）。开发、测试、构建、部署与现场验证均未执行。

**2026-10-23 F2 收尾：以 v3 升级脚本为前提**（规划文档，未改业务代码）：

- 用户确认现场已用 v3 脚本升级成功，但升级后大屏全是空白、提高用户密级无效（C43）；F2 明确以 v3 脚本为基础完善，tbd 中的分库方案不再跟进。
- 新增 F2/T09 升级后大屏空白排查与修复、需求 R21、账本 C43/C44、用例 TC79；T01 改为成功证据留档与卡锁归因，T08 交付含 v3 工具包。
- Sprint 合计 23 Task、38–68.5 人日（初估）。开发、测试、构建、部署均未执行；大屏原因待现场只读确认。

**2026-10-23 F2 扩充：升级后大屏恢复**（规划文档，未改业务代码）：

- 用户在新老版本服务器复现：升级后大屏管理页看不到任何大屏。复现证据确认：旧大屏原密级仍在，但 v2.2.3 要求大屏有密级快照才可见（含创建者），补算因数仓表未定级被 platform 拒绝且不重试；平台旧密级迁移只有手工入口、升级时未执行；v3 误报 PASS（C45–C50）。
- 用户同意 D22：旧大屏在上游未定级时按原密级生成快照，上游定级后只上调。
- 原 T09 拆为 T09 补算兜底与重试、T10 平台旧密级自动迁移与 422、T11 管理页密级待处理、T12 升级脚本核对；需求 R21–R23、决策 D22–D25、用例 TC79–TC83。大屏恢复为首批 P0，防死锁为第二批。
- Sprint 合计 26 Task、43.5–76.5 人日（初估）。开发、测试、构建、部署与现场恢复均未执行。

**2026-10-23 F2/T12、T09 实施**：

- T12（提交 `21f76e447`）：v3 升级后核对大屏密级快照与平台旧密级迁移，有问题不写 `COMPLETE`；v3 测试 194 个用例通过，84.99 只读复现正确。
- T09：analytics 旧大屏在上游未定级时按原密级生成快照，上游定级后定时重算只升不降，迁移项记录平台原因；相关 156 个单元测试通过。读码更正 C49：失败项本来每分钟重试。
- 正式构建、部署与复现验证未执行，待用户确认。

**2026-10-23 F2 首批在 84.99 部署验证**：T09/T10 正式构建并只重建 analytics、platform；8 个旧大屏恢复快照（密级等于原密级），平台 8 条报表登记的旧密级转为快照；部署中修复 platform 迁移运行状态不提交的原有缺陷（`b3ed6fcb5`），T12 改为按“非 BLOCKED 项缺快照或降级”判定。gaoxin 真实页面验收与 T08 正式交付待进行。

**2026-10-24 新增 F3 与方案评审**（仅规划及静态走查）：

- 新建 F3 同一大屏按部门显示数据，8 项 Task；首批选择项目执行屏，责任部门口径及组织映射待 T01 冻结。
- 记录部门规则生产/消费未接通、旧 SQL 旁路、聚合粒度、缓存撤权、预热与安全回退的影响；不将已有密级快照等同于部门隔离。
- 新增 F3-TC01–F3-TC20 测试设计，全部 NOT_RUN；评审记录见 it/20261024-f3-design-review.md。
- F3 Gate：G0/G1=GAP，G2/G3/G4=PENDING；未改应用/脚本/Compose/模型包，未构建或部署。本次不重新判定 F1/F2 的任务完成状态。

**2026-10-25 F2 第三条线与发布**：

- F2 新增 T13–T17（PJM 数据重建）及 R32–R35、D26–D32；
- 账本并入 C59–C74，用例并入 TC84–TC92，来自 [复核记录](it/20261025-f2-pjm-model-rebuild-review.md)；
- §4、§7、§9 与队列同步；
- T13 与 S10DC-193 已正式构建，并部署到 84.99。

**2026-10-26 新增 F4 全平台统一部门编码**（仅规划文档，未改应用代码、未构建或部署）：

- 新建 F4，8 项 Task；R36–R43、D33–D42；账本并入 C75–C89；用例 F4-TC01–F4-TC20 全部 NOT_RUN（[测试方案](it/f4-test-plan.md)）；
- 来源为 [F3 草稿复核](it/20261025-f3-draft-review.md) FR06 / §4.1，以及用户 2026-10-25、2026-10-26 的决定；
- F3 的部门数据范围依赖 F4/T04；FR01 身份头伪造修复作为两者的前置；
- §1、§3、§4、§5、§6、§7、§8、§9 与队列同步；
- F4 Gate：G0/G1=GAP（T01 画像未执行，D37–D40、D42 及 D35/D36 细则待确认），G2–G4=PENDING。
- 同日按用户意见修订：MDM 范围是集团，DTS 范围是研究所（D41）；DTS 可新建本地部门与本地人员（D35/D36 改为按节点、按人员来源区分维护权，取消“接入 MDM 后整体锁定”），本地部门使用独立的本地编码空间（D37）；MDM 同步只纳入本所子树（D42）；新增 F4-TC19（MDM 接管本地人员）、F4-TC20（同步范围与本地部门不受影响）；估算改为 30.5–43 人日。
- 同日按用户答复再次修订：本地部门只在本所根下（可多层）；人员新增来源标记，返聘人员在 MDM 停用期间部门由 DTS 维护；用户名即人员 ID，本地用户名与 MDM ID 分开，同名不自动接管、由管理员处理；新增 F4/T09（本地人员关联与用户引用转移）与 R44、D43、C90；用例增至 F4-TC01–TC22；F4 估算改为 35–49.5 人日；D35–D37、D41–D43 已由用户确定，D38–D40 待 T01。
- 同日按 Codex 复核意见修订 F4（C91）：D43 改为按人员 ID（`person_code`，区分大小写）判断同名，在用户名分配器生成登录名之前完成，删除分配器“无编码即认领”的分支；推送中未出现的 MDM 组织只报告、不停用（用户决定）；编码长度限定 64；T09 增加审批与清单摘要绑定、审批后冻结源账号并撤销其会话、按“转移 / 不转移 / 单独流程”划分转移范围、真正腾出原用户名及回滚边界；T05 的 MERGE 不再把本地子部门并入 MDM 部门，原节点分配本地编码，增加 DEDUP、批次部分失败状态与重试，复检只看 UNKNOWN；T06 增加迁移窗口，下游预览改到 admin 执行之后，唯一索引改到收紧步骤建立。F4 估算改为 39.5–55.5 人日；同时把文档中“载荷”“撞值”“裁决”等说法换成通俗用语。
- 同日按用户要求精简 F4（C92）：去掉本地人员关联与转移（原 T09）、本地用户名规则、迁移窗口和通用迁移框架；原 T05、T06 合并为新 T05“存量迁移、升级与回退”（升级脚本 + 备份表，D44），原 T07、T08 改为 T06、T07；新增 D44（迁移方式）、D45（不修改 PKI 登录，生产只用证书登录）；只差大小写的 MDM 人员确认为两个人，证书登录可能登进对方账号记为已知风险；用例减为 F4-TC01–TC21；F4 估算改为 20.5–28.5 人日；F3 启用以 F4 升级 COMPLETE 为前提。
- 同日修订 F3（按 [F3 草稿复核](it/20261025-f3-draft-review.md) §5 与用户决定）：README 与 8 项 Task 改写；首批收窄为项目执行屏 13 个查询（改为服务端数据集）和驾驶舱接口，其他入口对受限账号拒绝；新增 D-F3-03–D-F3-07（按角色确定范围、本地部门方案 A+B、部门变更撤销会话、依赖 F4 升级、不改 PKI 登录）；职责改为 dts-admin 为准、platform 提供结构化范围接口、analytics 执行、dbt 只维护部门名称对照；证据增加 E09–E14；用例增至 F3-TC01–TC24，P0 只留越权类；“院级”说法更正为研究所级。

**2026-10-26 精简方案复核补充**（按用户确认修订，仅文档）：

- F3 补齐角色撤销、通知失败时核对当前身份；F3-TC01–TC25 全部 NOT_RUN。
- F4 补齐按行/列表元素的人工处理、重复授权的字段比较、执行编号、Keycloak 响应丢失恢复、只回滚迁移列保护大屏编辑；目录读取删除 ID 补值和改调同步接口；F4-TC01–TC23 全部 NOT_RUN。
- 同日复核后再改（用户同意）：
  - F3 新增 D-F3-08：受限账号只执行已发布大屏里保存的查询，不按数据库连接整体拒绝（现有大屏都绑同一个查询数据库，整体拒绝会让部门员工打不开其他大屏）；放行的数据集按编码登记，不写现场 ID；身份核对改读 admin 库人员快照、不调 Keycloak，按用户名缓存 1 分钟。
  - F4 迁移改为在升级停机期间执行（关闭对外入口、停 platform/analytics/ingestion/前端），不在 admin 加窗口开关；重跑按备份表跳过已处理的行，不另写完成标记和 Keycloak 状态；处理清单由 `report` 预填并附便于判断的列；`asset_grant` 重复时比较 `valid_from`、`valid_to`、`level_override`；`/platform/orgs/sync` 更正为“建未分配根节点并记审计”，与 MDM 无关；T03 补上 admin 后端两处按 ID 查部门的回退（`resolveOrganizationNames`、`PlatformDirectoryResource.summarizeUsers`）。
- 保留精简边界：无账号转移、无通用迁移框架、不改 PKI；任务数量与状态不变。F4 的 20.5–28.5 人日仍待画像后复核；F3 待查询与驾驶舱清单后估算。应用测试、构建、部署和页面验收未执行。

**2026-10-26 F2 新增 T18（大屏访问不看密级）**：

- 用户反馈升级后看不到别人共享的大屏；核对 06patch 与 v2.2.3 的差异（C93），用户决定大屏访问不再看密级（C94、D46）。
- 新增 R45、TC93、T18；D23 的可见与预览部分由 D46 取代；T11 的可见性部分由 T18 覆盖。
- 源码与单测已完成；正式构建、部署与页面验收未执行。
