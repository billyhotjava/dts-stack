# S4：图形加工补齐与脚本真实执行

- **归属**：[F1 协议差距快速补齐与交付](../../README.md)（消化迁移自原 `v2.2.4/sprint-109/F1/S4`）
- **编码波次**：**Wave 1（T01 排序快赢）+ Wave 2（T02 拆分 + T03 脚本真实执行）+ Wave R2-2（多目标/编排节点、脚本沙箱隔离、T04 规则匹配清洗闭环）**
- **状态**：`STAGE1_DONE`（复核基线 `3d38e596a`，2026-12-04）：代码已落地；`066c2e8b9` 已在 25.38 构建部署；R3-04 脚本沙箱与 R3-09 清洗落加工层已提交，待构建部署。阶段 4 现场验收未完成。
- **涉及协议条款**：`2.3.2.2-6`（PDF p.6，GAP-12）、`2.3.2.2-8`（PDF p.6，GAP-33）；另含 P2 范围确认项 `2.3.2.2-7`（GAP-32）

## 协议原文、GAP 与验收口径（2026-12-04 复核 `3d38e596a`）

代码状态按 `3d38e596a` 逐项核对源码。`066c2e8b9` 已在 25.38 构建部署 7 个 ARM64 镜像；其后 `c8bd2ce77`、`65a35c533`、`3691c5f58`、`3d38e596a` 尚未构建部署。“待现场验收”指阶段 4 页面或联调未执行，不代表已验收。R3 编号见 [remaining-work.md](../../../../remaining-work.md)。

### GAP-12 · `2.3.2.2-6`（★实质性，PDF p.6，平台功能）

- **协议原文**：支持以图形化方式进行数据加工处理，支持数据加工任务定义与执行，提供输入、输出、查询、转换、去重、合并、拆分、过滤、连接、统计、排序、批量加载、脚本操作等数据处理组件。
- **GAP 问题（2026-12-02，有功能缺口）**：画布只允许一个目标，缺可编排脚本、批量加载和独立查询节点。Python、Shell 缺受限执行环境。见 ModelTransformPipeline.java:22、125。
- **验收口径**：P1 按协议逐个验收 13 个组件，补可编排节点和脚本隔离，确认拆分落点。（PG-016 / PG-017 / PG-018 / PG-019 / PG-020 / PG-021 / PG-022 / PG-023 / PG-024 / PG-025 / PG-026 / PG-027 / PG-028；Jira S10DC-262 / S10DC-263 / S10DC-264 / S10DC-265 / S10DC-266 / S10DC-267 / S10DC-268 / S10DC-269 / S10DC-270 / S10DC-271 / S10DC-272 / S10DC-273 / S10DC-274）
- **代码状态**：13 类组件、`SORT`/`SPLIT`、多目标与 `SCRIPT`/`QUERY`/`BULK_LOAD` 编排节点已落地，实际写入经持久化编排运行（`ModelPipelineRunService`），已随 `066c2e8b9` 在 25.38 构建部署；Python/Shell 改由 Airflow `dts_script_sandbox` DAG 起一次性隔离容器执行（R3-04，`3691c5f58`），已提交，未在 25.38 构建部署。
- **未闭合 / 待现场**：R3-04 待 25.38 构建部署并实机执行 Python/Shell；13 个组件逐项页面验收待执行。

### GAP-33 · `2.3.2.2-8`（★实质性，PDF p.6，平台功能）

- **协议原文**：支持根据数据规则匹配对应的模型进行数据清洗。
- **GAP 问题（2026-12-02，有功能缺口）**：缺按数据规则选择对应清洗模型并执行的业务路径。
- **验收口径**：P1 接通规则匹配、模型执行和清洗结果，验收命中、不命中及失败场景。（PG-030；Jira S10DC-276）
- **代码状态**：`QualityRuleCleansingService` 规则匹配、预览、受控执行闭环已落地；清洗结果改为同事务由 `ods_*` 重建加工层表 `dwd_<名>_cleansed`，贴源表不改写（R3-09，`65a35c533`），已提交，未在 25.38 构建部署。
- **未闭合 / 待现场**：R3-09 待构建部署后验收命中、不命中与失败场景。

### GAP-32 · `2.3.2.2-7`（★实质性，PDF p.6，平台功能）

- **协议原文**：支持多数据库之间跨库数据融合加工。
- **GAP 问题（2026-12-02，待确定验收口径）**：图形模型明确限制目标库，直接融合多个数据库并落库的路径未闭合。见 ModelExecutionTargetSourceFence.java:47。
- **验收口径**：P2 确认先汇集再加工能否验收。用两种源库验证关联、落库、重跑。（PG-029；Jira S10DC-275）
- **代码状态**：跨库融合护栏 `ModelExecutionTargetSourceFence` 与“先汇集再加工”引导接入（`SuggestedIngestionActionButton`）已落地，已随 `066c2e8b9` 在 25.38 构建部署。
- **未闭合 / 待现场**：需确认“先汇集再加工”能否验收；用两种源库验证关联、落库、重跑。

