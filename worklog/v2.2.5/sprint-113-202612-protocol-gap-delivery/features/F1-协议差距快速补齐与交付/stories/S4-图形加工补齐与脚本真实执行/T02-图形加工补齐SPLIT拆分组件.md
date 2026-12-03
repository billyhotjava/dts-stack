# T02：图形加工补齐 SPLIT 拆分组件

- **唯一标识**：`V225-F1/S4/T02`（溯源原 `sprint-109/F1/S4/T07`）
- **原事项 / Jira**：`PG-022` / [S10DC-268](https://jira.yuzhicloud.com/browse/S10DC-268)
- **协议条款**：`2.3.2.2-6`（PDF p.6，GAP-12）
- **波次 / `STAGE1_DONE（基线 origin/v2.2.5 @ 83ef41ca3，阶段 1 源码与本机单测已完成；阶段 2–4 待执行）`

## 1. 极简无破坏实现方案（原则二，不破坏单 `TARGET` 契约）

1. **后端（`dts-platform`）**：
   - `ModelTransformPipeline.Kind` 新增 `SPLIT`，在**不改动现有单 `TARGET` dbt 产物架构**的前提下支持两种极简模式：
     - **`COLUMN_SPLIT`（列拆分）**：按分隔符将源列拆分为多列（渲染 `split_part("col", delim, idx) as target_col`）；
     - **`BRANCH_SPLIT`（条件分支拆分）**：配置 N 条互斥条件规则 + `ELSE` 分支，每条分支渲染为独立命名条件表达式，节点选择输出目标分支（预览时支持切换任意分支即时查看拆出的数据行数与样本，且不同下游模型可分别绑定不同分支条件）。
   - `ModelTransformPipelineSqlRenderer` 与 `ModelNodePreviewService` 同步支持 `SPLIT` 渲染与分支切换预览。
2. **前端嵌入**：`modelTransformPipeline.ts`、`ModelTransformPipelineEditor.tsx`、`ModelTransformPipelineNodeFields.tsx` 新增 `SPLIT`（「拆分」）简洁配置表单。

## 2. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：按分隔符拆列、条件分支拆分与切换预览准确，存量单输出模型零回归，前端构建通过。

## 2026-12-02 二轮复核差距与整改方案（基线 4f6238c41）

> **复核结论**：P1 复开（**GAP-12**，`2.3.2.2-6`）。Stage 1 已补齐 `COLUMN_SPLIT` / `BRANCH_SPLIT` 单分支输出，但管道仍强制单 `TARGET` 输出，无法在单画布内把多分支拆出的数据分别落地到多个目标表。

### 1. 已核实根因（`4f6238c41`）

- `ModelTransformPipeline.java:22,107,123-126,406-431` 强制 `SINGLE_OUTPUT_REQUIRED` 围栏，仅允许 1 个 `TARGET` 节点，同时管道编排层缺少 `SCRIPT`、`BULK_LOAD`、独立 `QUERY` 节点。

### 2. 极简解耦编排层方案（原则一 + 原则二，联动 `S4/T01`）

1. **多目标编译（Shared Staging + N Targets）**：在轻量编排层支持 `SPLIT` 多分支连接多个 `TARGET` 节点——将公共上游编译为 1 份共享暂存（staging CTE / 中间视图），再分别生成 N 个目标输出 SQL/dbt 模型，既支持多表落地又**零破坏既有单 `TARGET` 模型契约**。
2. **扩展可编排节点协同**：与 `S4/T01` 共享同一极简编排层：`SCRIPT` 按 `(scriptId, versionNo)` State-Pull 引用已发布 `DevScriptAsset`；`QUERY` 编译为受控只读 CTE；`BULK_LOAD` 引用 `dts-ingestion` 批任务契约。
3. **前端最小改动**：放开画布多 `TARGET` 连线与分支端口绑定校验，保留既有节点预览与分支切换能力。

### 3. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一验证：单画布 `SPLIT` 多分支对接 2+ 个 `TARGET` 成功编译为共享 staging + N 目标并准确落地；联同 `SCRIPT`/`QUERY`/`BULK_LOAD` 节点回归验证；既有单 `TARGET` 模型与 dbt 产物 100% 零回归。
