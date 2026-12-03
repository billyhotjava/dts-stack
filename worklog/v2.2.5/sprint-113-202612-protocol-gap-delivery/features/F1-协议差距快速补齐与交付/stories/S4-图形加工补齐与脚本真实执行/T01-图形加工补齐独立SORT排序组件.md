# T01：图形加工补齐独立 SORT 排序组件

- **唯一标识**：`V225-F1/S4/T01`（溯源原 `sprint-109/F1/S4/T11`）
- **原事项 / Jira**：`PG-026` / [S10DC-272](https://jira.yuzhicloud.com/browse/S10DC-272)
- **协议条款**：`2.3.2.2-6`（PDF p.6，GAP-12）
- **波次 / `STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码与本机单测已完成；阶段 2–4 待执行）`

## 1. 极简实现方案（原则二）

1. **后端（`dts-platform`，修改前先跑 GitNexus `impact`）**：
   - `ModelTransformPipeline.Kind` 新增 `SORT`（配置 `orderBy: [{ column, direction: ASC|DESC, nulls: FIRST|LAST }]` + 可选 `limit`，透传上游字段）；
   - `ModelTransformPipelineSqlRenderer` 渲染为 `select * from <upstream> order by ... [limit N]`，无缝复用现有节点预览与 dbt 构建。
2. **前端嵌入**：`modelTransformPipeline.ts`、`ModelTransformPipelineEditor.tsx`、`ModelTransformPipelineNodeFields.tsx` 同步扩展 `SORT`（「排序」）最简配置表单。

## 2. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：多字段排序、NULL 位置、Limit 与节点预览准确，前端构建通过。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

> **复核结论**：P1 复开（**GAP-12**，`2.3.2.2-6`）。`SORT` 基础节点已在 Stage 1 落地，但图形加工编排层缺失可编排节点能力，导致无法满足端到端流程组件完整性要求。

### 1. 已核实根因（`4f6238c41`）

- `ModelTransformPipeline.java:22,107,123-126,406-431` 存在单 `TARGET` 硬围栏（`SINGLE_OUTPUT_REQUIRED`），且缺少可编排的 `SCRIPT`、`BULK_LOAD` 与独立 `QUERY` 节点类型。

### 2. 极简解耦编排层方案（原则一 + 原则二，联动 `S4/T02`）

1. **`SCRIPT` 节点（State-Pull 零耦合）**：仅按 `(scriptId, versionNo)` 引用已发布的 `DevScriptAsset` 只读状态，执行时委托 `S4/T03` 沙箱执行器，不反向侵入脚本开发模块。
2. **独立 `QUERY` 节点**：渲染为受控只读 CTE（禁止 DDL/DML），支持作为图形管道中的独立查询/过滤前置节点并复用既有节点预览。
3. **`BULK_LOAD` 节点**：以声明式契约引用 `dts-ingestion` 批处理任务配置（只读任务 ID / 参数契约，不耦合采集内部实现），统一在图形画布内编排。
4. **与多目标输出联动**：配合 `S4/T02` 的“共享 staging + N 个目标产物”轻量编排编译，保持存量单 `TARGET` 模型与既有 dbt 契约 100% 兼容。

### 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一验证：`SORT` 与新增 `SCRIPT` / `QUERY` / `BULK_LOAD` 节点配置、校验、SQL/编排编译、预览与前端构建全通过，存量单输出模型零回归。
