# Sprint-106：批量逆向建模——离线 dbt 开发与 ZIP 导入优化

**版本**：v2.2.3
**规划日期**：2026-10-13
**状态**：IN_PROGRESS（2026-10-19：F1/F2/F4/F5/F6 主体源码已续写，现进入统一测试与缺陷修复；尚不能标为 Sprint DONE。修复后的正式镜像启动和真实页面验收仍待完成，最新证据见 [续测与启动故障排查](it/unified-test-resume-20261019.md) 与 [编码记录](it/coding-in-progress-20261019.md)）
**现场样例**：`worklog/v2.2.3/s10/v4/pjm/pjm-dbt-model.zip`（按现场需求模拟，用户确认基本满足客户要求），画像见 [PJM 样例画像](assets/PJM样例画像-20261013.md)
**类型**：Feature Enhancement（在现有 ZIP 导入链路上做规模化和离线开发闭环，不新建导入通道）
**源码基线**：`b0b3435b1`（分支 `local/v2.2.3`）
**前置**：S104 F12-T02（整包设置、来源登记）、F12-T06（持久运行与幂等）、F12-T08（重置与同包重导，含跨批次身份注册表）；S105 F4-T04（导入收敛为用户触发的向导，去掉后台同步）

## 1. 背景与目标

客户业务规模大，不可能在页面上逐张表建模；客户不允许平台直连其数据库，数据先经 API 接入落到平台 ODS。用户决定（2026-10-13）：**批量逆向建模的目标暂定为"线下编写 dbt 模型 → ZIP 导入平台"，本 sprint 优化这条链路**。此前讨论的"平台内 JSONB 画像 → 自动生成 STG 模型"方案暂不实施，相关待决问题（STG 默认口径、画像范围、JSON 路径契约等）随之作废。

目标是让实施人员可以**一次导入几百到上千个模型，并反复"线下修改 → 重新导入"**：

1. **线下有依据**：从平台导出离线开发包（已确认的 ODS 来源 `sources.yml`、工程模板、`meta.dts` 规范），线下按平台口径开发；线下校验与平台导入使用同一套规则（F1）。
2. **配置按键确认，不按模型设置**：分层、类型、粒度等模型语义写在 `meta.dts` 或目录约定里；数据域、业务过程、集市、主题域在包内只写**包内分组键**，目标环境按"包内键 → 目标对象"映射表逐键显式确认一次（PJM 包契约要求显式确认、不推断）；字段密级沿血缘带出待确认值后批量确认；支持 Excel 往返（F2）。
3. **来源一次映射**：包内几百个 `source()` 按约定自动匹配平台 ODS 资产，批量登记确认，并核对字段结构（F3）。
4. **规模可承受**：千级模型的检查、预览、应用异步执行，有进度、可刷新恢复；去掉"每次最多 200 个模型"的硬限制（F4）。
5. **重导看得清**：再次导入时按模型给出新增/修改/未变/冲突/本包未包含，逐项看 SQL 和字段差异，选择性接受（F5）。
6. **导完能落地**：按导入批次、按依赖顺序批量构建，批量提交发布审核（F6）。

## 2. 现状证据（源码 `b0b3435b1`）

| 环节 | 现状 | 对批量的影响 |
|---|---|---|
| 入口 | `ReverseModelingPage.tsx`（772 行）；向导：上传 → 检查 → 整包配置 → 来源登记 → 预览 → 结果（S104 F12） | 流程可复用 |
| 包格式 | `DbtModelArchiveInspectService`：dbt 工程 ZIP，含 `manifest.json`（可选 `catalog.json`），或只有源码的工程（`DbtSourceProjectModelPackageAdapter` 1,420 行、`SourceOnlySchemaContractReader`），或旧 `models.tsv`（`LegacyTsvModelPackageAdapter`）；统一转为 `ModelPackageContract.ModelPackage` | 线下可以不装数据库驱动，`dbt parse` 或纯源码都能导入 |
| 语义来源 | `DbtModelPackageConverter` 读取模型 `meta.dts` / `config.meta.dts`：`model_type`、`layer`、`grain`、`fact_shape`、`time_semantics`、`domain_code`、`source_refs`、`field_roles`、`dimension_*` 等；另可附 `DtsSemanticOverrideReader` 的 unique_id → 语义 JSON | 逐模型语义已有通道，但缺业务过程、集市、主题域、中文名等字段 |
| 整包设置 | `ReverseImportBatchSettings.tsx`：整包数据域、业务过程、数据集市、主题域、发布密级，各只能填一个值 | 跨多个域的大包只能拆包或逐个改 |
| 来源 | `ReverseImportSourceRegistration` → `ModelSourceInventoryDialog` 从资产目录逐个登记；预览按规划的来源绑定解析（`findSourceBindings`） | 几百张 ODS 逐个登记、逐个映射 |
| 规模限额 | `SafeZipExtractor`：ZIP 32MB、2,000 个条目、解压总量 64MB；`DbtModelArchiveInspectService.MAX_GRAPH_NODES=500`；`SourceOnlySchemaContractReader.MAX_MODELS=500`、单模型 2,000 列、总 20,000 列、schema 文件 128 个；`ModelSpecImportApplyService.MAX_SELECTED_UNIQUE_IDS=200`；单规划活动运行 50 个、128MB | 超过 500 个模型无法导入；超过 200 个要手工分批 |
| 执行方式 | 预览、应用为同步请求；`PreviewRequest` 携带整包 JSON（`modelPackage`）由前端回传，`inspectionProof` 校验 | 大包请求体大、易超时，刷新后丢失进度（S104 F12-T06 已规划持久运行） |
| 重导 | S104 F12 已设计跨批次身份键 `(tenantId, targetContextId, packageId, kind, localKey)` 与 CREATE/REUSE/UPDATE/CONFLICT 决策表（`导入重置与重复导入.md`），未实现 | 本 sprint 在其上做差异展示与选择性接受 |
| 离线素材 | `DbtSourceService.refreshOdsSources()` 已能为平台内 dbt 工程生成 `ods_sources.yml` | 可复用为离线开发包的来源文件 |
| 现场样例 | PJM 包：63 个模型（43 个业务模型 + 20 个技术节点）、1,329 列、10 张 ODS、135 个测试；线下 `dbt build`/`docs generate` 后连同 manifest、catalog 打包；`package-contract.yml` 要求目标映射"显式确认、不推断" | 写法已可导入（S104 F12 IT-01）；瓶颈在规模和映射、字段密级的确认方式 |
| 非功能预算 | S104 [F12-nfr-budget](../sprint-104-202609-modeling-contract-consistency/assests/F12-nfr-budget.md)：preview P95 ≤ 10s、导入 P95 ≤ 60s、worker 并发 2、解压 256MiB/5000 文件等，未实测 | 本 sprint F0 实测并按千级规模修订 |

