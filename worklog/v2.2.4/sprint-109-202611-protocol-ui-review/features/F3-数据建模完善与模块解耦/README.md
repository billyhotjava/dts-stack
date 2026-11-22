# F3：数据建模完善与模块解耦

稳定标识：`DTS-MODELING-LIFECYCLE-DECOUPLING`；Sprint：109；版本：v2.2.4；制定日期：2026-11-14。  
状态：**IN_PROGRESS（当前加工子范围实现与验证，完整Feature未交付）**；负责人：当前 session 统一维护 F2/F3；估算/容量/时间盒：待确认。

当前交付与剩余验收见[产品验证、交付批次及待复验项](../../it/reports/README.md)。84.99 已部署前序切片，1120 镜像包含纯构建四态实现，最新源码验证需继续按受测版本归档。

## 目标与本轮交付

先完成数仓规划。掌握必要来源元数据后，模型设计与ODS接入并行；模型定义发布、物理结构部署、ELT加工任务部署和数据运行分别推进。各模块维护自己的事实，消费方按当前操作判断条件；质量、资产或接入故障不把整个模型锁在处理中。共享身份、权限、凭据、审计和真实执行期输入约束继续保留。

本Feature共 **16个Story、61个Task：57项IN_PROGRESS、4项DRAFT、0项DONE**（含已进入交付准备但尚待整栈联调、规模预算实测与客户验收的验证Task）。首轮已提供37项计划与F1生命周期Demo；本次按dbt/离线文件讨论新增20项详细产品Task及设计，新增交互已于2026-11-15补入F1静态原型。正式产品子范围已分批实现、验证和部署，完整联合验收仍待完成。F1原13 Story/147 Task及原Jira标识、状态保持不变。

- [2026-11-15 F1加工与受控工程文件工作区走查](../F1-协议差距界面补齐与评审/assets/modeling-project-review-20261115.md)
- [本轮静态交互验证](../../it/f3-modeling/prototype-verification-20261115.json)
- [能力边界、对象、状态和动作契约](assets/capability-and-design.md)
- [61项Task索引与条件依赖](assets/task-index.csv)
- [现有页面到控件、Task和验收映射](assets/page-task-matrix.csv)
- [验证、容量及正式交付边界](assets/verification-and-delivery.md)
- [新增dbt/ELT设计与修正依据](assets/dbt-elt-modeling-design-20261114.md)
- [新增能力的唯一实施责任与P0/P1/P2切片](assets/dbt-elt-ownership-and-slices-20261114.md)
- [讨论需求到Task映射](assets/dbt-discussion-task-matrix.csv)
- [新增20场景与本轮文档检查](../../it/f3-modeling/dbt-elt-test-plan-20261114.md)
- [首轮37项及静态示例历史证据](../../it/f3-modeling/README.md)
- [F1建模工作台Demo](../F1-协议差距界面补齐与评审/demo/modeling-native.html?view=dimensions-workbench&modelSpecId=model-published&step=delivery)
- [F1原完整评审入口](../F1-协议差距界面补齐与评审/demo/index.html)
- [前期架构分析](../../../s10/temp/model-lifecycle-decoupling-20261114/README.md)

- [文本清洗当前契约与验证边界](assets/text-cleaning-contract-and-verification-20261115.md)

## 当前实施边界（2026-11-15）

用户已授权开始完善F3前后台，F2由另一session维护。本批已落地统一加工入口与同一配置、指定排序去重、首批有界文本清洗和原编译链回归，不同时铺开生命周期重构、完整清洗DSL、任意DAG和真实预览。详细范围、Review取舍及F2待同步事项见[实施切片](assets/review-response-and-implementation-slice-20261115.md)。产品Task仍按各自全部AC完成度记账，静态通过不关闭Task。

## Story与详细Task

