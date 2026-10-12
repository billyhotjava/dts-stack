# F7：API 资源收敛与前端契约生成

**优先级**：P2；**状态**：DRAFT；**阶段**：M2–M3
**修订**：2026-10-12（第 2 版：纳入 F15 已实现接口与 tbd 阶段 5）；**源码基线**：`c9377b342`；**负责人/容量**：待安排

## 1. 目标

- **API 收敛**：建模 REST 从 38 个 Resource、213 个映射，收敛为约 5 组面向资源的接口。旧端点经 facade 转发并统计调用量，调用量为零后删除。
- **契约生成**：前端类型由后端 OpenAPI 生成（`dts-platform` 已引入 springdoc/openapi 依赖），替代手写的 `modelSpecV2Contract.ts`（1,089 行）。目前 Java 契约、JSON Schema、TS 镜像三处并存，改为一处定义、两处生成。
- **前端结构转正**：`pages/data-modeling/prototype` 转为正式目录；表单按 `kind` 由 schema 驱动，减少按类型分支的手写组件。

## 2. 目标资源（以 T01 评审为准）

| 资源 | 主要操作 | 替代的现有 Resource（示例） |
|---|---|---|
| `/api/modeling/model-specs` | 列表（有界摘要）、详情、创建、更新草稿、提交 Revision、归档 | `ModelSpecResource`、`ModelAuthoringDraftResource`、`ModelDraftOperationResource`、`ModelDefinitionInputsResource`、`ModelFieldSourceResource`… |
| `/api/modeling/model-specs/{id}/revisions` | 版本历史、版本 diff、编译预览（只读 dbt 产物） | `ModelRepresentationResource`、`ModelPhysicalPreviewResource`… |
| `/api/modeling/checks` | 按模型或 Plan 查询 Checks；策略配置 | `ModelInputInspectionResource`、阶段门禁接口… |
| 构建（M2） | F15 已实现的 `build-status`/`build-workspace`、构建命令与恢复（F14） | `ModelBuildIntentResource`、`ModelMaterializationPlanResource`、`ModelDeliveryStatusResource` 中的构建部分… |
| 版本发布（M6a） | 现有 `/api/modeling/plans/{planId}/release-candidates` 下的发布单接口（F13 C15），收窄后只保留发布相关操作 | `ModelPublicationIntentResource`、`ModelReleaseCandidateResource` 中的构建部分… |
| 部署与运行（M6b） | F15 已实现的运维中心部署、启用、立即运行接口，保持不变 | — |

维度（`DimensionModelResource`）、标准、词根、术语、模板、导入保留各自的资源，但按同一规范整理（分页、错误结构、If-Match、Idempotency-Key）。

**原则**：F15、F13、F14 已经新增或冻结的接口（`build-status`、`build-workspace`、`build-target`、部署与启用命令、立即检查命令等）是目标资源的既有组成部分，本 Feature 不重新设计，只把其他旧接口向它们收敛。

## 3. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-目标资源设计与API规范.md) | 目标资源与 API 规范 | 设计 / 前后端 | F1-T01、F3-T01 | M | DRAFT |
| [T02](T02-旧端点Facade与调用量统计.md) | 旧端点 facade 与调用量统计 | 开发 / 后端 | T01 | M | DRAFT |
| [T03](T03-OpenAPI生成前端类型替代手写契约.md) | OpenAPI → TS 类型生成 | 开发 / 前后端 | T01 | M | DRAFT |
| [T04](T04-前端目录转正与schema驱动表单.md) | 前端目录转正与 schema 驱动表单 | 开发 / 前端 | T03、F4-T01 | L | DRAFT |
| [T05](T05-旧端点与前端旧调用删除.md) | 删除旧端点与旧调用 | 清理 / 前后端 | T02 调用量为 0 | M | DRAFT |

## 4. 完成标准

- [ ] 建模 Resource ≤ 12 个，映射 ≤ 80 个（F0-T01 度量）。
- [ ] `modelSpecV2Contract.ts` 删除或只剩对生成类型的再导出。
- [ ] 前端 `prototype` 目录不再存在。

## 5. 当前状态

NOT_RUN。