## 3. 设计原则

1. **不另起导入通道**：沿用 S104 F12 向导、`ModelPackage` 中间格式、跨批次身份注册表和持久运行；本 sprint 的改动都是在这条链路上加能力或放宽限额。
2. **一个模型的事实只有一个维护方**（Q1）：离线托管的模型，加工逻辑以导入包为准，平台内只维护治理字段；需要在平台内改 SQL 时先单向"转为平台维护"。
3. **重导由用户触发**：没有后台同步、没有定时对账（与 S105 F4-T04、A8 一致）；每次重导都生成新 Revision，可追溯到包校验和。
4. **包里写的是建议，目标映射与密级由操作人确认、平台判定**：目标环境的数据域、业务过程、维度定义、集市、主题域、字段密级只能显式确认，不按名称推断（PJM `governanceMappingPolicy: EXPLICIT_OPERATOR_CONFIRMATION_NO_INFERENCE`）；包内密级只作下限建议，发布密级仍按上游最高值计算并需显式确认（权限方案 8.1 第 3 条）；导入不绕过 S105 权限轨道的任何规则。
5. **线下线上同一套规则**：离线校验工具与平台导入共用规则实现和错误码，不维护两份。

## 4. 架构决策（ADR，待评审冻结）

| 编号 | 决策 | 依据 |
|---|---|---|
| B1 | 中间格式继续使用 `ModelPackageContract.ModelPackage`；新增语义字段只扩展 `SemanticMetadata`，兼容旧包 | 复用 S104 F12 |
| B2 | 模型增加"维护方"属性：`OFFLINE_DBT`（导入创建，默认）/ `PLATFORM`；`OFFLINE_DBT` 模型在平台内只能改治理字段，"转为平台维护"单向且留审计 | Q1 推荐方案 |
| B3 | 归属类取值：包内只写包内分组键；目标环境维护"包内键 → 目标对象"映射表，逐键显式确认，不做名称推断。优先级：页面单项覆盖 > 按键映射 > 整包设置（整包设置只兜底未带键的模型）。模型语义（分层、类型等）：`meta.dts` > 目录约定规则。每个取值标明来源 | Q2 推荐方案；PJM 包契约；与 S104 F12"整包确认值优先"兼容（按键映射是更细粒度的确认值） |
| B4 | 上传后包存放在服务端暂存区，后续步骤只传 runId，不再由前端回传整包 JSON | F4-T01 |
| B5 | 检查、预览、应用都作为持久运行（S104 F12-T06）异步执行；应用按依赖拓扑分片，每片独立幂等，单片上限沿用 200，单次运行不设模型总数上限（受限额配置约束） | F4-T02/T03 |
| B6 | 重导遇到"包里少了旧模型"不自动删除，只提示"本包未包含"；需要下线时在包内 `dts_retire.yml` 显式声明，并在预览中确认 | Q4 推荐方案；与 S104 F12 决策表一致 |
| B7 | 批量提交发布按导入批次生成"发布批"，审核人可整批通过或剔除个别模型；每个模型仍各自生成发布记录，禁止自审 | Q3 推荐方案；S105 F12-T03（M2） |

## 5. Feature 总览

下表记录本轮最新工程阶段。“源码已实现”不代表正式构建、部署或验收完成；
§11 的交接快照保留历史状态，任务文档中的早期“未做”须结合最新续写记录阅读。

