# S10 数据治理与数仓规划

直接打开 [index.html](index.html) 阅读完整说明。正文、样式和检索脚本全部在一个 HTML 文件内，离线可读；支持目录跳转、模型检索、业务包筛选和打印。相对路径链接用于在完整仓库中核查原文件，不影响单文件正文阅读。

本目录状态保持 `TEST_BASELINE_NOT_APPLIED`：它是根据交付模型核对的规划建议，不表示已经在平台创建、启用或应用记录。真实部门公共层、数据源、schema、权限、密级与记录 ID 均须现场确认。

## 当前核对范围

核对日期：2026-11-02；内容依据：`99a77ce626b382cceec00dc3044c615f0c22b6c6`。

| 业务包 | 当前正式 ZIP | SQL / 可导入 / ODS | 接入 Excel / 测试行 | 当前大屏 |
|---|---|---|---|---|
| 项目管理 | [pjm-dbt-model-20261020-r2-integrated.zip](../pjm/models/pjm-dbt-model-20261020-r2-integrated.zip) | 73 / 53 / 10 | 10 / 155 | 12 |
| 独立设备 | [eqp-dbt-model-20261026-integrated.zip](../eqp/models/eqp-dbt-model-20261026-integrated.zip) | 23 / 19 / 4 | 4 / 187 | 2 |
| 财务管理 | [finance-dbt-model-20261026-integrated.zip](../finance/models/finance-dbt-model-20261026-integrated.zip) | 25 / 21 / 4 | 4 / 78 | 4 |
| 专利台账 | [patent-dbt-model-20261101-r3-integrated.zip](../patent/models/patent-dbt-model-20261101-r3-integrated.zip) | 7 / 6 / 1 | 1 / 100 | 1 |

合计 128 个 SQL 节点、99 个可导入业务模型、29 个技术节点、19 张 ODS、19 份接入 Excel、520 行测试数据、19 张当前大屏。历史回归 ZIP、原始工作簿副本、候选屏及配色示例不重复计数。308 项是当前 ZIP 声明的 dbt 测试数量，全部配置为 WARN，不是本次现场执行结果或已创建的平台质量规则数。

## 文件用途

| 文件 | 内容 |
|---|---|
| [governance-operating-plan.json](governance-operating-plan.json) | 治理运行建议、关键数据项、责任/质量/来源/变更模板与官方参考，未应用到平台 |
| [index.html](index.html) | 治理正文：概念与公共层、业务规划、加工链路、数据标准、统计口径、质量整改、接入发布、安全责任与验收、128 节点模型字典 |
| [governance-inventory.json](governance-inventory.json) | 从当前 ZIP manifest 提取的字典与核对快照：字段、粒度、直接上游、物理模型路径、包哈希、测试声明；规划归属沿用包外建议 |
| [business-categories-and-domains.json](business-categories-and-domains.json) | 研究所业务 `S10_PRJ` 与 7 个数据域 |
| [business-processes.json](business-processes.json) | 17 个业务过程，设备风险沿用 `EQP_PROCUREMENT` |
| [warehouse-layers.json](warehouse-layers.json) | 当前 6 个系统分层；说明公共维度 DIM 与系统 DWD 兼容存放的区别 |
| [data-marts.json](data-marts.json) | PJM、EQP、FINANCE、PATENT 共 4 个集市 |
| [subject-domains.json](subject-domains.json) | 15 个主题，设备风险沿用 `EQP_TRACKING` |

## 本次完善的关键内容

