# T02：图形加工补齐 SPLIT 拆分组件

- **唯一标识**：`V225-F1/S4/T02`（溯源原 `sprint-109/F1/S4/T07`）
- **原事项 / Jira**：`PG-022` / [S10DC-268](https://jira.yuzhicloud.com/browse/S10DC-268)
- **协议条款**：`2.3.2.2-6`（PDF p.6，GAP-12）
- **波次 / 状态**：Wave 2 / DRAFT（关联 **D-03**）

## 1. 极简无破坏实现方案（原则二，不破坏单 `TARGET` 契约）

1. **后端（`dts-platform`）**：
   - `ModelTransformPipeline.Kind` 新增 `SPLIT`，在**不改动现有单 `TARGET` dbt 产物架构**的前提下支持两种极简模式：
     - **`COLUMN_SPLIT`（列拆分）**：按分隔符将源列拆分为多列（渲染 `split_part("col", delim, idx) as target_col`）；
     - **`BRANCH_SPLIT`（条件分支拆分）**：配置 N 条互斥条件规则 + `ELSE` 分支，每条分支渲染为独立命名条件表达式，节点选择输出目标分支（预览时支持切换任意分支即时查看拆出的数据行数与样本，且不同下游模型可分别绑定不同分支条件）。
   - `ModelTransformPipelineSqlRenderer` 与 `ModelNodePreviewService` 同步支持 `SPLIT` 渲染与分支切换预览。
2. **前端嵌入**：`modelTransformPipeline.ts`、`ModelTransformPipelineEditor.tsx`、`ModelTransformPipelineNodeFields.tsx` 新增 `SPLIT`（「拆分」）简洁配置表单。

## 2. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：按分隔符拆列、条件分支拆分与切换预览准确，存量单输出模型零回归，前端构建通过。