| Feature | 当前源码范围 | 当前阶段 |
|---|---|---|
| F0 规模基线与边界 | 四档合成包、1500 列宽表、SHA、实际跨 Sprint 边界与兼容处置 | 检查探针已运行，最终性能与实际预览/应用验收仍待完成 |
| F1 离线开发套件 | 开发包、Schema、同源校验、来源快照核对、text/json/xlsx、打包与版本标记、独立工具装配与下载 | 源码已实现；既有工具断网启动、打包与回读通过，提交追溯及完整交付待验收 |
| F2 包内语义驱动的批量配置 | 五类显式键映射、逐模型域/维度、目录默认值、中文名、密级下限、CSV、来源与批量操作 | 源码已实现，集中回归中 |
| F3 来源批量映射与登记 | 精确匹配、批量登记、字段结构核对、来源密级确认 | 沿用已实现切片，纳入集中回归 |
| F4 大规模导入性能与异步化 | 持久化检查/预览、配置快照引用、租约恢复、取消、保留期、配额、流式字段选择与分页 | 源码已实现；五档检查探针通过，真实规模预览/应用仍须验证；Spring 构造器注入已修复 |
| F5 增量重导与差异审核 | 字段/SQL 差异、三方合并、改名/下线、域/层级筛选、下游模型与目录登记的 BI/大屏 | 源码已实现，集中回归中；真实连续重导待验收 |
| F6 导入后批量构建与发布 | 500 根模型、导入批次关联、现有构建/质量/审核/发布、部分审核、看板/历史/导出 | 源码已实现并修复批次送审展示；500 实际构建、300/295 实际发布未验证 |
| F7 集中验收与交付 | 四类报告、同提交正式交付、回滚和页面验收 | NOT_RUN：正式交付需干净工作区，部署/升级/init 需用户确认 |

合计 8 个 Feature、27 个 Task。当前阶段以本表和最新验证记录为准，不将历史通过结果扩展到本轮未验证功能。

## 6. 里程碑

| 里程碑 | 内容 | 退出条件 |
|---|---|---|
| N0 基线 | F0 全部 | 200/500/1000/2000 模型合成包的实测基线；与 S104 F12、S105 F4-T04 的边界确认；Q1–Q5 决策 |
| N1 离线闭环 | F1、F2、F3 | 线下导出开发包 → 开发 → 离线校验 → 导入，分层/归属/来源不再逐个设置 |
| N2 规模 | F4 | 1,000 个模型一次导入完成，刷新可恢复，满足修订后的非功能预算 |
| N3 迭代 | F5、F6 | 修改 50 个模型后重导，只出现 50 个 UPDATE；按批次构建并提交发布 |
| N4 验收 | F7 | 四类报告分别出结论 |

N0/N1 为硬承诺；N2 以后按容量顺延。

## 7. 待用户决策

**决策记录（2026-10-18，用户确认）**：Q1 = A（离线托管模型平台内不能改 SQL，需先单向转为平台维护）；Q2 = A（按包内键逐键显式确认，同名也不自动选中，去掉现有按编码/名称的自动匹配）；Q3 = A（按批提交、按批审核，可剔除个别模型）；Q4 = A（缺失模型只提示，`dts_retire.yml` 显式声明才下线）。Q5（同日，用户确认按建议）：默认限额按单包约 2,000 个 dbt 模型设定（graph-nodes 8,000、columns 150,000、manifest 128 MiB、package 64 MiB 等，见 `assets/规模基线-20261018.md`），后端可用堆 ≥ 4 GiB；预览、应用耗时目标保持方案 A，待 F7 在数据库环境实测。

| 编号 | 问题 | 推荐方案 | 备选 | 影响 |
|---|---|---|---|---|
| Q1 | 离线导入的模型能否在平台内直接改 SQL | **A：不能**。平台内只改治理字段（中文名、归属、负责人、密级确认）；要在平台改 SQL 先"转为平台维护"（单向） | B：可以改，下次重导按冲突处理，人工合并 | B2；F2-T04、F5-T02 |
| Q2 | 数据域、业务过程、集市、主题域如何确定 | **A：包内写分组键，目标环境按键映射、逐键显式确认**；单项覆盖 > 按键映射 > 整包设置 | B：只用整包设置 + 单项覆盖（现状） | B3；F2-T01 |
| Q3 | 发布审核能否按批次进行 | **A：可以按批提交、按批审核，可剔除个别模型**；每个模型仍有独立发布记录 | B：逐个模型审核 | B7；F6-T02 |
| Q4 | 重导时包中缺少的旧模型如何处理 | **A：不自动删除，提示"本包未包含"**；用 `dts_retire.yml` 显式声明下线 | B：按"包即全集"自动下线（需确认） | B6；F5-T03 |
| Q5 | 规模目标 | **A：单包 2,000 个模型、50,000 个字段；1,000 个模型的预览 ≤ 2 分钟，应用 ≤ 10 分钟（异步）**；F0 实测后修订 | B：按客户实际规模另定 | F0-T01、F4、F7-T01 |

## 8. 范围边界

**包含**：`dts-platform` 建模导入（`service/modeling/imports/**`）、来源登记、批量构建与发布入口；`dts-platform-webapp` 逆向建模页面；离线开发包导出与离线校验工具；Liquibase 前向 changeSet。

**不包含**：
- S104 F12 的分析卡片、查询数据集、大屏导入（T03–T05）；本 sprint 只处理纯模型 ZIP。
- 平台内自动生成 STG 模型、JSONB 结构画像、AI 语义建议（另行规划）。
- 平台直连客户数据库；替换 dbt 引擎；导入任意脚本或插件。
- 权限规则本身（S105 权限轨道）；修改 `imgversion.conf`；在 `/data/dts-stack` 直接改文件或任何容器内补丁。

## 9. 交付与验证约束

与 S105 §9 相同：开发与构建在 `/opt/prod/s10/v2.2.3`（分支 `v2.2.3`），部署只经 `/data/dts-stack` 正式交付配置且需用户确认；改符号前执行 `gitnexus_impact`，提交前 `gitnexus_detect_changes`；新增测试无需登记（S105 F8-T05 起 `testIncludes` 已编译全部测试，只有 `src/test/test-compile-exemptions.txt` 中的豁免项除外）；四类验收结果分别报告，未执行标 NOT_RUN。