| Story | 可观察场景 | Task数 | 状态 |
|---|---|---|---|
| [S1 模型边界与状态契约](stories/S1-模型边界与状态契约/README.md) | 建模、接入、加工、质量、资产各自维护事实，由消费方形成操作判断。 | 3 | IN_PROGRESS |
| [S2 模型设计与分级校验](stories/S2-模型设计与分级校验/README.md) | 规划确认后，仅凭来源元数据可建模，不等待ODS全量接入。 | 4 | IN_PROGRESS |
| [S3 不可变版本与定义发布](stories/S3-不可变版本与定义发布/README.md) | 先固定设计版本，再独立选择部署和运行。 | 4 | IN_PROGRESS |
| [S4 物理结构部署与目标绑定](stories/S4-物理结构部署与目标绑定/README.md) | 单独部署空结构，接入绑定实际物理版本而非最新草稿。 | 4 | IN_PROGRESS |
| [S5 ELT实现与任务部署](stories/S5-ELT实现与任务部署/README.md) | 模型产出加工意图，ELT维护唯一实现和可运行任务。 | 4 | IN_PROGRESS |
| [S6 受控试算与数据运行](stories/S6-受控试算与数据运行/README.md) | 先生成有范围和预算的计划，再决定试算、初始化、增量或补数。 | 5 | IN_PROGRESS |
| [S7 模块事实消费与故障隔离](stories/S7-模块事实消费与故障隔离/README.md) | 其他模块提供事实，建模和运行只对自身操作作判断。 | 4 | IN_PROGRESS |
| [S8 现有页面与跨模块操作体验](stories/S8-现有页面与跨模块操作体验/README.md) | 在原工作台和运维中心呈现独立状态与明确动作。 | 3 | IN_PROGRESS |
| [S9 存量迁移与正式交付](stories/S9-存量迁移与正式交付/README.md) | 复用既有控制面逐步切换，旧任务和离线现场可继续使用。 | 3 | IN_PROGRESS |
| [S10 分层验证与联合验收](stories/S10-分层验证与联合验收/README.md) | 以真实行为证明模块可独立推进，静态UI结果不冒充产品完成。 | 3 | IN_PROGRESS |
| [S11 离线数据清洗与异常处理](stories/S11-离线数据清洗与异常处理/README.md) | 开发人员将已落地的杂乱值转换为有明确业务含义的字段，并能解释异常去向。 | 4 | IN_PROGRESS |
| [S12 确定性去重与批次增量](stories/S12-确定性去重与批次增量/README.md) | 文件重传和更正时，可以解释保留哪一行、重算哪个范围，结果可重复。 | 4 | IN_PROGRESS |
| [S13 多步骤可视化与dbt编译](stories/S13-多步骤可视化与dbt编译/README.md) | 原建模工作台用步骤或画布编辑同一加工定义，生成受控dbt工程。 | 5 | IN_PROGRESS |
| [S14 受控节点预览与坏行定位](stories/S14-受控节点预览与坏行定位/README.md) | 不必发布或启动生产任务，就能在明确预算内检查某步结果与异常。 | 4 | IN_PROGRESS |
| [S15 从ODS发起建模与版本图谱](stories/S15-从ODS发起建模与版本图谱/README.md) | 大量已落地文件表可以找到消费模型，并按设计、部署和运行分别追踪。 | 3 | DRAFT |
| [S16 ODS模板化与建模只读引用](stories/S16-ODS模板化与建模只读引用/README.md) | 模型包 ODS 定义只作建表模板，ODS 表由接入维护；下游模型只读引用物理表；存量现场升级时一次迁移。 | 4 | DRAFT |

## 可并存的事实

当前草稿r4、已发布定义r3、验证环境结构r2、已启用加工任务r2、最近成功数据批次b18以及质量检测失败，可以同时成立。页面分别展示这些事实。发布r3不重算数据，新增草稿r4不使r2任务和接入绑定失效；质量失败只影响明确使用质量结果的资产/服务发布策略。

## 与F2及其他模块的分工

F2继续负责接入、批次/checkpoint、已提交覆盖范围，以及S12/T02共享接入目标Service/Resource/DTO；F3消费其契约并负责模型独立生命周期。ELT沿用既有ModelImplementation、dbt工程/执行网关与调度能力，不新建两套SQL台账。F2 S13组件能力只在所选实现范围内对接，不把整F2完成设为模型设计/版本的前置。质量检测与资产登记按精确物理对象和数据版本异步协作，不进入模型定义发布事务。

