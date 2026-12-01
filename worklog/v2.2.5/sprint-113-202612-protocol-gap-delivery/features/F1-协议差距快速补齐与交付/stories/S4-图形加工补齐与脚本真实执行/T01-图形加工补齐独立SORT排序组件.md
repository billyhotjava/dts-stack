# T01：图形加工补齐独立 SORT 排序组件

- **唯一标识**：`V225-F1/S4/T01`（溯源原 `sprint-109/F1/S4/T11`）
- **原事项 / Jira**：`PG-026` / [S10DC-272](https://jira.yuzhicloud.com/browse/S10DC-272)
- **协议条款**：`2.3.2.2-6`（PDF p.6，GAP-12）
- **波次 / 状态**：Wave 1（低成本快赢）/ DRAFT

## 1. 极简实现方案（原则二）

1. **后端（`dts-platform`，修改前先跑 GitNexus `impact`）**：
   - `ModelTransformPipeline.Kind` 新增 `SORT`（配置 `orderBy: [{ column, direction: ASC|DESC, nulls: FIRST|LAST }]` + 可选 `limit`，透传上游字段）；
   - `ModelTransformPipelineSqlRenderer` 渲染为 `select * from <upstream> order by ... [limit N]`，无缝复用现有节点预览与 dbt 构建。
2. **前端嵌入**：`modelTransformPipeline.ts`、`ModelTransformPipelineEditor.tsx`、`ModelTransformPipelineNodeFields.tsx` 同步扩展 `SORT`（「排序」）最简配置表单。

## 2. Feature 级统一验证口径（原则三）

- 随 Feature 收口统一测试：多字段排序、NULL 位置、Limit 与节点预览准确，前端构建通过。