## 10. 风险

| 风险 | 影响 | 缓解 |
|---|---|---|
| 与 S104 F12（T02/T06/T08）、S105 F4-T04 改同一批导入类 | 冲突、返工 | F0-T03 划定先后顺序；本 sprint 只在 F12-T06/T08 合入后改运行和身份相关代码 |
| 离线托管与 S105 A8"ModelSpec 唯一事实源"的关系 | 理解不一致 | 导入生成的 Revision 仍是平台唯一事实源；B2 只约束"谁可以改加工逻辑"，不引入第二事实源 |
| 放宽限额带来内存和磁盘压力 | 服务不稳定 | 限额配置化并保留上限；流式解析；暂存区配额与过期清理（F4） |
| 客户线下 dbt 写法多样（宏、Jinja、包依赖） | 大量模型被阻断 | F1 模板与规范先行；F0-T02 用客户样例统计不兼容写法；问题按根因合并输出 |
| 批量构建压垮调度 | 构建排队、失败 | F6 按依赖分层、限并发，复用现有派发，不新建调度器 |

## 11. 实现现状与交接（2026-10-19）

以下逐 Task 表为本轮续写前的交接快照。已续写的源码、待验证事项及跨 Sprint 边界，
以 [最新编码记录](it/coding-in-progress-20261019.md)、
[实际实现边界](assets/实际实现与跨Sprint边界-20261019.md) 为准；本轮尚不标 DONE。

本节是后续编码的入口：先读 §11.1–§11.5，再按 §11.6 的顺序取任务；每个 Task 文档末尾的“交接：剩余工作”给出具体做法。各 Task 的“实际结果”按切片记录了每次提交的设计、测试和偏差，是事实依据。

### 11.1 逐 Task 状态

“DONE（代码）”指代码与自动化测试完成、已推送；正式交付包与镜像、容器部署、真实页面均为 NOT_RUN，统一在 F7 执行；单独前端构建的切片结果见实现记录。

| Task | 状态 | 一句话说明 |
|---|---|---|
| F0-T01 合成大包与规模实测 | IN_PROGRESS | 检查环节四档基线完成（`assets/规模基线-20261018.md`）；预览、应用、宽表档需数据库环境，并入 F7-T01 |
| F0-T02 客户写法画像 | IN_PROGRESS | PJM 画像完成；平台侧逐项核实未做；已发现 `eqp_parse_date` 类宏被读表核验拒绝（见 F1-T03 切片 21） |
| F0-T03 与 S104 F12、S105 F4 的边界 | DRAFT | 本 sprint 实际自建了预览作业、改名身份迁移等，需要按实际实现回写边界表，并请相关负责人确认 |
| F1-T01 离线开发包导出 | DONE（代码） | 导出、页面入口、过期核对；首版取来源的缺陷已在 `48d455f6a` 修正；DoD 中的 `dbt parse`、`dbt build` 需真实环境验证 |
| F1-T02 meta.dts 规范与 Schema | DONE（代码） | dbt 内嵌补全、来源/列级定义、离线关联及 schemaVersion 已实现；VS Code 实测随 F7 |
| F1-T03 离线校验工具 | IN_PROGRESS | 规则同源、镜像命令、校验后打包、清单核对与根因输出已实现；独立分发、版本提示和规模验收待补 |
| F2-T01 包内分组键与映射表 | IN_PROGRESS | 四类键（数据域、业务过程、集市、主题域）按键确认与记忆完成；valueSource 已实现；维度定义映射、displayName、classificationFloor 待补 |
| F2-T02 目录与命名约定 | IN_PROGRESS | 规则引擎及配置表逐模型规则编号已实现；classificationFloor 待补（默认模板已核对） |
| F2-T03 表格往返 | IN_PROGRESS | 三类 CSV、版本校验、上传差异确认已实现；真实页面验收待执行 |
| F2-T04 来源展示与维护边界 | IN_PROGRESS | 来源标注、按来源筛选、跨页批量设置/恢复及逐列密级继承已实现；字段类型/可空性维护拦截已补齐；数据域来源操作及真实验收待补 |
| F2-T05 字段密级批量确认 | IN_PROGRESS | 来源最高封存值、字段 CSV、六类分组与直接确认已实现；包密级下限、人员规则核验与真实验收待补；非列级血缘 |
| F3-T01 来源命名约定与自动匹配 | DONE（代码） | asset_key 精确匹配、命名空间加表名约定匹配、根因合并、映射表 CSV |
| F3-T02 批量登记确认来源 | DONE（代码） | 服务端批量登记接口与页面四组计数 |
| F3-T03 来源字段结构核对 | DONE（代码） | 预览中缺列阻断、类型警告、技术字段表跳过；开发包导出日期提示未做（价值低） |
| F4-T01 服务端包暂存 | DONE（代码） | 预览按暂存包 id；应用与 SQL 对比读运行内保存的计划与载荷；DoD“请求体 <10KB”未满足，见该 Task 交接 |
| F4-T02 异步化与恢复 | DONE（代码） | 预览后台作业、应用后台执行、取消、恢复、同规划单应用；检查仍同步（实测 7.7 秒） |
| F4-T03 按拓扑分片应用 | DONE（代码） | 现有逐候选事务即满足；新增取消与结果导出 |
| F4-T04 限额、流式解析、大列表 | IN_PROGRESS | 限额配置化、Q5 默认值、分页筛选完成；manifest 流式解析未做 |
| F5-T01 重导差异 | IN_PROGRESS | 摘要、SQL 对比、下游模型和数据域/分层组合筛选已实现；非模型下游资产待补；SQL 查询已在 PostgreSQL 实测 |
| F5-T02 选择性接受与冲突 | DONE（代码） | 治理字段逐字段三方合并、平台维护模型覆盖确认与审计 |
| F5-T03 改名与下线 | DONE（代码） | `dts_retire.yml` 下线；改名身份迁移（含 `previousKeys`） |
| F6-T01 按批次批量构建 | IN_PROGRESS | 结果页一键进入现有批量构建；构建尝试记录导入运行 id 待 S105 F3 |
| F6-T02 批次发布与审核 | DRAFT | 依赖 S105 F3、F12-T03（均 DRAFT），需用户决定是否先在现有结构上实现 |
| F6-T03 批次看板 | DRAFT | 同上，并依赖 F6-T01 的运行 id |
| F7-T01/T02/T03 验收 | NOT_RUN | 需正式构建，部署需用户确认 |