## 实施切片与完成标准

建议首片S1+S2/S3及必要S8：先固定状态、版本和无计算发布；第二片S4+S5：结构/目标/任务按环境独立；第三片S6+S7：有范围的运行和模块故障隔离；每片都包含适用的S9迁移与S10验证，不把迁移和必要测试拖到最后。容量尚未给出，不承诺一次完成61项或后端日期。

完成须有Task级AC与真实实现证据、无平行控制面、旧引用可用、Chrome95及权限验证、规模/故障测试、正式离线包核验和经授权的部署/页面验收。共同评审尚未取得，F3与全部产品Task不得因为静态稿完成而关闭。

## dbt与离线文件能力的增量顺序

P0：可组合清洗、坏行去向、确定去重与批次更正；S13/T01先规范化既有单链，S14受控节点预览不要求生产job先存在。P1：原加工配置的多步骤/轻量画布、同一IR多CTE、Union/Window与明确输出边界、受限图形/代码表示。P2：ODS消费视图与发起草稿、星型关系确认、设计/部署/运行图谱分开。

原空值/trim/cast基础继续复用；任意dbt代码不承诺无损反向画布。compile可能访问数据库，--empty仍执行SQL，LIMIT不等于扫描预算；现有受保护SCHEMA_ONLY/结构创建和文件归属机制继续保留。详细验证与来源在补充设计中，不能因采用dbt把独立质量或资产重新串入模型发布。

F2已有清洗、去重、合并与无代码事项按共同实施表引用同一模型产物，后端编译只实现一次；F2原Task编号、状态和接入联调/协议责任不变。新增20项已提供F1静态交互；当前产品实施子范围和源码验证以本批记录为准。真实预览、完整加工能力及正式包/部署/业务验收仍未完成，静态PASS不关闭产品Task。

## 当前代码与验证（2026-11-15 晚）

原加工页面增加流程概览并定位原表单，目标参数归入输出部分；同一模型草稿与ModelImplementation只保存一份规则。指定去重排序支持方向、NULL位置和稳定排序字段，进入原设置校验和dbt渲染。编译器989→约511行，生命周期契约858→约673行，等价拆分后再扩展。

本批事实、用例、已确认的既有失败和后续范围见[实现验证记录](../../it/f3-modeling/implementation-20261115/README.md)。4个Task仅完成子范围，不标DONE；原型报告仍是其当时的静态证据，不代表本批产品状态。F2仍由另一session维护，不修改其源码、Task和测试计划。

## 逻辑上游设计引用增量（2026-11-15）

上游没有加工实现时，下游可按授权固定修订读取字段、保存及重开设计对应关系。设计引用与运行实现pin分离，保留权限、checksum、密级与事务校验；[本批证据](../../it/f3-modeling/implementation-definition-inputs-20261115/README.md)列出范围与剩余项。当前17项IN_PROGRESS、40项DRAFT，0项DONE。

## 2026-11-16 结构与数据运行拆分

用户已启用持续goal。本轮对S4/T02、S9/T02实施“结构部署不自动试算”子范围，移除新等待登记及旧定时计算入口，历史WAITING有界结束，保留已启动运行和取消事实；前端同步说明。57项Task目前17项IN_PROGRESS、40项DRAFT，均未标DONE。

验证与未完成项见[源码实施证据](../../it/f3-modeling/implementation-structure-decoupling-20261116/README.md)。独立运行计划、定义发布不依赖数据/质量、完整环境事实和正式交付仍继续实施，不以此切片宣称整个生命周期解耦完成。

## 2026-11-16 已保存设计版本读取

S3/T01子范围新增设计修订分页API及原版本记录弹窗的设计列表，复用原快照和精确查看接口，不再以生命周期事件充当完整设计历史。默认20/上限100、按历史权限过滤，列表与原事件独立呈现错误。版本差异、恢复和独立定义发布继续实施；不把这个读取能力当作完整版本管理完成。

[接口与边界](assets/definition-history-contract-20261116.md)；[源码和组件验证](../../it/f3-modeling/implementation-version-history-20261116/README.md)。当前57项Task为17项IN_PROGRESS、40项DRAFT、0项DONE。

