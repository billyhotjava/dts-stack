# 技术协议差距复核与 Jira 跟踪（2026-11-10）

已将原85条对账记录及补充9条拆为144个独立跟踪事项，创建并逐张核验 **S10DC-247—S10DC-390**。工作性质包括功能整改、已有能力验收和交付取证，**144不是功能缺失数，更不是合同完成率**。

- [Excel：原表新增Jira列、逐项明细、本轮复核及 11-30 完善意见](protocol-gap-review-20261110.xlsx)
- [CSV：144个事项与Jira一一对应](protocol-jira-tracking-20261110.csv)
- [只读证据与Jira核验记录](evidence/20261110-review.json)
- [Jira事项筛选](https://jira.yuzhicloud.com/issues/?jql=project%3DS10DC%20AND%20labels%3D%22protocol-gap-20261110%22)

> **2026-11-30 增量更新说明**：保留下文 2026-11-10 历史基线记录不变，文末已补充 [2026-11-30 增量复核与基于当前 DTS 功能的完善意见](#2026-11-30-增量复核与基于当前-dts-功能的完善意见)（对照 `v2.2.4 @ 64ec05f93`）；配套 Excel 已在「逐项Jira跟踪」新增 `N～Q` 列并新增「11-30复核与完善意见」工作表，原 9 表及 11-10 历史判断均原样保留。

## 复核依据与方法

协议原件为 [docs/req/dts.pdf](../../../docs/req/dts.pdf)，18页，SHA-256 `4146fa231e6b272a77bbd2760c20cce18d799d6effaeea5f5894d53f286f7176`。本轮逐页视觉核对全部18页，未将协议发送至外部OCR或其他公开服务。

读取了protocol-gap目录的索引、v4/v5/v6报告、85条CSV及原Excel，并回看历史缺口登记册。v4/v5的“11 P0 + 25 P1”混用了条款、子功能及实现形式，不能直接沿用为当前缺失项计数。v6对原文口径和实现证据的分层基本正确，但不等于当前状态，也未穷尽协议全文。

当前产品源码以远程 `116.204.84.99:/opt/prod/s10/v2.2.3 @ 4aa01440be38fc3a2e883a597297e05a2be4a1c7` 为基线。本地 `v2.2.4 @ b2df9e8d819e4f44bdd5e44bff735061276fe1cc` 的产品源码、服务与构建配置和该基线一致。交付文档在规定远程开发目录内生成，再同步到用户指定的本地 `worklog/v2.2.4/req/`；不修改产品代码和原协议差距目录。

GitNexus当前索引的lastCommit与远程基线一致，尝试概念查询时原生库报缺少 `libssl.so.3`，未取得查询结果；没有把空结果当作能力不存在。关键结论直接读取原报告指定的源码、调用路径和测试资产交叉核验，本轮未修改索引依赖或产品符号。

## 主要复核发现

1. **生命周期审批策略较11月1日发生变化。** `GovernanceProperties.java:12`和`application.yml:516`将`relaxed`默认为true；`CatalogLifecycleControlService.java:133`允许部分操作本人确认后执行。协议p7要求各阶段审批通过后才可执行，研发选择不能代替双方批准的范围变更。以 [S10DC-279](https://jira.yuzhicloud.com/browse/S10DC-279) 跟踪；实际审批角色、层级依批准方案确认，不擅自要求协议未规定的固定双人审批。
2. **共享数据量未成立。** `CatalogGovernanceWorkbenchService.java:117`的共享分支把部门与数据量均设为null，无法证明真实共享数据量，按部门筛选也有漏统计风险。以 [S10DC-280](https://jira.yuzhicloud.com/browse/S10DC-280) 单独跟踪。
3. **成功销毁统计存在明确状态不匹配。** `CatalogLifecycleControlService.java:724`写入`SUCCEEDED`，但`CatalogGovernanceWorkbenchService.java:136`筛选`SUCCESS`，成功销毁记录无法匹配。测试源码`CatalogLifecycleDestructionIT.java:281`也断言`SUCCEEDED`。以 [S10DC-281](https://jira.yuzhicloud.com/browse/S10DC-281) 单独跟踪。此为源码可直接证明的不一致，本轮未在现场执行销毁或构造数据验证。
4. **多项v6缺口仍有直接依据。** DOC仍被白名单和签名校验排除；附件上传/删除未接维护审批；文件接入仅XLSX/XLS/CSV；Addax的CDC关闭，Airbyte仍是future；脚本运行仍模拟；开放接口只有查询/批量/健康路由；ReportFactory只接受html/markdown；告警列表仍为质量失败汇总。这些分别建立需求或整改任务，不以配置名称或依赖包判完成。
5. **交付材料不能仅按文件存在判断。** `worklog/v2.2.3/spec/`八份`正文.md`均没有非空、非标题正文。已有`docs/user-guide`及实施设计应复用，但需对齐当前交付版并取得正式评审和签收。外部机构测评、资质、驻场、培训、介质、里程碑及质保材料未取得，不等于项目未履约，以取证任务跟踪。
6. **原85条遗漏了门户要求。** 协议p2明确多系统单点登录、任务待办集成、接收用户需求、新增报表通知。已有工作台待办汇总平台内权限、质量和结构变化事项，不能证明外部系统已接入。新增4条门户对账及5条实施/履约取证，见Excel“补充条款”。这些需进一步实际验收或补材料，未凭关键词零命中判绝对无实现。
7. **运行密码策略及失败保护仍未配置到位。** 本轮只读查询实际S10 realm，`passwordPolicy=null`、`bruteForceProtected=false`、`permanentLockout=false`、`failureFactor=30`。更新证据N04，与源码seed及旧记录一致；[S10DC-307](https://jira.yuzhicloud.com/browse/S10DC-307)、[S10DC-308](https://jira.yuzhicloud.com/browse/S10DC-308) 分别跟踪。没有修改运行配置或试验登录锁定。

## 保留与纠正的原文边界

固定四级主题树、必须Webhook、DOC/PDF在线预览、必须独立TV模式、必须buildx交叉构建、必须特定湖仓/存储产品，均不直接作为本协议欠账。原文性能指标为单表 **≤3s**、复杂 **≤6s**，不是严格小于；文件传输和模型运算等资源密集场景存在原文例外。集群与负载均衡的△标记和研发内部P0优先级分开记录。

密码复杂度、失败锁定阈值及密码算法/设备的具体要求来自批准的安全控制方案与指定机构，不由本表臆定。本轮不下载或推断未取得的BMB标准全文。主题、文件分组、预警通道、半/非结构化数据范围、信创与浏览器具体版本均按甲方确认的验收口径推进。

## Jira拆分和查重

检索并读取了本项目前246张问题单，未找到可完整替代本轮单项验收范围的同义跟踪单。历史S10DC-31、61、63、143等作为相关背景在对应新单说明中引用，不扩大旧单范围、不将其已解决状态当协议整体通过，也不重新打开旧单。总体来源关联S10DC-239第6项。

本轮新建23张“需求”、2张“缺陷”和119张“任务”，均为“开放”。每张单包含：独立事项编号、协议条款及页码、当前状态、证据基线、验收条件和关闭所需材料。Jira项目尚无正式修复版本，使用标题`[v2.2.4]`及标签`v2.2.4`、`dts-protocol-gap`、`protocol-gap-20261110`标记；未创建项目版本或承诺交付日期。

总表和分类页的同一条款映射同一组单号；同一内容在部署要求和交付文件中重复出现时只建一单，例如部署手册、用户手册和完整测试报告。一个条款若包含多个独立内容，则分别建单：文件DOC与维护审批、MQ与JSON与日志、图形加工各组件、4类业务指标、逐系统集成等。在“逐项Jira跟踪”中每行恰好一张单。

| 工作性质 | 数量 |
|---|---:|
| 验收取证 | 35 |
| 功能补齐 | 23 |
| 实现与验收 | 26 |
| 配置与实现整改 | 1 |
| 研发缺陷 | 2 |
| 配置整改 | 2 |
| 外部材料与整改 | 1 |
| 外部材料 | 17 |
| 交付文档 | 14 |
| 兼容性验收 | 4 |
| 范围确认 | 1 |
| 性能验收 | 3 |
| 实施验收 | 14 |
| 交付取证 | 1 |

## Excel使用与保真

原9个工作表名称、原有单元格值及历史判断保持不变。原总表及4个分类页只新增K列“Jira问题单”，P0页新增H列。表格筛选和打印区域延伸到新增列。单号为一项时直达Jira，多项时跳转逐项明细，每张单在那里提供独立直达链接。

新增“本轮复核”“逐项Jira跟踪”“补充条款”三个工作表。前者展示当前增量发现；原复核总览中的v6统计仍为11月1日历史统计，不将其改写为本轮完成率。原P0-3继续保留历史关闭；P0-6映射到权限完整性验收，不凭历史关闭重写当前状态。

原表页眉/页脚存在openpyxl无法解析的格式，生成时恢复原XML节点，避免保存时丢失。保留原表证据/PDF链接，并验证移动到req目录后相对路径仍可解析。

## 运行版本与验证边界

只读记录了platform、ingestion、Keycloak、Airflow、PG、Kafka及入口容器，均为ARM64。platform镜像ID为`sha256:3fb791213bccc1aac355e3b7eea7910986609e8fa4de3768db3ca2628ef238bb`，revision=`643b9e5b4e0acac22ffcc3bbfe8456a172fd17ae`；ingestion的revision=`e56bacc2779e00bf8f328b1daab19ac0ff573343`。运行容器的revision与本轮源码SHA不同，不能据源码认定已部署或验收。

- 源码/测试：已只读复核关键源码和既有测试意图；未运行产品单测、集成或性能测试。
- 正式构建/交付包：未执行构建、打包或正式产物一致性验收。本目录是协议对账材料，不是产品交付包。
- 容器部署：仅查询容器、镜像元数据及选定安全策略；未升级、重启或修改部署配置。
- 真实页面/业务验收：仅登录Jira并核验问题单；没有执行DTS业务页面或客户验收，不将Jira读写成功当DTS功能通过。

已验证144张单的标题、编号、条款和验收条件与Excel/CSV一致，所有94条对账记录均可追踪到单号；原表和分类视图映射一致。交付文件中不包含密码、会话Cookie或认证配置。

---

## 2026-11-30 增量复核与基于当前 DTS 功能的完善意见

### 复核基线与总体结论

对照 2026-11-10 本地源码基线 `b2df9e8d8` 至当前 `v2.2.4` 分支 `HEAD`（`64ec05f93`，2026-11-30），期间累计合入 **266 个**产品源码/构建/交付提交。整体变化呈现明显结构性特征：

- **底座稳定性与业务交付显著增强**：近期研发投入集中在 F2 数据集成稳定性与 ODS 模板化、F3/F4 建模重构与多步可视化转换管道、F5 大屏服务端精确部门范围与跨部门快速授权、Sprint110 F1–F8 独立 `dts-dataservice` 对外数据服务、Sprint110 F9 用友 ERP（OPM）接入、Chrome 95 全面兼容，以及财务/PJM/设备/专利/质量 5 大业务域模型与 **22 份当前正式大屏 JSON**。
- **协议纯新增功能缺口与低成本缺陷仍待集中收口**：
  - **23 项「功能补齐」**：仅 **1 项**源码已补齐（`PG-002` DOC 格式），**22 项尚未实现**；
  - **2 项「研发缺陷」+ 3 项「配置/实现整改」**：**5 项全部未修复/未整改**，且 11-12 新增同类配置漂移 `dts.modeling.publication.quality-bypass=true`（`ModelPublicationQualityReconciler.java:29`）尚未回收；
  - **26 项「实现与验收」**：图形化数据加工（`PG-016~027`）与清洗（`PG-030`）取得重大代码进展（已有 `SOURCE/MAP/FILTER/DEDUP/JOIN/AGGREGATE/UNION/WINDOW/TARGET` 节点，仍缺 **拆分 SPLIT** 与独立 **排序 SORT**），其余可视化 6 项交互、门户 3 项、增量备份、质量预警与多节点集群基本无新增代码；
  - **四阶段边界**：本轮仅完成源码与交付记录静态核验，未执行全量测试、正式出包、部署变更或甲方业务验收；最新完整 ARM64 镜像归档仍为 11-20（`fd3523ea6`），84.99 据 11-26 试用报告运行 `575351570` 等批次（含 `S10DC-422` 补丁），`25.38` 模拟现场尚无本期升级记录。

### 144 项按工作性质进度变化汇总（11-10 → 11-30）

| 工作性质 | 项数 | 11-30 最新核验状态 | 剩余核心重点 |
|---|---:|---|---|
| 功能补齐 | 23 | **1 项源码已补齐**（`PG-002` DOC）；**22 项未实现** | 附件维护审批、MQ/JSON/日志/CDC、填报 5 项、脚本真实执行、元数据审批发布、敏感值扫描/批量脱敏、定时备份联动、标准联动质量、开放接口 4 项、Word 报表、自定义系统告警 |
| 研发缺陷 | 2 | **0 项修复** | `PG-034` 共享数据量写死 `null` 且未按 `dataset_id` 去重；`PG-035` 销毁状态 `SUCCEEDED` vs `SUCCESS` 不匹配 |
| 配置与实现整改 / 配置整改 | 3 | **0 项整改** + 新增 1 项漂移 | `PG-033` `relaxed=true`、新增 `quality-bypass=true`、`PG-061/062` Keycloak 口令策略与防爆破关闭 |
| 实现与验收 | 26 | **~11 项源码大幅推进**；**~15 项无实质推进** | 图形加工补齐独立排序与拆分决策并做端到端验收；补齐或书面确认可视化 6 项交互、门户 3 项、增量备份、质量预警、集群/负载（△） |
| 验收取证 | 35 | 增量水位边界冻结、大屏权限、标准/建模/资产/升级脚本显著增强 | 绑定最终 ARM64 包在 84.99/25.38 完成逐项真实验收与签字 |
| 实施验收 | 14 | ERP（OPM 本机就绪）、对外交换（`dts-dataservice`）、5 域模型与 22 份大屏大幅推进 | 用友真实账套、PLM/QMIS/一体化平台/第三方真实应用联调与甲方指标/驾驶舱对账 |
| 兼容性验收 | 4 | `4cabec8b7` 完成 Chrome 95 工程兼容 | 补齐 360（78+）/奇安信回归、四库实测、信创 CPU/OS 矩阵及 **`PG-073` 信创运行库口径确认** |
| 性能验收 | 3 | 尚无绑定交付版本的压测报告 | 完成 1000 在线/200 并发、≤3s/≤6s、≥500 QPS 正式压测 |
| 交付文档 | 14 | 11-26 产出阶段性升级/测试/试用/源码说明 4 份文档 + MDM/ERP 草案 | `worklog/v2.2.3/spec/` 8 份正文仍仅骨架；需汇总定稿全部 14 份正式评审签收版 |
| 外部材料 / 交付取证 / 范围确认 | 20 | 仓库未归档外部签收件 | 资质、驻场、专家、培训、T0、离线/在线密评、两套介质签收、BI 标准及 `PG-142` 书面范围确认 |

### 近期已取得实质进展的模块与证据

1. **`PG-002`（DOC 格式上传下载）**：`a88e90128`（11-15）与 `8653e6a7b`（11-24）已在 `DataStandardProperties.java`、`application.yml:517` 纳入 `doc`，`AttachmentSignatureValidator.java:57-67` 通过 OLE2 复合文档头与 Apache POI `POIFSFileSystem` 校验 `WordDocument` 流，并补齐前端标准文档页签（`StandardDocumentsPanel.tsx`）与单测。
2. **`PG-016~027`（图形化数据加工）& `PG-030`（字段清洗）**：`bb6ec93c6`、`b6e28fd4c`、`af8134410`、`8bc720225`、`fc4fba590` 落地 `ModelTransformPipeline`（支持 `SOURCE / BASELINE / MAP / FILTER / DEDUP / JOIN / AGGREGATE / UNION / WINDOW / TARGET`）、`ModelTransformPipelineEditor.tsx`、文本/数值/日期/时间戳/码表清洗与字段标准发布校验，统一编译为受控 dbt SQL。
3. **`PG-010`（增量一致性）**：`069811d95` 冻结并持久化增量读取边界，`37cf3d2aa` 落地分范围文件替换与有界增量回看（`IncrementalReplayPolicy` / `IncrementalWatermarkSql`）；`F2/S1` 的 T02（同水位迟提交去重）与 T03（时区统一）仍在收口。
4. **`PG-112`（对外数据交换）**：Sprint110 F1–F8 新建独立 `dts-dataservice`，统一外部应用令牌、IP 白名单、限流与审计补送，停用旧 `/openapi/**` 返回 `410`，84.99 已验主数据接口 `/openapi/mdm/v1/*` 与数据产品发布首版。
5. **`PG-107`（ERP 接入）**：Sprint110 F9（`502f0a58f`、`8aba8634a`、`cf166b3ca`、`0d65b4669`、`f8065fb6c`）完成 YonBIP OPM 接入引擎加固、内置凭据向导、内网地址放行、业务响应校验与单资源完整快照发布，本机模拟服务端与 PG 集成测试通过。
6. **`PG-038`（权限）& `PG-100~105`（业务成果）**：Sprint109 F5（含 `64ec05f93`）落地大屏服务端精确部门范围与跨部门快速授权；新增质量域 NCR 与质量目标模型看板（`324bfdd47`、`5456e64ea`），全量 ODS 业务字段扩容 `text`，沉淀 22 份当前正式大屏 JSON。

### 基于当前 DTS 功能的分梯队完善意见

以下建议严格坚持 **“复用现有 DTS 菜单、服务、管道与运维脚本，不另造平行系统”** 原则，具体到每一条（`PG-001 ~ PG-144`）的落地意见已同步写入 [protocol-gap-review-20261110.xlsx](protocol-gap-review-20261110.xlsx) 的「逐项Jira跟踪」（`N～Q` 列）与「11-30复核与完善意见」工作表：

#### 第一梯队：立即止血修复（1–2 人日清零高危缺陷与门禁项）

1. **修复两项生命周期统计硬缺陷**：
   - `PG-035`（1 行代码）：将 `CatalogGovernanceWorkbenchService.java:136` 的 `p.result_status='SUCCESS'` 改为 `'SUCCEEDED'`（与 `CatalogLifecycleControlService.java:721` 一致）并去重同一资产重复证明；
   - `PG-034`（约 0.5 人日）：`SHARED` 分支关联 `catalog_dataset` 与 `latest_volume`，按 `distinct dataset_id` 去重统计真实 `owner_dept` 与 `data_volume`，不再把授权条目数当共享数据量。
2. **回收默认绕过开关与补齐安全配置**：
   - `PG-033` 及新增基线漂移：将生产配置默认值收回 `dts.platform.governance.relaxed=false`、`dts.modeling.publication.quality-bypass=false`，按甲方批准的审批角色矩阵执行六阶段管控；若需保留局部简化，须先走 `PG-142` 取得双方书面确认；
   - `PG-061/062`：按批准安全控制方案同步更新 `services/dts-keycloak/realm-dts.json`、`bin/lib/dts-keycloak-realm.sh` 及运行态 S10 realm 的 `passwordPolicy` 与 `bruteForceProtected` 并留存弱口令拒绝与失败锁定实测证据。
3. **交付清单与日常阻断清零**：
   - 刷新 `worklog/v2.2.4/s10/datagovernance/06-delivery/delivery-manifest.json` 中 11-26/30 更新质量模型后新增的 2 处哈希偏差（`dim_quality_inspection_type.sql` 声明 `58caf0caca6f` vs 实算 `36f8ca05222b`；`schema.yml` 声明 `d896079897ee` vs 实算 `a0e43a9e99c3`）；此前 11-23 发现的 12 份大屏 JSON 哈希偏差已对齐；
   - 顺带清零高频日常源码单：`S10DC-245`（跨项目归档同名冲突预检）、`S10DC-242`（移除 `MetricWorkspaceLayout` 右侧重复指标导航）、`S10DC-241`（工作台业务域筛选）、`S10DC-413`（新建模型菜单点空白关闭）。

#### 第二梯队：22 项硬缺口与重点功能的 DTS 架构落地建议（先做范围决策，再按梯队开发）

| 模块领域 | 涉及编号 | 当前 DTS 可复用底座 | 推荐完善方案（低改造成本优先） |
|---|---|---|---|
| **报表 Word 与 CSV 交换（低成本快赢）** | `PG-057`、`PG-049` | `dts-analytics/pom.xml` 已内置 `poi-ooxml 5.3.0`；`dts-dataservice` `OpenDataResource` 已支持 JSON/SimpleXml | ①`ReportFactoryService` 直接用 `XWPFDocument` 增加 `docx` 输出分支；②`OpenDataResource` 增加 `Accept: text/csv` RFC4180 流式导出（UTF-8 BOM）。工作量小，建议直接补齐。 |
| **门户需求与报表通知（低成本快赢）** | `PG-138`、`PG-139`、`PG-137` | `DataManagementWorkbenchPage`、`WorkbenchService`、`IssueTicketService`、`DashboardPublicationService` | ①`PG-138` 在工作台增加“用户需求提报与跟踪”卡片/列表；②`PG-139` 订阅报表/大屏发布事件写入受权站内通知并在工作台提示；③`PG-137` 明确外部待办系统后在 `WorkbenchService` 增加待办适配接口（无外源配合则走 `PG-142`）。 |
| **图形加工补齐与脚本真实执行** | `PG-026`、`PG-022`、`PG-028` | `ModelTransformPipeline`、`ScriptStudioService`、`PgStatementExecutor`、`dts-airflow-scheduler` | ①`PG-026` 在 `ModelTransformPipeline` 新增轻量 `SORT` 节点；②`PG-022` 评估多目标分支编译或与甲方书面确认以多下游过滤模型替代；③`PG-028` 替换模拟执行：SQL 走受控 `PgStatementExecutor`，Python/Shell 经 Airflow 受限执行器实跑并回传实时日志、超时与取消状态。 |
| **标准文件与元数据审批流** | `PG-003`、`PG-032` | `DataStandardAttachmentService`、`CatalogMetadataService`、`AdminWorkflowConfigClient`、`CatalogLifecycleRequestService` | 统一复用既有审批配置与工作台待办：附件上传/替换/删除先入待审态，审批通过再切换生效或物理删除；元数据采集先落 `STAGING` 差异版本，审批通过再发布 `PUBLISHED` 刷新目录与血缘。 |
| **开放接口扩展（统一落位 dataservice）** | `PG-046`、`PG-047`、`PG-048` | `dts-dataservice`（外部应用/令牌/IP/限流/审计）、`dts-platform` 元数据与 `ReferenceCodeService` | 严守 Sprint110 单一对外入口：新增 `/openapi/metadata/v1/assets*`（元数据）、`/openapi/dict/v1/codes*`（公共码表字典）、以及默认关闭且需显式字段/主键白名单授权的 `/openapi/data/v1/{code}/write`（受控更新 + 幂等 + 审计）。 |
| **定时与增量备份联动** | `PG-041`、`PG-042` | `bin/dts-backup`、`dts-airflow-scheduler`、`dts-pg`（PostgreSQL 17.6）、`SecurityBackupService` | 不在 Java 里另造备份引擎：①`PG-041` 由 Airflow/cron 按计划调用 `bin/dts-backup`，执行后回调 `SecurityBackupService.recordRun` 写回产物与成败状态；②`PG-042` 利用 PG 17 原生 WAL 归档或 `pg_basebackup --incremental` 扩展增量备份与 PITR 恢复演练。 |
| **敏感值扫描、批量脱敏与质量联动** | `PG-039`、`PG-040`、`PG-044`、`PG-045` | `CatalogClassificationService`、`MaskingFunctions`、`DataStandardService`、`QualityRuleService`、`IssueTicketService` | ①`PG-039` 新增敏感正则/字典规则表并异步抽样扫描真实字段值；②`PG-040` 复用 `MaskingFunctions` 经受控 SQL/Airflow 批量产出脱敏副本；③`PG-044` 标准发布事件自动更新或标记关联质量规则待同步；④`PG-045` 质量失败自动派发责任人工作台预警待办。 |
| **自定义系统告警规则** | `PG-059` | `OpsService`、`OpsRunSyncScheduler`、`OpsAlertLogPage` | 新增 `ops_alert_rule`（耗时/错误率/资源/采集与建模失败阈值）与 `ops_alert_event`（确认/处置/恢复），由调度周期评估并汇总至现有 `OpsAlertLogPage`（保留质量失败为内置来源）。 |
| **多源与实时采集** | `PG-006`、`PG-007`、`PG-005`、`PG-008` | `FileUploadService`、`ManagedFileLandingGuard`、`SourceConnector` SPI、既有 Kafka | ①`PG-006/007` 直接在 `FileUploadService` 扩展 `JsonParseService`（数组/NDJSON）与 `LogParseService`（模板/正则解析+错误行定位），复用宽表落盘；②`PG-005` 基于既有 Kafka 实现轻量 `KafkaSourceConnector`；③`PG-008` CDC 先与甲方确认范围，确需实时优先评估轻量化 Debezium Embedded 复用 Kafka，否则分钟级增量 + `PG-142` 书面确认。 |
| **数据填报全链路（5 项 ★）** | `PG-011~015` | 字段标准类型模型、`WorkbenchService`、`EasyExcel 3.3.2`、受管 ODS 宽表与部门权限 | 需第一时间用 F1 原型与甲方确认本期开发或书面分期（`PG-142`）；若本期开发，采用“轻量 JSON Schema 表单→任务派发至个人待办→在线填报/EasyExcel 模板导入错误定位→自动落受管 ODS 汇总表直通建模大屏”闭环方案。 |
| **可视化设计器 6 类交互** | `PG-050~055` | `dts-platform-webapp/src/analytics/pages/screens/`（`ScreenRuntimeContext`、`InteractionLayer`、`StructuredActionDialog`、`RuntimeActionPanel`） | 在既有运行态上下文扩展统一交互编排（`trigger` 条件触发、`transformer` 受控转换、`timer` 组件定时器与卸载清理、`highlight/select` 高亮选中联动、`toggleVisibility` 显隐与 `switchPage` 多页切换透传参数），禁用任意 `eval`。 |

#### 第三梯队：已大幅推进模块的收口构建与联调验收

1. **完成剩余关键收口并出最新 ARM64 全量正式包**：完成 `F2/S1` 的 T02/T03（同水位迟提交与时区统一）及第一梯队止血修复后，在 `84.99` 从干净 `v2.2.4` 分支按 `imgversion.conf` 正式构建全套 ARM64 镜像与离线升级包，并在 `84.99` 与 `25.38`（1107 现场基线）完成升级/回退验证。
2. **闭环外部系统与业务成果联调**：
   - `PG-107`（用友 ERP）：按 F9 对接启动确认单 §6 取得测试地址、新凭据及主键/`ts`/`dr` 答复后，在 84.99 实测真实账套并核对预算执行金额；
   - `PG-112`（对外数据交换）：升级部署 F6–F8 补差镜像后，与第三方应用完成真实令牌/IP/密级调用及审计验收；
   - `PG-108/109/111/066/136`：并行推进 PLM、QMIS、一体化平台人员组织、PKI/USBKey 真机与多系统 SSO 联调；
   - `PG-100~105`：基于已沉淀的 5 大业务域模型与 22 份正式大屏，导入甲方真实数据完成指标口径与领导驾驶舱签收。

#### 第四梯队：非功能验收、交付文档定稿与外部材料并行线

1. **尽早锁定高风险非功能口径**：立刻与甲方确认 **`PG-073` 平台运行库指定信创版本**（PG 兼容系如人大金仓 PG 模式/openGauss 适配成本可控；若要求非 PG 系须尽早评估并在 `PG-142` 明确边界），以及 **`PG-079/080` 多节点集群（协议 △ 项）** 的硬件资源与交付范围。
2. **并行执行压测与兼容回归**：在最终 ARM64 正式包上开展 `PG-081~083`（1000 在线/200 并发、≤3s/≤6s、≥500 QPS）压测、`PG-072`（360 极速 78+/奇安信浏览器）回归、`PG-071`（信创 CPU/OS 矩阵）及 `PG-074`（达梦/Oracle/MySQL/SQL Server 逐库实测）。
3. **14 份交付文档定稿与 20 项外部材料归档**：复用 `docs/user-guide`、`docs/intergration/mdm`、`s10/req/erp` 及 `worklog/v2.2.4/s10/release/20261126/` 阶段性升级手册/测试报告/试用报告/源码说明，补齐全部 14 份正式交付文档正文（纸质 1 套 + 光盘 2 套可编辑版与盖章扫描版）；同步由项目经理归档资质、驻场、专家、培训、T0 里程碑、离线/在线密评与 `PG-142` 书面范围确认材料。

### 2026-11-30 Excel 增补与保真说明

- 原 9 个历史工作表（`复核总览`～`口径与使用说明`）以及 `补充条款`、`本轮复核`（11-10 历史页）的全部单元格值、35 个汇总公式、页眉/页脚与既有超链接 **100% 保持不变**；
- 同步修复了原 11-10 导出件中导致 Microsoft Excel 无法打开的 OOXML Schema 缺陷：将 `sheet2～9` 的 `<headerFooter>` 调整至 `<pageSetup>` 之后、`<tableParts>` 之前（符合 ECMA-376 `CT_Worksheet` 顺序）；修复 `table1～6` 损坏的表格区域（原 `A5:K0`、`A5:K2`、`A5:K9`、`A5:K7`、`A5:H8` 恢复为实际数据区 `A5:K90`、`A5:K42`、`A5:K29`、`A5:K17`、`A5:H18`）；去除 `本轮复核` 多余重复 `<selection>` 节点；统一转换为 Excel 原生 `xl/sharedStrings.xml`（`t="s"`）、标准 `FF` ARGB 颜色与相对关系路径；
- `逐项Jira跟踪` 保留原 `A～M` 列及全部 289 条超链接不变，在右侧新增 `N`（`11-30当前进展`）、`O`（`当前DTS已有能力与落点`）、`P`（`基于当前DTS的完善意见`）、`Q`（`建议行动与优先级`）四列，覆盖全部 144 项，同步扩展表格筛选范围与打印区域至 `A1:Q149`；
- 新增工作表 `11-30复核与完善意见`（设为默认打开页签），集中呈现 11-10→11-30 进度汇总与四梯队基于当前 DTS 功能的完善路线图，并提供直达 `逐项Jira跟踪`、`本轮复核` 及本报告的快捷链接；已通过 Apache POI 5.3.0 官方 OOXML XSD 校验（全部 13 个工作表与 `CTWorkbook` 均 `VALID`、0 错误）与 LibreOffice 导出验证。