### 11.2 代码地图

后端（`source/dts-platform/src/main/java/com/yuzhi/dts/platform/`）：

| 能力 | 主要类 | 接口 |
|---|---|---|
| 限额 | `service/modeling/imports/ModelImportLimits`、`ModelImportLimitsProperties`；`config/application.yml` 中 `dts.modeling.import.limits.*` | — |
| 包暂存 | `imports/preview/ModelSpecImportStagedPackageRepository`、`ModelSpecImportPackageStaging` | 检查响应带 `stagedPackageId`，预览请求只带 id |
| 检查与转换 | `imports/converter/DbtModelArchiveInspectService`、`DbtModelPackageConverter`（`meta.dts`）、`PackageConventionRules`（`dts_project.yml`）、`PackageRetirementReader`（`dts_retire.yml`） | `POST /api/modeling/model-spec-imports/dbt/archive/inspect` |
| 预览 | `imports/preview/ModelSpecImportPreviewService`（`evaluateItem` 为逐模型核心）、`ModelImportSourceColumnCheck`、`ModelSpecImportChangeSummary`；重置与下线 `imports/reset/ModelSpecImportResetService` | `POST .../dbt/preview`（同步）、`POST/GET .../dbt/preview-jobs[/{jobId}[/cancel]]`（后台作业）、`GET .../{runId}/sql` |
| 预览作业 | `imports/preview/ModelSpecImportPreviewJobService`、`ModelSpecImportPreviewProgress`；`config/ModelImportPreviewExecutorConfiguration` | 同上 |
| 对账 | `imports/reconciliation/ModelSpecImportThreeWayReconciler`（治理字段三方合并）、`ModelSpecImportReconciliationContract` | — |
| 应用 | `imports/apply/ModelSpecImportApplyService`（`runCandidates` 逐候选）、`ModelSpecImportCandidateTransactionWorker`、`ModelSpecImportApplyPreflightService`、`ModelImportIdentityReassociation`（改名）；`config/ModelImportExecutorConfiguration` | `POST .../dbt/apply`、`GET .../{runId}/apply`、`POST .../{runId}/apply/cancel`、`POST .../{runId}/retry` |
| 按键映射 | `imports/preview/ModelSpecImportKeyMappingRepository`、`ModelSpecImportKeyMappingService` | `GET .../key-mappings` |
| 来源 | `imports/sources/ModelImportSourceCandidateService`；`modeling/warehouse/WarehousePlanSourceBatchRegistrationService` | `POST .../source-candidates`；`POST /api/modeling/warehouse-plans/{id}/baseline/sources/batch-register` |
| 离线开发包 | `imports/kit/ModelImportOfflineKitService` | `GET .../offline-kit`、`POST .../offline-kit/freshness` |
| 离线检查 | `imports/check/ModelPackageOfflineCheck`（含 `main`）；镜像命令 `builds/dts-platform/dts-model-check` | — |
| 维护边界 | `modeling/ModelImplementationMaintenanceService`；拦截点 `ModelLifecycleResource`、`DbtImplementationDraftResource`、`ModelAuthoringDraftService.commit`、`ModelSpecResource` | `POST /api/modeling/model-specs/{id}/implementation/maintenance/transfer-to-platform`（`ModelLifecycleResource`） |
| 读表核验 | `modeling/ModelingSqlReadSetGuard`（建模专用 15 秒解析预算） | — |

前端（`source/dts-platform-webapp/src/`）：页面 `pages/data-modeling/prototype/ReverseModelingPage.tsx`（向导、预览表、结果页）与 `ReverseModelingInspectionSteps.tsx`（确认步骤）；新增组件均为 `ReverseImport*.tsx`；纯逻辑在 `prototype/services/`（`importSourceMapping*`、`importPreviewJob`、`importResultExport`、`sqlLineDiff`）和 `ReverseImportSpreadsheet.ts`、`ReverseImportChangeSummary.ts`；接口在 `api/modelSpecImportApi.ts`、`api/warehousePlanApi.ts`。

数据库（Liquibase，前向）：`20261018_01`（暂存包）、`_02`（键映射）、`_03`（运行项变更摘要）、`_04`（实现维护方）、`_05`（预览作业表、应用尝试取消标记）。

其他：用户文档 `docs/user-guide/dbt-offline-package.md`；Schema `resources/modeling/dts-meta-v1|dts-project-v1|dts-retire-v1|dts-model-package-v1.schema.json`；合成包生成器 `tools/model-import/synthesize_dbt_package.py`；规模探针 `ModelImportScaleProbe`、离线检查探针 `ModelPackageOfflineCheckProbe`（测试目录，需显式 `-Dtest=` 运行）。