## 2026-11-16 设计修订差异

S3/T02子范围已实现任意两个已授权设计修订的只读比较，在原版本记录弹窗呈现字段、引用、标准与元信息差异及需关注原因。比较结果不触发DDL、质量或数据运行。物理部署版/实现配置比较继续等待精确事实接口，不以逻辑差异冒充物理迁移分析。

[接口与比较规则](assets/definition-comparison-contract-20261116.md)；[源码与浏览器组件证据](../../it/f3-modeling/implementation-version-comparison-20261116/README.md)。当前57项为17项IN_PROGRESS、40项DRAFT，0项DONE。

## 2026-11-16 独立定义规则接口

S2/T03、T04子范围新增只读定义规则接口，复用设计/字段/粒度/业务归属、维度与标准规则，不读取实现、来源可用性、构建/测试或质量证据。旧门禁保留。定义规则READY不等于完整发布许可，独立发布/撤回写入与前台动作继续实施。

[契约与后续边界](assets/definition-rules-contract-20261116.md)；[源码证据](../../it/f3-modeling/implementation-definition-rules-20261116/README.md)。当前57项为17项IN_PROGRESS、40项DRAFT、0项DONE。

## 2026-11-16 独立定义发布后端

S1/T02、S3/T04、S10/T01源码子范围：定义发布、撤回和分页记录独立于旧数据发布/候选；引用既有不可变设计及固定上游版本，本地事务与严格审计保证一致。保存新草稿不切发布指针，撤回不取消已部署任务。旧删除/归档操作保留发布历史；三份审计目录及Admin升级同步。

[契约](assets/definition-publication-contract-20261116.md)与[后端证据](../../it/f3-modeling/implementation-definition-publication-20261116/README.md)。原工作台接入、结构/任务消费者切换、旧发布迁移与正式交付继续实施。当前57项为17项IN_PROGRESS、40项DRAFT、0项DONE。

## 2026-11-16 原工作台定义发布动作

S3/T04、S8/T01、S10/T01子范围接入独立定义发布、撤回和记录，区分已保存设计与选中发布版本；保留原数据交付入口及版本/生命周期历史。未知结果同键显式重试、冲突重新读取后显式提交、历史只读及旧接口故障隔离已验证。

[源码、118项前端回归及双浏览器组件证据](../../it/f3-modeling/implementation-definition-publication-ui-20261116/README.md)。正式构建/部署、认证完整页面及业务验收仍NOT_RUN；结构/任务消费者和旧发布迁移继续实施。当前57项仍17项IN_PROGRESS、40项DRAFT、0项DONE。

## 2026-11-16 设计保存不等待来源数据可用

S2/T01、T02子范围：交互创建和定义保存核对已确认来源元数据、固定版本及授权，不再调用实时来源解析。编译、执行及原导入等实时路径保留。新增11项关键行为测试，最终312项回归含29项真实PostgreSQL全通过；[契约](assets/definition-source-metadata-contract-20261116.md)和[证据](../../it/f3-modeling/implementation-definition-source-metadata-20261116/README.md)明确范围。历史恢复动作继续实施，正式交付与业务验收未完成；57项仍17项IN_PROGRESS、40项DRAFT、0项DONE。

## 2026-11-16 历史恢复实施中

S3/T03及S9/T01开始历史定义派生和可保留来源的扩展schema子范围；核心首轮数据库验证已运行，接口、并发、完整回归与前台继续实施。本Feature当前19项IN_PROGRESS、38项DRAFT、0项DONE。前述各日期17/40为对应已提交切片当时记录，不能当作当前任务统计。

## 2026-11-16 历史设计恢复后端

S3/T03、S9/T01源码子范围已实现：精确历史设计派生新草稿，记录恢复来源，CAS/外键/严格审计保证本地一致；代码与离线/导入ODS字段结构保护继续生效。最终355项回归含53项真实PostgreSQL通过；[契约](assets/definition-restore-contract-20261116.md)与[证据](../../it/f3-modeling/implementation-definition-restore-20261116/README.md)明确范围。前台继续实施，正式交付与业务验收未完成；19项IN_PROGRESS、38项DRAFT、0项DONE。

