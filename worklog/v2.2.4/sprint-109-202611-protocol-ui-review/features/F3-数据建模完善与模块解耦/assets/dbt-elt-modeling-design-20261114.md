# dbt与离线文件ELT：模型能力补充设计

日期：2026-11-14；设计状态：DRAFT。承接用户提供的dbt原理、可视化与离线文件ELT讨论。扩充F3，不新增Feature、不改变F2接入主责。以下IR/字段/动作均为待实现设计，不是已存在API/表或已跑通能力。

## 结论与本轮边界

继续以既有dbt/SQL与受控执行底座完成T层；在数据建模中完善业务定义、可视化加工意图、类型/标准/粒度及版本体验。ELT执行器拥有编译执行/任务/数据运行，接入拥有文件解析/批次/落地，质量拥有规则/检测/报告，资产拥有目录/访问/上架。入口协作不改变状态所有权，不能把所有T都收进“建模一个长事务”。

本轮新增S11～S15共20项产品Task；F3累计15 Story/57 Task。原S1～S10的37项编号、状态和独立生命周期规则保留。此次只完善设计与任务；新增产品代码、Demo交互、浏览器/真实数据测试均未执行。首轮已有Demo仍可评审，但通过记录不能覆盖新增20项。

## 对讨论的修正与来源