### 11.3 与原设计的偏差（ADR 修订，待评审确认）

| 原决策 | 实际 | 原因 |
|---|---|---|
| B4 各步骤只传 runId | 预览只传暂存包 id 与选择；应用、SQL 对比读预览运行内冻结的计划与载荷 | 应用本来就以预览冻结的计划为准；选择列表随规模增长，2,000 个模型约 80KB，未达到“<10KB” |
| B5 检查、预览、应用接入 S104 F12-T06 持久运行 | F12-T06 未实现。预览用独立的后台作业表（只存状态与进度），应用沿用应用尝试的租约；检查仍同步 | 预览结果本身已持久化为预览运行，作业只跟踪执行；检查在 2,000 个模型时 7.7 秒（本机） |
| B5 应用按 200 一片 | 逐候选事务、按拓扑顺序、可续跑，不另分片 | 粒度更细，既有能力已满足失败隔离与续跑 |
| S104 F12 改名迁移有效键 | 已在本 sprint 实现（F5-T03），按实现表当前行迁移 | 原来改名一律阻断；未引入 F12 设计中的独立身份注册表 |
| Q2 按键确认 | 去掉了原有按编码/名称自动匹配数据域的逻辑 | Q2 = A |
| F2-T03 Excel | 改为带 BOM 的 CSV | 前端 `xlsx` 0.18.5 有已知漏洞，项目已有 `papaparse` |
| F1-T03 可执行 JAR 随开发包分发 | 平台镜像内命令 `dts-model-check`，复用平台 jar；独立分发未做 | 不改构建流水线；独立分发需用户决定 |
| — | 读表核验对建模 SQL 的解析超时由 2 秒放宽到 15 秒（只限建模路径） | 用户确认；大型 STG SQL 本机 0.6 秒，余量不足 |

### 11.4 开发与验证约定（本 sprint 实践）

- **开发与推送（2026-10-19 更新）**：以用户 AGENTS.md 为准，仅在远程鲲鹏 root@116.204.84.99 的 /opt/prod/s10/v2.2.3、v2.2.3 分支开发、检查、提交与推送；本机同名目录不能替代。正式构建前检查干净工作区和 SHA。/data/dts-stack 只走正式交付发布，部署、升级或 init 前需用户确认。
- **GitNexus（2026-10-19 更新）**：编辑已有符号前执行 impact，HIGH/CRITICAL 先报告影响范围；提交前 detect_changes。当前通过官方 MCP SDK 在工具容器中调用，证据保存于 /tmp/s106-gitnexus-evidence；索引过期先刷新，刷新关闭自动改写 AGENTS.md/技能文件。查询无结果时人工核查调用入口，不能解释为未使用。
- **后端测试**：在 `source/` 下 `mvn -o -B -pl dts-platform -Dtest=… -Dsurefire.failIfNoSpecifiedTests=false -Dspotless.skip=true -Dmodernizer.skip=true test`。本机 Testcontainers 1.20.6 与 Docker 29 不兼容，`*IT` 无法运行。需要真实 SQL 的测试写成 `*DbTest`，用 `@EnabledIfSystemProperty(named = "jobs.db.url")` 默认跳过；验证时起一次性容器：`docker run -d --rm --name s106-x -p 127.0.0.1:<端口>:5432 -e POSTGRES_PASSWORD=x postgres:18.4`，加 `-Djobs.db.url=jdbc:postgresql://127.0.0.1:<端口>/postgres -Djobs.db.user=postgres -Djobs.db.password=x`，用完 `docker stop`（结束前用 `docker ps --filter name=s106-` 确认没有遗留）。表结构尽量直接取自 changeset（参考 `ModelSpecImportPreviewJobServiceDbTest`）。
- **前端测试**：在 `source/dts-platform-webapp` 下 `npx tsc --noEmit -p .`、`npx vitest run src/pages/data-modeling/prototype/Reverse* src/pages/data-modeling/prototype/services/import* src/api/modelSpecImportApi.staging.test.ts`、`npx biome check <文件>`。渲染组件的测试需 `// @vitest-environment jsdom`，并按现有测试补 `window.matchMedia`；项目没有 `@testing-library`，用 `createRoot` + `act`。
- **前端约束**：向导步骤模块（`ReverseModelingInspectionSteps.tsx` 及其引入的组件）只能从 `api/*` 引入类型；需要调用接口的新组件在 `useEffect` 里 `import("@/api/...")` 按需加载，否则非 jsdom 测试会因 `localStorage` 无法加载（参见 `ReverseImportKitFreshness.tsx`）。
- **兼容模式**：给记录类型加字段时提供兼容构造函数；包内 JSON 的新字段用 `@JsonInclude(NON_NULL/NON_EMPTY)`，保证旧包校验和不变；包与 Schema 的字段由 `DtsMetaSchemaConsistencyTest` 双向约束，改 `SemanticMetadata`、`SourceNode` 等必须同步 `resources/modeling/*.schema.json`。Web 切片测试不加载服务 Bean，资源和过滤器中的新依赖用 `@Autowired(required = false)` 或 `ObjectProvider`。
- **库中取值**：凡按数据库字符串过滤的代码，测试数据必须取自写入端的真实取值（例如来源类型存的是 `CATALOG_TABLE`，`locator.assetId` 是目录表 id）；F1-T01 首版因此在真实环境导出空包。