## 2026-11-16 历史恢复前台操作

原版本记录已提供基于指定历史设计创建新草稿、精确来源读取与显式打开设计。409保留选择/说明，未知结果只读核对、不自动重试，现有未保存修改和历史只读保护保留。恢复仅ModelSpec，不包含加工映射/项目文件。136项前端通过，排版后29项相关回归通过；Chrome156/95真实组件固定接口验证通过，不是登录完整页面验收。

[源码与界面证据](../../it/f3-modeling/implementation-definition-restore-ui-20261116/README.md)。57项仍19项IN_PROGRESS、38项DRAFT、0项DONE；完整运行消费者、现代输入的不可变历史、存量状态迁移与正式交付继续推进。

## 2026-11-16 目录结构复制独立读取

原CATALOG_TABLE字段复制读取已授权本地目录元数据，STALE/API落地失败不阻止已知结构复制；权限、字段/密级/状态/表名变更和旧运行指纹保留校验。415项回归含65项真实PostgreSQL通过，见[本片证据](../../it/f3-modeling/implementation-definition-schema-copy-20261116/README.md)。物理绑定映射的字段元数据版本继续拆分，未宣称全来源已解耦。57项仍19 IN_PROGRESS、38 DRAFT、0 DONE；正式交付与真实页面验收未完成。

## 2026-11-16 开始日期文本解析

开始S11/T02子范围：同一表达式IR中增加受控年月日文本解析，先验证参数、目标类型及真实日历，不引入第二套清洗引擎。当前57项为20项IN_PROGRESS、37项DRAFT、0项DONE；本子范围尚未完成。

## 2026-11-16 日期文本解析源码子范围

原字段清洗新增4种明确年月日格式、严格日历校验与空值处理；后端能力白名单、保存/编译目标类型校验、界面格式选择使用同一配置。468项后端（含70项真实PostgreSQL）、182项前端通过，5项旧跳过保留，Chrome156/95组件验证通过。金额/异常分流、完整预览、正式交付及业务验收继续实施；不把无效值为空当作质量通过。[本片契约](assets/date-text-parser-contract-20261116.md)与[证据](../../it/f3-modeling/implementation-date-text-parser-20261116/README.md)。当前20 IN_PROGRESS、37 DRAFT、0 DONE。

## 2026-11-16 继续编码，统一安排全量测试

按用户新指令继续编写剩余代码，全量回归待全部代码完成后统一执行。金额解析、多步骤CTE、原配置桥接、原工作台编辑和设计期加工草稿保存已进入源码编写；必要编译/静态检查与功能验收分开。当前22 IN_PROGRESS、35 DRAFT、0 DONE，详见[编码账本](assets/implementation-coding-batch-20261116.md)。

## 2026-11-16 版本隔离继续编码

已开始S5/T03、S5/T04和S7/T03的子范围编码。当前57项为25项IN_PROGRESS、32项DRAFT、0项DONE；按用户要求，全部代码完成后统一开展全量测试。进度和未完成边界见[版本隔离编码记录](assets/implementation-version-isolation-20261116.md)。

## 2026-11-16 日期时间与节点检查继续编码

当前57项为29项IN_PROGRESS、28项DRAFT、0项DONE；新增S14/T01、S14/T02的必要子图声明检查子范围，真实数据预览仍未实现。日期时间解析、版本语义和剩余边界见[本批编码记录](assets/implementation-timestamp-and-step-checks-20261116.md)。未执行功能和全量测试。

## 2026-11-16运行版本与资产登记增量

[本批实现、剩余范围和验证边界](assets/implementation-asset-handoff-20261116.md)：固定运行历史加工版本，移除隐式上游执行，允许对已有物化凭证的质量失败结果定位，将最终发布的目录/血缘登记移至原后台队列。源码与测试源码编译通过，测试未执行；不表示全部代码完成。

## 2026-11-16代码文件工作区增量

