# ETL/ELT现状与Feature1加工缺口对照（2026-11-14）

## 结论与核查边界

当前主链路是**以ELT为主，包含有限采集期处理的混合实现**：数据库/文件/API抽取并落入目标库，随后由模型配置生成SQL/dbt，在数仓内完成转换、关联和汇总。不能归为“完全没有ETL服务”，也不能宣称已经具备完整通用图形ETL产品。

本轮以远程开发目录 `/opt/prod/s10/v2.2.4 @ 4cabec8b7ba5b37995a712464e867fe1fda2d385` 为源码基线，692个相关文件与本地只读副本SHA-256一致。读取了另一session的S12及实施交接，保留其模块独立、目标维护方和只读事实设计。以下描述中，“已有”仅指源码已存在可追查的实现链路；本轮没有运行产品测试或核验运行容器，不能据此声明已部署或客户验收通过。

全仓GitNexus查询出现符号/路径错配，未采信其结果。已在远程/tmp建立692文件的隔离索引：22,255节点、59,956关系，核实ModelVisualTransformationFields←ModelImplementationBindingFields、renderEphemeralStg←compile及executeRun←runScript。该索引的全流程枚举有截断告警，且不包含全仓，不能以未找到流程证明不存在。文档impact为UNKNOWN，已补查引用；本轮不修改产品符号和现有全仓索引。

## 现在已经做到的程度

| 层次 | 当前源码事实 | 仍不可直接推导的结论 |
|---|---|---|
| 抽取与加载 | Addax生成Reader/Writer作业；数据库/CSV/Excel与API采集有实现；支持已有全量/增量、文件replace/append及模型绑定目标路径 | 不代表MQ、JSON/日志文件、实时CDC及全部厂商环境均已交付；稳定性修复仍见F2/S1～S8 |
| 有限采集期处理 | reader条件/查询下推、列映射、目标类型及空值处理等存在；高级jobConfig可保留原配置 | 插件或高级透传不是统一12算子图形契约，不能据此称通用ETL编排完成 |
| 库内加工 | 模型来源/字段映射、7类cast、过滤、INNER/LEFT、分组聚合与按键去重能够生成dbt SQL；支持受控FULL/INCREMENTAL | 编译成功不证明原协议样本已端到端通过；FULL/INCREMENTAL加载不等于源库检查点正确 |
| 执行底座 | Airflow/dbt受管运行链真实启动进程并读取退出码、日志/回执；构建还区分build与run-empty | run-empty或SCHEMA_ONLY只建结构，不能算业务数据加工成功；发布版本也不等于生产计算已运行 |
| 图形设计与无代码 | 模型工作台已有可视化字段表单；独立WorkflowCanvas具备节点/连线/DSL组件 | 本次未找到它在业务页面/路由接入和完整DSL→执行链证据；F1静态画布与12算子样例不等于产品完成 |
| 脚本与控制台 | 脚本入口和ELT控制台存在 | 脚本运行仍模拟；控制台采集统计/默认绿色不能替代某个加工执行或节点的真实状态 |

## 争议如何处理

ETL表示先转换再加载；ELT表示先加载、再在目标库转换。它们描述处理位置和顺序，**图形化、无需编程、可调度和可恢复是另一个维度**。采用ELT依然可以提供图形配置和实际加工服务；采用Addax也不会自动具备所有图形算子。

1. **接入负责自己的抽取/必要标准化/写入事实**，复杂多表加工复用模型SQL/dbt；不要求全部转换挤入接入作业。
2. **图形配置编译到已有执行链**，完善现有配置/编译/运行衔接，不新建平行数仓加工引擎、发布系统或资产台账。是否使用已有画布组件在原工作台内设计，不新增菜单。
3. **原要求保留**。PG-120的工具/服务取证、PG-016～027的图形组件、PG-028的脚本真实执行、PG-030的规则清洗和PG-078的无代码使用分别验收；不能改称ELT后删除其中任一项。
4. **模型维护与数据接入独立**。SOURCE_MANAGED/MODEL_DEPLOYED、latestAttempt/lastCommittedBatch仍是S12目标契约，不能写成已经实现。接入批次提交、模型定义发布、结构部署、加工运行、质量和资产各有结果；数据更正不默认重发模型或全仓重算。
5. **真实边界继续限制**。当前结构化模型执行支持的适配器以源码能力为准，接入能读多种库不表示加工SQL可直接在所有源库执行，跨来源融合通常需先落入可执行目标。

## 与Feature1逐项对照

下表共16个原PG事项，其中PG-016～027恰好是12类图形组件；不把COUNT_DISTINCT、Reader/Writer拆表或SQL手工能力错当其他算子完成。