| 讨论点 | 核实/修正 | 本设计约束 |
|---|---|---|
| “ELT在离线文件多时一定优于ETL” | 与DTS既有底座契合是设计判断，并非所有场景最优。ETL同样可留原始数据、SQL下推及版本管理；大规模与混合文件仍需实测。 | 保留必要前置解析/安全处理，复杂业务转换采用既有ELT；不以架构名称替代功能验收。 |
| “转换都属于建模，质量也全部收口dbt” | 页面可集中表达加工意图；执行、质量、资产各自维护事实。 | 定义发布不等待接入/质量/资产；SQL或物理约束失败仍是数据运行失败。 |
| “当前没有常用空值/空格清洗” | 源码已有非文本cast前的trim与空串归NULL；一般组合表达式、复杂解析和坏行路径仍需完善。 | 复用现有逻辑，按真实差距新增能力。 |
| “按去重键排序即可取最新” | 当前确实把partition键也作order键，组内不能确定业务最新。 | 独立业务排序、NULL顺序、稳定行身份及并列冲突策略。 |
| “compile是离线静态阶段” | `parse`不连数仓；`compile`可执行元数据/宏查询。 | 纯生成SQL、parse、受限compile、探测、预览、DDL和正式运行分别授权/计量。[parse](https://docs.getdbt.com/reference/commands/parse)、[compile](https://docs.getdbt.com/reference/commands/compile) |
| “LIMIT100/--empty就是低成本dry-run” | show执行查询；inline不保证只读；empty仍执行模型SQL。 | 返回上限与真实扫描预算分开；复用受保护结构创建，不能用通用full-refresh试跑存量表。[show](https://docs.getdbt.com/reference/commands/show)、[build](https://docs.getdbt.com/reference/commands/build) |
| “模型契约等于质量测试” | 列名/类型、物理约束和数据断言是不同机制，受物化与适配器能力影响。 | 必须分别表达；不能宣称view/ephemeral已有物理约束或测试会自动清洗坏行。[contracts](https://docs.getdbt.com/docs/mesh/govern/model-contracts)、[constraints](https://docs.getdbt.com/reference/resource-properties/constraints)、[data tests](https://docs.getdbt.com/reference/resource-properties/data-tests) |
| “代码模式永远不能回图形” | DTS已有可信作者快照、受控文件归属和表示能力判断，不能用粗暴单向开关推翻。 | 只承诺受支持子集/可信快照；动态代码不承诺无损逆向，禁止覆盖非托管文件。 |
| “一条ER线自动生成Join/ref/测试” | 业务关系、连接运算、依赖和引用断言并不等价。 | 粒度、基数、键、Join与检测意图逐项确认。 |
| “有manifest就有所有列血缘和运行状态” | manifest为资源描述，编译字段可能缺失；运行结果需固定invocation与资源，不等于内部CTE逐步观测。 | 设计/部署/运行图分开，未采集信息明示。[manifest](https://docs.getdbt.com/reference/artifacts/manifest-json)、[run results](https://docs.getdbt.com/reference/artifacts/run-results-json) |
| “incremental/unique_key就解决更正” | 筛选、重复、迟到与删除都需业务策略；schema变更不等于历史回填。 | 明细更正和汇总受影响范围重新计算；不默认全量。[incremental](https://docs.getdbt.com/docs/build/incremental-models)、[strategy](https://docs.getdbt.com/docs/build/incremental-strategy) |

官方资料为2026-11-14检索的现行文档；仓库锁定dbt-core 1.10.22/dbt-postgres 1.10.0，实际镜像及数据库未核验。只采用已核实的基础语义，新版v2/1.12功能不自动纳入；具体命令/宏/方言需锁定版本认证。本轮没有运行dbt或连接业务数据库。

原始文件/原值按授权、加密与留存策略保留以便追溯，不是“永远保留”。敏感原文不允许进入落地目标的场景必须在接入前阻断/脱敏，F3不另建上传或解析管道。

## 当前源码接缝与真实差距

基线为v2.2.4@4cabec8b7；完整路径、行号和SHA见[源码取证](dbt-source-review-20261114.json)。

| 位置 | 已存在 | 本次扩展 |
|---|---|---|
| ModelingDbtCompiler:178、241、290、561、863 | 目标物化/unique_key，固定转换顺序，按键窗口去重，cast/trim/NULL，schema契约 | 扩有限表达式、独立去重顺序、规范化步骤图和多CTE，单一编译链 |
| ModelImplementationExecutionPlanner:22～48 | 默认postgres，FULL/INCREMENTAL，partitionFields不支持 | 前后端消费相同能力，不承诺源库/湖仓全部方言可执行 |
| ModelLifecycleContract:30～42 | settings有限白名单，尚无通用步骤图与独立排序字段 | 在现有实现配置内显式扩展版本化结构，禁止任意JSON透传视作已支持 |
| DbtImplementationDraftService:730～813、1095、2525 | 非托管文件保护、重编译图形作者快照、可信表示重建 | 扩现有作者快照/能力判断，不能平行存SQL或新建parser |
| modelingWorkbenchMode.ts | EDIT/PREVIEW/BLOCKED及动态依赖/未知字段等原因码 | 在原工作台体现受限可视化，不用“代码一律不可返回”替代真实能力 |
| WorkflowCanvas与原字段表单 | 有组件与结构化配置；不能据此证明业务图全链可运行 | 优先复用到原加工配置，保存/校验/编译/执行必须逐段连通 |
| ModelSchemaOnlySupport、dts_schema_only、structure-create测试 | 受保护结构路径与存量关系拒绝覆盖测试源码 | 继续复用，新增模式不得绕过；存在测试不代表本轮已通过 |
| dbt_task_factory与受管运行规格 | build/run-empty分类、租约与固定包执行 | 不把执行默认build的测试跳过语义带入定义发布；按实际动作与逐资源结果记账 |

编译器当前989行；实现扩展前按职责抽取有限渲染组件并做原语义回归，不能继续堆大或顺带重构无关模块。索引查询/文档impact无可用仓库，图分析仍UNRESOLVED；正式符号修改前恢复可信索引并做impact。

## 模块和状态所有权

```mermaid
flowchart LR
 F[离线文件解析与批次落地 F2] --> O[已提交ODS与范围事实]
 O -.固定输入快照.-> M[原建模工作台 定义与加工意图]
 M --> I[既有ModelImplementation 作者快照与版本化步骤图]
 I --> C[单一DTS编译链 dbt SQL YAML及引用]
 C --> E[既有ELT任务与受控执行]
 I --> P[显式节点预览 独立只读查询]
 O -.批次与覆盖.-> P
 E -.模型运行与数据批次.-> Q[独立质量检测]
 E -.固定产物与物理对象.-> A[资产与血缘]
 Q -.消费策略所需事实.-> A
```

- 建模保存/发布只处理定义、引用、权限与静态合法性，不隐式compile宏/preview/run。
- ELT维护实现产物、job与run；前端集中入口不改变执行归属。
- 预览有独立previewId，允许未发布草稿；不会推进生产checkpoint/lastCommittedBatch，不要求生产job先部署。
- 实际SQL、转换或物理约束失败属于本run失败；独立后置质量失败不能回滚已提交数据。
- 选用dbt build的运行策略可让特定测试影响相关下游运行；这仅属于所选执行范围，不锁模型编辑/发布。不得默认warn或qualityBypass来伪造通过。

## 清洗、来源与异常

字段表达式只能由引用、类型化常量和批准函数组成，不能存任意SQL字符串再声称可视化。输入输出类型、NULL/空串、格式、单位、精度、时区、码表版本均是定义的一部分。纯字段清洗可在既有单链配置上先交付，不等待自由画布。

安全解析要真正验证日期与数值，不以正则匹配当作cast成功证据。默认正式结果采用严格失败策略；若业务确认部分接收，则显式配置合格输出、异常记录和提交对账。未知/系统故障不是正常无数据或坏行，失败不能吞掉。正常空值和显式过滤分别统计。

`sourceRowRef`是角色约定，不假称ODS已有这些物理列；与F2对齐后映射landingObjectId/batchId/fileChecksum/sheet/rowNumber或等价稳定标识。定位回原来源，不在模型库复制原始文件明文。没有身份的历史数据标注待确认，不能虚构原始Excel行号。

清洗/过滤这种一进至多一出的步骤可核对输入=合格+异常+显式过滤；Join/Union/分支的多重性另算，不能把该等式套到整张图。异常问题数与异常行数分开。

## 去重与更正

去重配置分开记录`partitionBy`、`orderBy[{fieldRef,direction,nulls}]`、`stableTieBreaker`、`keep`、`conflictPolicy`。这些是待评审字段名，不直接等同已存在DTO。业务排序决定优先级，稳定键只负责最终确定性；同优先级但内容冲突不能借字典序假装“最新”。

输入可见性只使用F2已提交且有效的批次。重复文件幂等、业务主键去重、增量更新三个问题分别处理。只传部分更正不意味着原批次其他行应删除；删除需要明确标记或已确认完整周期替换。旧compiled产物不自动改写，旧去重规则不足时新修订补规则。

汇总例：明细10+20=30；将20更正为25，汇总应为35；删除这条明细后为10。仅把新25加旧30得到55是错误增量。需要受影响键/分区的有效完整明细重算或经过证明的差分算法；键/日期移动要同时影响旧、新分组。晚到历史更正不能被max业务时间漏掉。源侧筛选和目标侧更新扫描都纳入预算。

## 步骤图、物化与表示

同一份可编辑实现内存`schemaVersion`、固定来源引用、类型化steps与outputBindings。布局坐标/颜色独立于业务语义checksum。保存时校验无环、唯一stepId、字段引用、类型/基数和目标身份；客户端校验不能替代服务端。

示例逻辑：Source → Filter掉显式汇总行 → Clean金额/日期 → Dedup保留确认行 → Join参考主档 → Aggregate项目金额 → Target。节点顺序影响语义，不能强排回原固定流水。P0只需规范化已有单链；P1才扩多步骤与轻量画布。

| 边界 | 生成方式 | 规则 |
|---|---|---|
| 一个模型内部步骤 | 必要子图编为多CTE | 不按每个算子落物理表；CTE不是独立dbt执行节点 |
| 明确共享/跨层模型 | 独立模型资源+source/ref | 固定模型/实现与物理引用，避免复制上游SQL |
| 输出模型 | SQL+schema/说明/检测意图与物化配置 | table/view/incremental只用认证能力，增量/约束与业务测试分开 |
| 真多输出/条件分支 | 每输出独立target绑定和结果 | 与F2/S13共同冻结规则；无全局事务承诺，部分失败不能报全图成功 |

首批算子复用Source/Ref、Map/Clean、Filter、INNER/LEFT、Aggregate、Dedup；Union/Window/分支按已选范围实现。UNION ALL与UNION、按名对齐和缺列类型、窗口frame/NULL都需要明确。最终读取顺序要在查询/导出处指定，不能靠物理表存储或窗口排序保证。

保留DESIGNER_GENERATED/DBT_MANAGED和既有表示能力。查看生成SQL不会转移主权；图形只写被证明归属生成器的文件。代码回可编辑图只支持可信作者快照或已验证子集，未知字段/动态宏/依赖给具体原因。不能任意SQL反推全图，也不能把“不能任意逆向”简化成永久禁止回图。

## 节点预览、编译与成本

| 动作 | 输入与效果 | 对生产状态的影响 |
|---|---|---|
| 纯配置/生成SQL | 本地静态结构与受限表达式 | 无业务扫描，无DDL，不要求接入已装载 |
| dbt parse | 项目语法/资源解析，需锁定工具配置 | 不连数仓，不代表SQL运行正确 |
| 受限dbt compile/探测 | 可能读取元数据、运行宏 | 独立动作与预算；失败不否认定义保存 |
| 节点预览 | 选中节点必要祖先子图的只读查询 | 独立previewId，不提交生产数据 |
| SCHEMA_ONLY结构部署 | 真正DDL、已有安全保护 | 保存环境部署事实，不自动试算 |
| 试算/正式run/build/test | 按明确实现/目标/范围执行 | 按每模型/测试真实结果分别记录 |

预览请求至少绑定定义/草稿和实现/图checksum、selectedStepId、输入快照、adapter/compiler版本、actorScope、输出行上限、输入范围与扫描/超时/并发预算。通过服务端已有编译与执行接缝生成查询，禁止前端直接上传任意SQL拼接。

LIMIT只限制返回行；大表聚合、Join、去重可能仍扫全量。优先用已核定测试批次/分区与隔离目标；无法证明成本时拒绝或要求选隔离样本。先采样再聚合的样本结果不能标成全量聚合结果。EXPLAIN也不是安全边界，函数/宏、数据库只读角色、访问策略与资源约束需要一起成立。

预览缓存/回调绑定完整版本与权限范围，编辑、换批和权限撤销后不能显示旧样本为当前。取消请求不等于已取消；未知输入、正常0行、执行失败、过期分开。预览不要求定义先发布/生产job存在，这与正式运行计划的前置不同。

## 质量、图谱与证据

dbt tests是断言，不会自动改写坏行；失败样本配置可能写表，需权限与留存。默认同名失败表可能被后续执行覆盖，历史证据应按run/rule引用固定，不能据“有store_failures”宣称已有不可变错误台账。[failure storage](https://docs.getdbt.com/reference/resource-configs/store_failures)

逻辑关系、Join、ref依赖、relationships断言四者分别确认；后者不证明Join基数/事实粒度正确，也不能替代物理FK约束。图谱分别展示设计、部署、特定运行和质量事实；manifest资源存在不等于执行，单模型的CTE没有天然独立耗时/行数。没有真实观测时显示未采集。

从ODS发起模型只创建草稿，来源元数据和权限可用即可，不要求资产先审批或全量文件就绪。影响分析返回候选范围和依据，不自动重算所有下游。

## 验证与实施顺序

优先完成首轮生命周期必要契约；P0并行落有限清洗/确定去重和最小旧配置规范化/受控节点预览，不等待自由画布。P1扩多步骤、Union/Window/边界及表示切换；P2做ODS消费视图和星型/运行图谱。原S9迁移、S10验证随每片进行。

采用[唯一实施责任与切片](dbt-elt-ownership-and-slices-20261114.md)、[需求→Task映射](dbt-discussion-task-matrix.csv)和[新增测试计划](../../../it/f3-modeling/dbt-elt-test-plan-20261114.md)。真实性能、覆盖率、稳定性和客户现场能力没有证据前均NOT_RUN，不引用80%/85%经验数作为验收目标。