### 11.5 已知问题与基线失败

- 2026-10-19 接手后的 9 项 review 缺陷已完成代码修复与自动化验证：维护方转换竞争、同规划并发登记、应用/预览队列租约、来源缺列误判、CSV 歧义/解析错误、轮询重试和恢复后重新预览。详见 [修复记录](it/review-fixes-20261019.md)。历史运行缺少完整恢复配置时须重新选择原 ZIP；F7 仍为 NOT_RUN。

- 基线即失败、与本 sprint 无关：`DbtImplementationDraftServiceSecurityTest`（5 项）；`WarehousePlanResourceTest` 等部分 `*ResourceTest`（Web 切片缺 `DbtImplementationDraftRejectionAudit`）；`ModelBuildIntentResourceTest`（权限表达式）；`ModelAuthoringMigrationServiceTest.springSelectsTheProductionConstructor`；前端 `AdvancedDbtWorkspace.test.tsx`（2 项）、`prototypeReplacement.source-contract`（2 项）、`services/` 下 `indicatorDefinitionBindingService`、`modelWorkbenchBusinessProcess`、`planningContextPolicyService` 三个测试文件。
- 重导的 findDownstreamModels、findCurrentModelSql 已在临时 PostgreSQL 17.6 验证：4 项通过，无跳过，覆盖当前产物身份、租户隔离、重置、下游生命周期与 201 条边界。仅使用变更集列类型投影，不替代完整迁移；见 it/reimport-query-db-20261019.md。
- `ModelSourceInventoryDialog` 只读第一页（200 条）来源后整体保存，规划来源超过 200 个时保存会被服务端拒绝（不会误删）；批量登记不受影响，未修改。
- 预览后台作业的请求只在内存中，服务重启后作业判为中断，需要重新预览。
- 平台构建的读表核验会拒绝调用含正则、日期转换的自定义宏的 STG（如 PJM 早期包的 `stg_eqp__node_plan`），是否放宽白名单待 F0-T02 判断。

### 11.6 剩余工作（建议顺序）

| 顺序 | 工作 | 所属 | 前置 / 备注 |
|---|---|---|---|
| 1 | 正式构建、部署与页面验收，回归本 sprint 全部切片 | F7-T03 | 用户构建；部署需用户确认；changeset `20261018_01–05` 首次在真实库执行 |
| 2 | 规模压测（预览、应用、作业、取消、重启） | F7-T01（含 F0-T01 剩余） | 依赖 1 |
| 3 | 已实现来源标注、来源筛选及跨页批量操作；补数据域来源操作与 Chrome 95 验收（类型/可空性维护拦截已补齐） | F2-T04 | 见 it/field-inheritance-20261019.md |
| 4 | 三类工作表、六类分组与直接字段密级确认已实现；补包密级下限、人员规则核验及真实验收 | F2-T03、F2-T05 | 见 it/worksheets-20261019.md |
| 5 | 维度定义键映射、displayName、classificationFloor（valueSource 已实现） | F2-T01 | 改 `SemanticMetadata` 需同步 Schema |
| 6 | 配置表已显示规则编号；补 classificationFloor（默认模板已核对） | F2-T02 | 与 F2-T01 联动 |
| 7 | 校验后打包、清单核对与根因输出已实现；补字段声明比对、版本提示与规模验收 | F1-T03 | 见 it/offline-pack-20261019.md；独立分发待决定 |
| 8 | dbt schema.yml 内嵌补全、离线关联和规范版本已实现；补 IDE 实测 | F1-T02 | 源码测试完成，见 it/offline-schema-20261019.md |
| 9 | manifest 流式解析 | F4-T04 | 以 F7-T01 内存数据决定是否必要 |
| 10 | 写法画像平台侧核实、宏白名单结论 | F0-T02 | 结论可能影响 `ModelingSafeMacroLibrary` |
| 11 | 边界表按实际实现回写并确认 | F0-T03 | 需 S104/S105 负责人 |
| 12 | 构建尝试记录导入运行 id、批次发布与审核、批次看板 | F6-T01/T02/T03 | 依赖 S105 F3、F12-T03 或用户决定 |
| 13 | 端到端走查 | F7-T02 | 依赖 1 及主要功能 |

### 11.7 待用户或外部决定

1. 离线检查工具是否需要独立分发给线下开发人员（需改 `builds/dts-build.sh` 与交付清单）。
2. F6-T02、F6-T03 是等待 S105 F3、F12-T03，还是在现有发布单结构上先实现。
3. 读表核验是否放宽 PJM 类日期解析宏（F0-T02 给出依据后决定）。
4. ADR 修订（§11.3）是否确认。


### 11.8 代码复审与修复（2026-10-19 下午）

复审范围 `9027d4119..920478d8d`（Codex 实现与修复，共 29 个提交）。以下 9 项已核实并修复，每项都有先失败后通过的回归测试：