[本批代码、边界与阶段记录](assets/implementation-project-files-20261116.md)：沿用原作者草稿补齐文件树、页签、搜索、改名移动删除与保存差异；功能测试留到全部编码补齐后统一开展，完整Feature未交付。

## 2026-11-16任务范围与固定依赖包编码

已补显式模型范围、独立任务修订、部署请求幂等、固定宏/包依赖及暂停后续触发。未选择依赖的物理输入消费及完整运行预算仍继续编码。见[本批记录](assets/implementation-job-scope-20261116.md)。当前30项IN_PROGRESS、27项DRAFT、0项DONE，未运行测试。


## 2026-11-17 编码收口补充

本轮补齐历史结构归属确认与原目标/任务引用、更正影响声明、ODS可见消费分页、关系与引用检测意图、部署与所选运行图谱，并继续收尾权限、历史身份和页面请求状态。当前53 IN_PROGRESS、4 DRAFT、0 DONE；DRAFT项为测试/正式交付任务，不能据此宣称所有AC完成。范围与限制见[收口契约与迁移边界](assets/implementation-closeout-contracts-20261117.md)。本轮尚未运行测试、应用迁移、正式构建或部署。

## 2026-11-17 统一验证与交付前核对

固定编码清单C1～C4已补齐，进入统一验证后修复了对应缺陷，包括关系意图草稿持久化、发布构建终态和图谱刷新重复标题。当前56 IN_PROGRESS、1 DRAFT、0 DONE。前端1109通过、5跳过；重点后端、真实SQL、运行脚本与浏览器组件回归已执行。平台全量仍有140项与原HEAD一致的基线失败，不能记为全量通过或F3验收完成。完整结果、截图和未验证边界见[统一验证记录](../../it/f3-modeling/implementation-closeout-20261117/README.md)。ARM64正式包、部署与真实页面验收待后续同SHA验证。

## 2026-11-17 ARM64构建与部署前状态

产品编码`4848f4578`与打包夹具修正`b2c70a966`已推送。84.99同SHA的6项正式镜像、运行文件包与只读升级预览已核验；完整离线镜像包受磁盘预算阻止，部署/整栈/真实页面验收尚未执行。当前57 IN_PROGRESS、0 DRAFT、0 DONE；平台140项基线失败仍未通过。详细SHA、镜像ID、包校验和、原运行容器及确认要求见[正式构建与交付记录](../../it/f3-modeling/arm64-closeout-20261117/README.md)。F2仅作为同SHA联调依赖重建，没有在本session修改或验收F2业务源码。

## 2026-11-19 四态跨模块解耦与多人编辑/物理表协作评审

多人预检版本锁定与逐表跳过首轮改进已完成开发测试并在 84.99 部署（见[专项记录 03](../../review/03-four-state-and-multiuser-build-review-20261119.md)）。随后确认纯构建四态终稿（页面标签：`草稿 / 构建中 / 构建完成 / 构建失败`），去掉建模列表对接入/运行流水的四态耦合及旧 `PUBLISHED` 准入限制，已完成本机源码实现与单元/组件测试验证（详见 **[04-四态架构定稿与同行评审指南](../../review/04-four-state-pure-build-architecture-and-review-guide-20261119.md)**；远程正式构建、容器部署与双人页面验收均为 `NOT_RUN`）。

## 2026-11-22 ODS 模板化决定

用户确认：模型包里的 ODS 定义只作建表模板，ODS 表由接入按模板建、由接入维护，模型构建与 ODS 只保留只读引用和检查（[S16](stories/S16-ODS模板化与建模只读引用/README.md)，接入侧见 [F2/S14](../F2-数据集成完善与稳定性治理/stories/S14-三类接入目标表规则统一与去阻断重构/README.md)）。由此调整：2026-11-12"ODS 字段以平台模型为准"改为以接入实际建出的表为准；2026-11-19 四态文档中"接入任务自动跟随模型构建"对 ODS 不再适用（DWD/DWS/ADS 调度自动跟随不变）；S4 中涉及 ODS 结构维护方和接入绑定的部分按 S16 执行。模型包不改，已部署现场升级时一次迁移。S16 当前为设计，实现、构建、部署和验收均为 `NOT_RUN`。