## 场景与极简原则（原则二）

- `ModelTransformPipeline` 已支持 10 类算子；本 Story 补齐图形加工排序/拆分与轻量化编排层（多目标、`SCRIPT`、`BULK_LOAD`、独立 `QUERY`）、脚本真实沙箱执行及数据规则匹配清洗闭环，**保持既有单 `TARGET` 模型与 dbt 编译契约零破坏**，不引入重型 Spark/分布式计算集群。

## 本期编码 Task

| Task | 原事项 / Jira | 波次 | 协议条款 | 内容 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-图形加工补齐独立SORT排序组件.md) | `PG-026` / [S10DC-272](https://jira.yuzhicloud.com/browse/S10DC-272) | Wave 1 | `2.3.2.2-6` (p.6) | 管道补齐独立 `SORT` 排序节点，并在二轮复核联动极简编排层补齐 `SCRIPT`/`BULK_LOAD`/独立 `QUERY` 节点 | 已部署 `066c2e8b9`，待现场验收 |
| [T02](T02-图形加工补齐SPLIT拆分组件.md) | `PG-022` / [S10DC-268](https://jira.yuzhicloud.com/browse/S10DC-268) | Wave 2 | `2.3.2.2-6` (p.6) | 补齐字段拆列与条件分支拆分节点，并在二轮复核扩展多目标编译（共享暂存 + N 目标，待确认 **D-03**） | 已部署 `066c2e8b9`，待现场验收 |
| [T03](T03-脚本开发替换模拟执行为受控真实执行.md) | `PG-028` / [S10DC-274](https://jira.yuzhicloud.com/browse/S10DC-274) | Wave 2 | `2.3.2.2-6` (p.6) | 替换模拟代码为真实执行，并在二轮复核抽离 `ScriptExecutionRunner` SPI 补齐容器/非 root/无网/限额沙箱隔离（待确认 **D-05**） | R3-04 Airflow 沙箱 `3691c5f58` 已提交，待构建部署与实机执行 |
| [T04](T04-数据规则匹配清洗模型并执行闭环.md) | `PG-030` / [S10DC-276](https://jira.yuzhicloud.com/browse/S10DC-276) | Wave R2-2 | `2.3.2.2-8` (p.6) | 实现规则匹配清洗模型、预览校验、受管 ODS 事务执行与可选自动触发闭环 | R3-09 写加工层 `65a35c533` 已提交，待构建部署 |
## 保留追溯的已推进待端到端验收项

`PG-016～021`、`PG-023～025`、`PG-027`、`PG-078`、`PG-104`、`PG-120`、`PG-122`（原 `PG-030` 已于二轮复核升格为 `S4/T04` 编码项）。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

- **T01–T02（P1 复开 · GAP-12）**：`ModelTransformPipeline.java:22,107,123-126,406-431` 仍受单 `TARGET` 围栏（`SINGLE_OUTPUT_REQUIRED`）限制且缺少可编排的 `SCRIPT`、`BULK_LOAD`、独立 `QUERY` 节点；采用轻量解耦编排层（共享 staging + N 目标、State-Pull 按 `(scriptId, versionNo)` 引用已发布脚本、受控只读 CTE、引用 `dts-ingestion` 批任务契约）零破坏补齐。
- **T03（P1 复开 · GAP-12）**：`ScriptStudioService.java:296-299,350-444` 直接在 `dts-platform` 进程内通过 `ProcessBuilder` 启动 `python3`/`bash`，缺少容器/命名空间/非 root/网络/文件系统/cgroup 隔离；抽离 `ScriptExecutionRunner` SPI 接入独立沙箱容器执行器。
- **T04（P1 新增 · GAP-33）**：`GovernanceResource` 的 `auto-trigger`、`cleansing/preview`、`cleansing/execute` 与 `SqlRepairService` 均直接抛出 `UnsupportedOperationException("...暂未开放")`，既有 `DataCleansingService` 闲置且无规则绑定；新建 State-Pull 风格的 `QualityRuleCleansingService` 完成预览/执行/自动触发闭环。
- **P2 范围确认项（GAP-32）**：`PG-029` / `S10DC-275`（`2.3.2.2-7`）核验发现 `ModelExecutionTargetSourceFence.java:18-55` 对多源执行与目标源融合存在围栏限制，登记为 P2 范围确认项，确认跨源多库融合验收边界。
