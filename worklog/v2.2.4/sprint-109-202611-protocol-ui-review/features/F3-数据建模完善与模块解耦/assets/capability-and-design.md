# 模型独立生命周期设计

日期：2026-11-14；状态：目标方案，等待共同评审。下文状态名和接口语义是提议，实施时复用现有持久化与枚举并明确迁移；不是当前产品已生效行为。

2026-12-04 补充设计见 [S18](../stories/S18-模型变更联动与独立试算/README.md)。仅保存草稿、构建结构、工作台独立试算分别按该 Story 的操作条件设计。生产任务的部署与计算仍按其运行计划与已核验的依赖版本执行。

## 当前事实与目标

本次源代码取证基线为v2.2.4；提交由检查报告记录。现有结构部署与自动试算、候选发布与质量、质量与资产登记、接入目标与最新头修订仍存在耦合。F1静态补充不修改这些产品服务，也不能证明已完成后端解耦。

| 当前连接 | 现有符号/文件 | 调整方向 |
|---|---|---|
| 接入目标要求当前模型修订匹配实现/候选 | ModelIngestionTargetService | F2 S12/T02按实际部署物理版本绑定；F3消费 |
| 结构部署registerWaits触发自动试算 | ModelStructureBuildService | 部署只处理DDL，试算显式建run |
| 模型物化中调度dbt构建 | ModelMaterializationDispatchService | 计算进入ELT任务/运行，固定模型与实现版本 |
| BUILT转QUALITY_RUNNING及qualityBypass | ModelPublicationIntentService、ModelPublicationQualityReconciler | 定义发布不调用质量；未知不是通过 |
| 模型、目录、血缘与绑定同步提交 | CandidatePublicationCommitService | 缩小事务到本模块事实，跨模块异步意图 |
| 质量前登记资产与准备dataset | CandidateQualityAssetRegistrationService | 按物理目标定位，目录审批非检测前置 |

代码目录：`source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/`及质量/目录/接入对应服务。实施前必须重新检查调用图与调用方，禁止依据本文符号表直接删函数。

## 对象与唯一事实来源

| 对象 | 所有者/复用基础 | 必须固定的引用 | 不承担的职责 |
|---|---|---|---|
| 数仓规划 | 规划模块 | 规划/域/层/分类及版本 | 不调度装载 |
| 模型定义修订/发布 | ModelSpec、ModelLifecycle、现有发布/候选存储 | modelId/revision/checksum、标准/关系版本、父修订 | 不执行DDL、ELT或质量 |
| 加工实现 | 既有ModelImplementation与ELT产物 | implementationRevision/checksum、模型输入输出契约、生成来源 | 不在建模另存SQL副本 |
| 结构部署 | 现有结构部署能力 | deploymentId、环境、物理目标、deployedModelRevision、schemaFingerprint、DDL owner | 不装载数据、不自动试算 |
| 物理数据对象 | 统一CatalogAssetType/CatalogAssetKey及数据源身份 | datasource/database/schema/table/environment、physicalTargetId | 不依赖目录已审批才存在 |
| 加工任务 | ELT/调度底座 | jobId、模型/实现/产物、physicalTargetId、环境、触发配置 | 不随最新草稿自动切换 |
| 数据运行 | 既有执行记录/执行器 | runId、job版本、输入批次/范围、水位、预算、latestAttempt、lastCommittedBatch | 不以结果更新设计修订 |
| 接入事实 | F2接入/批次/checkpoint | 目标部署版本、已提交批次、覆盖范围及observedAt | 不等待模型发布、质量或目录成功 |
| 质量事实 | 质量模块 | physicalTargetId、数据run/batch、ruleRevision、报告 | 不回滚接入/计算事实 |
| 资产事实 | 目录/治理模块 | 统一物理/逻辑身份、精确来源版本、审批与发布版本 | 不写模型或运行状态 |

一个物理对象只有一个DDL维护方：SOURCE_MANAGED由接入维护；MODEL_DEPLOYED由建模部署。共享标识、安全、权限、凭据、审计、执行引擎是必要平台依赖。目标是解除跨模块流程锁定，业务输入与执行安全约束仍需真实校验。

## 流程与状态

```mermaid
flowchart LR
 P[数仓规划] --> M[元数据发现与模型设计]
 P --> I[ODS接入与批次]
 M --> V[定义发布]
 V --> D[结构部署]
 V --> E[ELT实现编译]
 D --> J[任务部署与启用]
 E --> J
 J --> R[明确范围与预算后运行]
 I -.读取所需范围事实.-> R
 R -.数据版本.-> Q[独立质量检测]
 D -.物理对象.-> A[独立目录登记]
 R -.数据批次.-> A
 Q -.资产消费策略.-> A
```

| 维度 | 提议表达 | 保持独立的规则 |
|---|---|---|
| 设计 | 草稿、已保存修订、已归档；发布引用另列 | 新草稿不撤销旧发布与部署 |
| 定义发布 | 未发布、已发布、已撤回 | 撤回限制后续选择，不自动停止已有任务 |
| 结构部署 | 未部署、部署中、已部署、失败、结果待确认 | 每环境独立；原部署继续可用直到明确切换 |
| 加工实现 | 未编译、编译中、可用、失败 | 失败保留上一成功产物 |
| 加工任务 | 未部署、已部署暂停、已启用、部署失败 | 启用不立即运行；暂停只影响后续触发 |
| 运行 | PLANNED/WAITING_INPUT/QUEUED/RUNNING/SUCCEEDED/FAILED/CANCEL_REQUESTED/CANCELLED | 运行独立终态，取消需执行器确认 |
| 质量 | NOT_RUN/RUNNING/PASSED/FAILED/UNAVAILABLE | 固定数据与规则版本；未知不得写通过 |
| 目录 | 未登记、登记中、已登记、失败；审批/发布另列 | 可重放登记而不重算数据 |

