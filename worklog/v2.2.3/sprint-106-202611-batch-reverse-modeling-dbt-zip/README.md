# Sprint-106：批量逆向建模——离线 dbt 开发与 ZIP 导入优化

**版本**：v2.2.3
**规划日期**：2026-10-13
**状态**：DRAFT（规划完成；Q1–Q5 待用户决策，文中按推荐方案编写；待评审与容量排期）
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

| Feature | 优先级 | Task 数 | 关键依赖 | 状态 |
|---|---|---|---|---|
| [F0-规模基线与边界对齐](features/F0-规模基线与边界对齐/README.md) | P0 | 3 | S104 F12 | IN_PROGRESS（T02） |
| [F1-离线开发套件](features/F1-离线开发套件/README.md) | P0 | 3 | F0-T03 | DRAFT |
| [F2-包内语义驱动的批量配置](features/F2-包内语义驱动的批量配置/README.md) | P0 | 5 | F1-T02；S104 F12-T02 | DRAFT |
| [F3-来源批量映射与登记](features/F3-来源批量映射与登记/README.md) | P0 | 3 | F1-T01 | DRAFT |
| [F4-大规模导入性能与异步化](features/F4-大规模导入性能与异步化/README.md) | P0 | 4 | F0-T01；S104 F12-T06 | DRAFT |
| [F5-增量重导与差异审核](features/F5-增量重导与差异审核/README.md) | P1 | 3 | S104 F12-T08；F4 | DRAFT |
| [F6-导入后批量构建与发布](features/F6-导入后批量构建与发布/README.md) | P1 | 3 | F4；S105 F3、F12-T03 | DRAFT |
| [F7-集中验收与交付](features/F7-集中验收与交付/README.md) | P0 | 3 | 各 Feature | DRAFT |

合计 8 个 Feature、27 个 Task。统计：READY=0，IN_PROGRESS=1（F0-T02，样例画像已完成），DRAFT=26。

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

与 S105 §9 相同：开发与构建在 `/opt/prod/s10/v2.2.3`（分支 `v2.2.3`），部署只经 `/data/dts-stack` 正式交付配置且需用户确认；改符号前执行 `gitnexus_impact`，提交前 `gitnexus_detect_changes`；新增测试登记到 `testIncludes`；四类验收结果分别报告，未执行标 NOT_RUN。

## 10. 风险

| 风险 | 影响 | 缓解 |
|---|---|---|
| 与 S104 F12（T02/T06/T08）、S105 F4-T04 改同一批导入类 | 冲突、返工 | F0-T03 划定先后顺序；本 sprint 只在 F12-T06/T08 合入后改运行和身份相关代码 |
| 离线托管与 S105 A8"ModelSpec 唯一事实源"的关系 | 理解不一致 | 导入生成的 Revision 仍是平台唯一事实源；B2 只约束"谁可以改加工逻辑"，不引入第二事实源 |
| 放宽限额带来内存和磁盘压力 | 服务不稳定 | 限额配置化并保留上限；流式解析；暂存区配额与过期清理（F4） |
| 客户线下 dbt 写法多样（宏、Jinja、包依赖） | 大量模型被阻断 | F1 模板与规范先行；F0-T02 用客户样例统计不兼容写法；问题按根因合并输出 |
| 批量构建压垮调度 | 构建排队、失败 | F6 按依赖分层、限并发，复用现有派发，不新建调度器 |