- 修正“专利只有静态维度”的过期说明；当前 r3 包已有 ODS、明细、汇总、应用与大屏。
- 区分交付包、数据域、业务过程、集市、主题域、部门公共层和物理数仓；设备采购、付款、风险均属于独立 EQP。
- 项目预算执行金额为预付 + 账面成本 + 应付；财务预算已执行金额按账面成本。分别命名、分别核对，不因都称“预算”而合并。
- 财务和专利当前包包含 FINANCE / PATENT 语义键，需要映射现场 ID；PJM / EQP 不带 domainCode。不能笼统声称所有包都没有规划属性。
- 增加 Excel、API、数据库来源的统一治理步骤，区分文件专用追溯字段与其他来源能力；不把 varchar(500) 定义为所有来源的通用标准。
- 补充质量规则、WARN 处置、业务责任角色、来源密级、资产与页面验收；待规划能力明确标为待实施或待确认。
- 旧 ODS 自动结构迁移与“重建”选项仍按 Sprint108 F2 设计管理；本文不宣称已实现，也不执行 DROP、迁移或接入重跑。

## 持续治理补充（2026-11-02）

本轮治理方案依据提交 `52f545488`；模型数量、字段与依赖沿用已核对的 `99a77ce62` 快照，并再次核对四个 ZIP 哈希。主 HTML 整理为 16 个章节，新增以下内容：

| 内容 | 补充产出 | 状态 |
|---|---|---|
| 页面和术语优化 | 数据域管理按业务分类导航；“主题域”建议称“分析主题”并收进集市详情；模型设置分业务归属和分析用途 | 设计建议，程序未改 |
| 业务术语与关键数据项 | 8 个术语、10 组有真实字段依据的关键数据项、指标定义模板 | 字段已核对；标准和阈值待业务确认 |
| 共享维度规划 | 6 行业务过程与维度复用矩阵，说明项目、设备、组织、人员、日期和状态的复用边界 | 不表示已有统一主数据或完整历史维度 |
| 来源约定与时效 | Excel / API / 数据库接入差异、业务时间/水位/接入/加工/可用时间、容量画像模板 | 真实参数与 SLA 待确认 |
| 治理运行 | 责任矩阵、六类质量检查口径、问题/复核/豁免记录、六项治理度量 | 建议制度，不把现有 WARN 静默改为阻断 |
| 血缘、变更与保留 | 关键链路记录、6 类变更影响、4 类保留对象和分阶段实施清单 | 沿用现有资产身份与 F2 设计，不执行迁移或删除 |

[governance-operating-plan.json](governance-operating-plan.json) 是上述建议的结构化版本，状态为 `PROPOSED_NOT_APPLIED`；不是平台导入文件，也不是新增产品台账。负责人姓名、目标、运行周期、容量、保留时长等未知项保留为空或待确认，不编造默认值。

不同产品对数据域、主题域和业务分类关系的定义不完全相同。常见方法用作参考，DTS 的单父分类关系、对象身份、权限和版本限制继续遵守当前实现；需要扩展的能力单独设计、验证。页面优化承接现有 F2/S4/T01，不因本次文档完善而标记任务完成。

官方方法参考（核对日期：2026-11-02）：