| 问题 | 修复 |
|---|---|
| 交付包缺 `builds/lib/`，包内 `dts-build.sh` 一启动就退出 | `--pack` 复制 `builds/lib/dts-model-checker.sh`；`test_dts_build_pack_contents.sh` 断言包内文件 |
| 导入批次视图按模型取任意来源的最近构建，其他批次或手工发布的失败会算到本批次 | 只取 `pipeline_run.import_run_id` 等于本批次的构建 |
| 后台预览把整个暂存包写进 `input_json`，受单作业 80 MiB 和租户 512 MiB 限制 | 只保存暂存包 id，由后台线程以发起人身份重新加载，并复核检查凭证 |
| 离线快照排除任意一级名为 `logs` 的目录，`models/logs/` 会丢失 | 仍排除工程中各处的 `logs/` 运行输出，但 dbt 资源目录（`models/`、`seeds/`、`snapshots/`、`macros/`、`tests/`、`analyses/`）下的 `logs/` 保留 |
| 开发包核对超过 199 条时追加 ERROR，纯警告也会导致退出码 1、`--pack` 失败 | 检查所有来源，只截断列表；截断提示的级别取被隐藏项中的最高级别 |
| 维度定义加载失败（403 或超过上限）时，整个导入向导上下文加载失败 | 改为降级成空列表 |
| 应用导入的租约由调度器无条件续期，后台线程卡死时规划一直显示繁忙 | 新增续租上限 `dts.modeling.import.apply-max-lease-renewal`（默认 PT4H），超过后交给租约过期恢复处理 |
| 可恢复作业在执行器里排队时没有续租，120 秒后被重复提交 | 排队期间续租；执行器满时拒收的作业仍交给扫描重试 |
| 原始 dbt SQL 含 `config`、`ref`、`{% %}` 时解析失败被静默跳过，缺失来源列不会被拦截 | 解析前先把 Jinja 还原为普通 SQL；所有文本都无法解析时回退到保守的标识符扫描 |

构建方面：
- 鲲鹏构建机（Docker 1.39，旧版构建器）上，升级基础镜像自带的 `tzdata` 时 debconf 失败，dts-platform 镜像无法构建。运行阶段已改为 `apt-get install --no-upgrade`，在鲲鹏上用临时构建验证过：旧写法失败，新写法通过。
- `builds/dts-admin`、`builds/dts-ingestion` 的 Dockerfile 写法相同，下次不走缓存重建时会遇到同样的问题，尚未修改。

`ModelImportBatchDeliveryDbTest` 两个用例超时，是因为造数据逐行插入并为每个模型新建 mock，已改为批量插入、共用一个 mock，用时从 18 秒降到约 3 秒。

已核实、不属于缺陷的两项：
- 不是计划维护者的审核人无法使用导入批次：与现有 `authorizeRead` 的规则一致。
- 可空性的 `null` 与 `false` 被判为不同：前端只在用户显式勾选时才改动可空性，实际不会触发误拦。

未处理的设计和可维护性问题（未逐条核实，按需排期）：
- 离线检查工具的 zip 每次构建都写入当前时间，同一提交产物的校验和不一致。
- 正式构建时拿不到 `git.properties`，工具版本比对实际只比较了版本号。
- 统计并发上限时，计入了重启前遗留的内存作业。
- 首次三方合并时 `domainId` 没有基线，会产生一次虚假冲突。
- 批次读取存在 N+1 查询。
- 导入批次逻辑通过可选注入分散到通用发布路径中。
- 心跳续租与过期清理共用同一个单线程调度器。
- `inspectArchive` 每次请求都 `new` 一个本应注入的组件。
- 冻结配置时把暂存包完整解析了一遍。
- 检查轮询遇到瞬时错误后，忙碌状态会错乱。

### 11.9 导入后报错与构建前读表核验（2026-10-19 傍晚）

**导入 EQP 包后预览报错**
- 现象：导入 `eqp-dbt-model-20261019-integrated.zip` 后，后台预览报 `dbt archive inspection proof is invalid`。
- 原因：§11.8 改为"预览作业只保存暂存包 id"后，提交时写入 `input_json` 的 `"package": null`，在后台读回时被 Jackson 转成 `NullNode`（不是 Java `null`），于是没有重新加载暂存包。
- 修复：`b40f0e9d6`，判断条件同时识别 `NullNode`，并新增真实 JSON 往返测试 `ModelImportBackgroundPreviewRoundTripTest`。

**构建前读表核验的误判**
- 现象：离线检查对 EQP 报 4 项、PJM 报 10 项 `MODELING_SOURCE_READ_SET_UNVERIFIABLE`。这些校验函数和宏库平台构建也会调用，因此平台构建同样会受影响。
- 修复（`4948fbfbb`）：
  1. **带长度或精度的类型转换**：如 `cast(null as varchar(500))`、`numeric(18,2)`。解析器把长度写进类型名，导致类型名校验失败。现在只在建模路径上剥离 1～2 个纯整数参数，再按原白名单检查基础类型；质量规则不变。
  2. **同一宏文件中的其他宏**：模型的作用域按宏收集依赖，却按整个文件提交内容。例如 `eqp_parse_date.sql` 里的 `eqp_parse_ratio` 调用了作用域外的 `parse_numeric_safe`，导致整个宏库被拒。现在这类宏只标记为"不完整"，形式检查照常；模型真正调用它时仍然拒绝。
- 结果（离线检查 ERROR 数）：EQP 4 → 0，PJM 10 → 0，Finance（20261018 包）17 → 3。

**Finance 剩余 3 项，尚未处理**
- 2 项是 `substring(x from 1 for 4)` 写法的解析误判。`substring` 本身在白名单内，可以按同类误判修复。
- 1 项使用了 `split_part`，它不在建模函数白名单中，是否加入需要另行决定。

**回归测试**：读表核验、SQL 范围校验的调用方以及导入相关套件，共 585 项。失败 5 项，均为 §11.5 中已记录的基线失败 `DbtImplementationDraftServiceSecurityTest`，未引入新的失败。

**尚未执行**：正式构建、部署和页面验收。