事实Envelope包括schemaVersion、owner、objectRef、environment、revision/checksum、observedAt和evidenceRef。范围必须区分RANGE（区间，包含边界）、AS_OF（截止快照）、UNSPECIFIED（不能推断覆盖）。正常无数据可返回明确空批次；来源服务失败须以UNAVAILABLE/error表达，不能吞为成功空列表。

## 动作决策契约

决策由消费模块计算：action、allowed或WAITING、reasons[]、requiredInputs[]、evidenceRefs[]、evaluatedAt。源模块只提供自己的事实，无权反写消费者状态。超时/过期事实按字段标不可用，决策有效期、允许固定历史成功批次的策略及质量门禁由消费场景明确，不在全局写死。

| 动作 | 必要条件 | 不作为流程门禁 |
|---|---|---|
| 保存定义 | 编码/字段/粒度及权限有效，乐观锁一致 | ODS装载、质量报告、目录登记、加工运行 |
| 发布定义 | 已保存固定修订、合法标准/关系/密级、发布权限 | 业务数据扫描、DDL成功、质量/目录可用 |
| 部署结构 | 已发布可选版本、DDL维护方、权限、实际schema差异可执行 | 业务数据覆盖、质量通过 |
| 部署/启用任务 | 编译产物与目标结构契约匹配、权限/资源配置有效 | 最新草稿修订是否一致、质量与目录 |
| 发起运行 | 固定job/实现/目标，所需输入覆盖、范围/预算/权限有效 | 模型新草稿、目录审批、非本次数据质量结论 |
| 资产/服务发布 | 资产模块自己的质量、密级、审批、访问策略 | 不得反向修改模型/接入成功事实 |

授权和事务仍在真正写入边界执行，不依赖客户端allowed字段。版本与幂等冲突用现有统一API错误语义：409并保留用户输入；不存在版本/目标明确缺失，禁止回退任意最新对象。具体URL和DTO在实施前对照现有Resource确定，未评审前不冻结新API名。

## 版本与回退

r1运行时保存r2草稿不改变r1目标；发布r2仍不切任务；部署r2结构不自动初始化；显式部署任务r2后才可选择该实现运行。恢复r1设计生成r3草稿。撤回定义、任务回切、结构回滚、数据恢复是四种操作，各有权限、影响范围和证据。

破坏性schema变化优先新目标迁移、核对、切换引用；不能承诺所有适配器支持事务DDL。失败或取消不覆盖lastCommittedBatch。数据更正和同一配置补数仅新增数据运行，不新建模型/实现版本。输入结构真正变化再考虑设计和实现修订。

## 运行预算与大数据边界

计划区分TRIAL、INITIALIZE、INCREMENTAL、BACKFILL，固定输入日期/分区/水位与写入策略。试算用隔离目标和受控分区，不写生产成功指针；初始化分段、增量按主键/水位、补数按局部范围。实际执行器核实裁剪/扫描预算/并发/超时；未知成本不能被LIMIT掩盖。编译宏可能访问元数据或业务数据，需受限权限与独立预算；定义发布不得自动调用编译宏或业务表扫描。

F1示例为日期、最大扫描行数、超时和并发1的交互演示，**没有真实查询计划、字节预算或扫描统计**。正式预算值与湖仓适配器能力须在S6/S10验证，不把示例上限当成现场性能承诺。

## 跨模块协作与实施责任

本地事务只提交本模块事实及必要意图；复用现有outbox/事件设施，不引入另一套消息平台。登记或检测消费者按对象+版本+动作幂等，失败独立展示、可人工或按已确认暂时故障策略恢复；不默认无限重试，不因跨模块刷新失败否认已提交操作。

F2 S12/T02拥有ModelIngestionTargetService/Resource/DTO共享符号修改；F3先提交目标身份、部署版本语义及契约测试给F2对齐。F2 S13负责所选图形/脚本能力承接；F3负责同一实现台账和任务版本。任何产品共享文件开工前核对另一session工作区与责任，不覆盖他人改动。

## dbt与离线文件加工补充（2026-11-14）

模型完善在原生命周期之外新增S11～S15共20项，见[dbt加工设计](dbt-elt-modeling-design-20261114.md)、[唯一实施责任与切片](dbt-elt-ownership-and-slices-20261114.md)和[讨论需求映射](dbt-discussion-task-matrix.csv)。总计15 Story/57 Task；原S1～S10编号与状态不变。

设计图/表单与代码使用既有实现和作者快照；有限函数、稳定去重、多CTE、受控预览与版本图谱逐片推进。源文件解析/批次仍归F2，执行仍归ELT，质量/目录仍独立。不能把所有T合并进模型发布事务，不能用LIMIT或--empty代替扫描/副作用约束。新增20项仅设计，尚未补F1 Demo或产品实现。