- [DataWorks 业务规划](https://help.aliyun.com/zh/dataworks/user-guide/business-planning)：业务域、过程、集市和分析主题的分工。
- [IBM Data governance](https://www.ibm.com/think/topics/data-governance)：责任、标准、流程和审计。
- [Government Data Quality Framework](https://www.gov.uk/government/publications/the-government-data-quality-framework/the-government-data-quality-framework)：质量维度与适用目的，不作为本项目强制监管要求。
- [Microsoft Learn Data and AI governance](https://learn.microsoft.com/en-us/azure/databricks/lakehouse-architecture/data-governance/)：统一目录、血缘与访问审计思路。

## 业务过程英文缩写与页面字段

在 HTML 的“业务规划清单”中已展开 17 个业务过程，新增“英文缩写 processId（列表：过程编码）”列，可直接参考填写。

- 新建页面的“英文缩写”与列表“过程编码”是同一字段 `processId`，并不是两个独立业务属性。
- `business-processes.json` 的 `code` 保留既有包外规划键，新增 `processId` 表示页面填写值。例如 `PRJ_PROGRESS` → `prj_progress`；`PATENT_REGISTER` → `patent_register`。
- 服务端将大写转为小写；允许 2～64 位，首位为字母或数字，其余为字母、数字、下划线或连字符。四个财务过程保留原有连字符形式。
- 新建时还需填写“中文名称”、选择“数据域”，可补充“业务定义”。编辑已有过程时不能直接修改英文缩写和数据域；先核对当前记录，再映射或创建。
- 依据：前端 `PlanningEditors.tsx` 的业务过程表单、`planningProjectionService.ts` 的列表列映射、服务端 `Sprint64GovernanceService.requiredProcessId`。本次仅补充文档，不修改表单或创建现场记录。

## 配置与维护边界

建议顺序：业务分类 / 数据域 → 分层 → 业务过程 → 集市 → 主题 → 确认部门公共层与来源 → 检查 ZIP / 生成草稿 → 构建 ODS / 接入 → 构建下游 / 质量对账 → 发布 / 资产登记 → 大屏绑定与验收。

集市属于业务分类，可跨数据域；主题属于集市。维度定义可以按授权共享，但具体物理模型仍有部门归属。整包设置提供默认值，分组设置用于真实差异与维度定义确认；不能把 ODS 表名当成工作区。

当前包以 [delivery-manifest.json](../delivery-manifest.json) 和 [content-index.json](../content-index.json) 为准，模型字典逐条读取 ZIP 的 `target/manifest.json`，字段与依赖不靠表名猜测。旧业务 `planning/asset-map.json` 的模型部分有历史来源路径，ODS 另在 `odsTables`；财务旧 `screens` 数组为空，但正式交付已含 4 张屏。本文以当前 ZIP、`models/current/` 与交付清单对齐展示，不在本次文档任务中修改这些生成文件。

本次保留 5 份规划清单的全部编码、数量与父子关系，仅补充说明和用途；未向现场应用。后续若运行 `manage.py sync` 重新生成规划清单，必须 review 差异，防止旧描述回退。模型或交付清单改变后，重新核对包哈希、节点数量、依赖、接入 Excel 和当前屏，再同步 HTML 与字典快照。

静态文档核对、模型测试声明、真实构建、容器部署、资产登记和现场页面验收分别报告。

## 前两轮文档校验（本轮复核另记）

- 当前 4 个 ZIP 的 SHA256 与交付清单一致，逐一核对 128 个节点的字段、直接依赖、源码路径与测试声明。
- HTML 的 197 个链接与目录锚点均有效；5 份规划清单的全部编码、数量与父子关系保持不变。
- Chrome 156 完成 11 项阅读检查：默认 99 个模型、包含技术节点时 128 个、业务筛选、名称检索、详情展开、空结果、重置、目录跳转与打印样式。
- 在 1366×900、768×900、390×844 下无页面横向溢出，未发起外部资源请求，无脚本错误。主文档可单独离线打开。
- 以上为文档与阅读交互检查，不是 DTS 模型导入、构建或现场业务验收。

本次英文缩写补充：17 个 processId 与现有服务端规则一致，包外规划键及业务归属保持不变；HTML 的英文缩写清单默认展开，已核对浏览器显示。

## 本轮复核

见 [governance-review.json](governance-review.json)：16 个章节、212 个 HTML 链接与锚点、10 组关键数据项、6 行维度复用矩阵的引用校验通过，四个正式 ZIP 的哈希未变。原模型字典仍为 128 节点，已有内嵌检索脚本未改。

Chrome 156 完成 11 项阅读回归及 5 个新增章节定位检查；三种窗口宽度无页面横向溢出，无脚本错误和外部资源请求，检索、筛选、业务过程清单与打印样式正常。外部方法参考仅为可选链接，正文离线可读。

本轮仅完善文档和建议清单；真实配置、规则执行、模型构建、部署及业务验收均未执行。