| 原事项/F1任务 | 当前实现程度与证据 | 剩余差距 | F2承接 |
|---|---|---|---|
| [PG-016 输入](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T01-PG-016.md) | **已具备受控输入和源码链路**。来源绑定、已固定上游模型修订、source/ref输入可生成SQL；另有真实采集服务。 证据：`ModelVisualTransformationFields.tsx:75；ModelingDbtCompiler.java:269`。 | 图形输入节点到来源/字段/版本的完整执行证据不足；来源元数据与数据就绪不能混同。 | F2/S13/T02 |
| [PG-017 输出](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T02-PG-017.md) | **已有受控目标生成**。模型可生成table/view/incremental及明确目标名；接入可建贴源表或写绑定目标。 证据：`ModelingDbtCompiler.java:180；ModelImplementationExecutionPlanner.java:29`。 | 需要图形输出节点对应真实目标、提交批次与权限的验证；不把保存或只建空表当写入成功。 | F2/S13/T02 |
| [PG-018 查询](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T03-PG-018.md) | **已有字段/条件及SQL加工基础**。接入reader条件与模型SQL查询存在，受控字段/过滤可生成SQL。 证据：`AddaxJobService.java:191；ModelingDbtCompiler.java:274`。 | 图形查询配置到真实执行与独立等价查询的对账仍需完成；不能用代码输入框替代全部无代码要求。 | F2/S13/T02 |
| [PG-019 转换](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T04-PG-019.md) | **已有类型转换，非完整清洗配方**。前端和编译器支持7类cast，非文本转换有trim/空串归NULL；字段映射可配置。 证据：`ModelVisualTransformationFields.tsx:31；ModelingDbtCompiler.java:557`。 | 金额单位、复杂日期/码表等通用配方由S6补齐；原值和异常不可丢失，转换精度需真实验证。 | F2/S13/T02 |
| [PG-020 去重](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T05-PG-020.md) | **已实现按键去重，但保留规则不充分**。生成row_number() over(partition by 去重键 order by 同一组去重键)。 证据：`ModelingDbtCompiler.java:290-299`。 | 组内排序值相同，无法确定保留最新或哪一条；需补排序/稳定tie-break和保留规则，不能记为全无或全通过。 | F2/S13/T03 |
| [PG-021 合并](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T06-PG-021.md) | **受控图形契约缺口**。当前结构化settings提供joins而非UNION/UNION ALL；普通编译链多输入按关联处理。 证据：`ModelLifecycleContract.java:30；ModelingDbtCompiler.java:275`。 | 新增合并语义/字段对齐/类型规则并接入既有编译执行；连接不等于行集合合并。 | F2/S13/T04 |
| [PG-022 拆分](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T07-PG-022.md) | **受控条件分支/多输出缺口**。Addax splitPerTable只拆源/目标表配对作业；模型普通实现按一个目标生成结果。 证据：`AddaxJobService.java:408；ModelingDbtCompiler.java:102`。 | 需条件路由、输出身份、重叠/未命中与分支失败规则；文件多Sheet或任务拆表不能替代数据拆分算子。 | F2/S13/T04 |
| [PG-023 过滤](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T08-PG-023.md) | **已有可视化条件和WHERE编译**。支持EQ/NE/范围/集合/空值等11类操作符，多个条件按AND生成。 证据：`ModelVisualTransformationFields.tsx:41；ModelingDbtCompiler.java:280`。 | 真实NULL/边界/类型与执行结果需对账；复杂条件是否扩展由实际场景确定，不臆造协议要求。 | F2/S13/T02 |
| [PG-024 连接](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T09-PG-024.md) | **已有受控INNER/LEFT关联**。来源别名、左右字段与INNER/LEFT由界面配置并生成JOIN SQL。 证据：`ModelVisualTransformationFields.tsx:275；ModelingDbtCompiler.java:40,275`。 | 需一对多、空键、跨来源已落地数据与版本的真实对账；协议未因此被追加要求所有JOIN类型。 | F2/S13/T02 |
| [PG-025 统计](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T10-PG-025.md) | **已有分组与6类聚合编译**。SUM/COUNT/COUNT_DISTINCT/MIN/MAX/AVG和groupBy已进入受控配置与SQL。 证据：`ModelVisualTransformationFields.tsx:63；ModelingDbtCompiler.java:284`。 | 核对粒度、NULL、重复关联及decimal精度；COUNT_DISTINCT不代表去重保留规则已完成。 | F2/S13/T02 |
| [PG-026 排序](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T11-PG-026.md) | **受控排序配置/结果语义缺口**。当前settings白名单无orderBy/sort；去重窗口内部排序不是最终结果排序。 证据：`ModelLifecycleContract.java:30；ModelingDbtCompiler.java:290`。 | 定义字段/方向/NULL/tie-break，并在查询或导出读取处保证顺序；不承诺物理表天然有序。 | F2/S13/T03 |
| [PG-027 批量加载](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T12-PG-027.md) | **已有接入批量写与模型加载基础**。Addax Reader/Writer、目标原子替换和dbt FULL/INCREMENTAL代码已存在。 证据：`AddaxJobService.java:142；AtomicModelRefreshService.java:43；ModelImplementationExecutionPlanner.java:29`。 | 图形加载配置、空批次、错误行、幂等重跑和目标提交仍需端到端验证；接入水位与模型增量键分开。 | F2/S13/T02 |
| [PG-028 脚本真实执行](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T13-PG-028.md) | **明确功能缺陷：仍模拟**。ScriptStudioService.executeRun使用sleep及内容关键字判断后写模拟运行完成/SUCCESS。 证据：`ScriptStudioService.java:213-245`。 | 接入经批准类型的真实受控执行器，真实输出、异常、超时、取消和脚本版本可核验。 | F2/S13/T05 |
| [PG-030 规则匹配后的清洗执行](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T14-PG-030.md) | **基础转换与质量处置均不等于完整清洗**。SQL转换存在，S6规划可预览/版本化配方，尚不能凭规则名称或检测报告证明已改正数据。 证据：`ModelingDbtCompiler.java:557；F2/S6/T03～T04`。 | S6/T03～T04负责配方/异常，S13验证规则版本、模型字段和实际数据变化；不改变接入已提交事实。 | F2/S13/T06 |
| [PG-078 无需编程配置](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T15-PG-078.md) | **部分已有表单，完整图形链待补**。模型有结构化来源/字段/过滤/关联/聚合表单；组件库有WorkflowCanvas/DSL。 证据：`ModelImplementationBindingFields.tsx:395；components/workflow/WorkflowCanvas.tsx:56`。 | 本次未在业务pages/routes找到WorkflowCanvas接入；组件存在与可保存DSL不能证明业务图形配置可执行。 | F2/S13/T06 |
| [PG-120 ETL工具或服务](../../F1-协议差距界面补齐与评审/stories/S4-图形加工与模型脚本/T17-PG-120.md) | **已有真实采集与ELT执行基础，未形成完整验收证据**。Addax/API负责采集，Airflow调度，dbt运行在受管dts-dbt；执行器使用真实进程与退出码。 证据：`dbt_task_factory.py:783-855；F1/S4/T17`。 | 需原协议样本、实际版本/部署/输入输出证据；ELT架构名称不能关闭ETL相关事项，SQL/dbt存在不等于12算子完成。 | F2/S13/T06 |

## 必须单独解决的语义问题

- **去重保留哪一条**：当前窗口分区键与排序键相同，不能保证保留最新。需要业务排序、稳定唯一比较项和并列/NULL规则；重跑应选中相同记录。
- **合并不是连接**：UNION/UNION ALL的列对应、类型、重复与来源标记需单独契约；不能复用JOIN标签冒充完成。
- **拆分不是拆表执行**：条件分支要明确互斥/可重叠、未命中行、每个输出的身份/提交结果及失败恢复；跨输出不能假装天然分布式原子提交。
- **排序不是表的存储顺序**：最终查询/预览/导出需要明确ORDER BY及稳定并列顺序；窗口函数内部排序不保证读取结果顺序。
- **脚本SUCCESS必须来自真实执行**：实际代码、保存版本、执行器、输出、退出码、日志与超时/取消状态必须一致；字符串含raise不能被当成实际运行失败的判据。
- **清洗不是质量检测**：规则选中或质量报告存在，不证明原值已按配方转换；输入/输出及原行对应需对账，异常仍按业务策略处理。

## 实施责任与分批边界

S13集中承接原F1加工需求的实现/取证待办，并不把模型平台内部职责转交给接入服务。T01由接入/建模双方先定配置、版本、事实和执行器交接；T02～T04涉及模型表单/编译器时由模型负责人维护，F2只使用确认接口；T05由脚本/运行服务负责人维护；T06跨模块测试。实施前列出双方共享符号清单，不能并行覆盖ModelingDbtCompiler、ModelLifecycleContract或目标绑定接口。

 S13未选入时不阻挡已有数据库稳定性切片。选入某些算子时，只以它们的必要依赖和适用TC/NFR为本批前置；原F1标识/状态、S12三项和其余F2原51项不重编号、不重置。所有新增6项仍DRAFT，仅表示未执行完成；用户已有F2重构授权继续有效，不重复索取实施确认，部署仍按AGENTS另行确认。

## 证据阶段

| 阶段 | 本轮实际状态 |
|---|---|
| 源码/既有测试意图核查 | 已只读核对；隔离索引和692文件一致性已核验；没有运行产品单测/IT |
| 正式构建/交付包 | NOT_RUN；未以当前源码推定产物存在 |
| 容器部署 | NOT_RUN；未核验当前运行镜像与此源码一致性 |
| 真实页面/客户业务验收 | NOT_RUN；F1静态原型检查不得替代 |

原Review与其他session交接保持原文；本表作为2026-11-14补充事实基线，后续仅按新增源码/实际运行证据更新相关项，不计算虚假的“12算子完成百分比”。
