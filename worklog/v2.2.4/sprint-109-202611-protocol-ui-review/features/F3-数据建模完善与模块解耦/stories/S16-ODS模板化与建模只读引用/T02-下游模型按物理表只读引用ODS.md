# T02：下游模型按物理表只读引用ODS

归属：[F3](../../README.md) / [S16](README.md)；唯一引用：`F3/S16/T02`。
类型：编译、预检与旧逻辑清理；优先级：P1；状态：DRAFT；负责人/估算：待确认。

## 目标与范围

下游模型对 ODS 的引用改为只读引用默认数据湖中的物理表；构建和跑数前只读检查表和字段；跑数前的数据检查改为按物理表查接入记录。删除 ODS 构建、归属、认领、有损改表和接入自动跟随相关逻辑。

## 输入与设计依据

输入依赖：[F3/S16/T01](T01-模型包ODS定义导入为接入模板.md)、[F2/S12/T01](../../../F2-数据集成完善与稳定性治理/stories/S12-接入独立与跨模块状态协作/T01-提供接入事实查询与消费判断接口.md)。
详细设计：[S16 README](README.md) 第 2、3 节。

## 工作内容

1. **引用解析（不改包内 SQL 源码与校验和）**：保持包内 `stg_*.sql` 的 `{{ ref('ods_xxx') }}` 原文及 `implementationChecksum` 不变；在 dbt 工程生成（`DbtScopedProjectService`、`ModelRunPlanArtifacts`、`PlanOperationalRunArtifactService` 等）时，对被引用的 ODS 模板自动渲染只读 `ephemeral` 桥接节点（`SELECT * FROM "<schema>"."<ods_table>"`）指向运行配置中默认数据湖的同名物理表，使原生 `dbt` 编译无缝通过，且运行选择 `+model` 时不会对 ODS 物理表执行任何 DDL。`ModelingSqlReadSetGuard` 把这些表计入读取范围。
2. **构建与跑数前检查**：检查表存在、下游实际用到的字段存在且类型兼容（允许接入放宽类型、多出列）；不满足时列出表名和字段，提示到数据集成处理。查询失败与"表不存在"分开提示。
3. **数据检查**：运行计划预检原来按"绑定该 ODS 模型的接入任务"判断已提交批次，改为按物理表调用 F2/S12/T01 接口，列出各写入任务最近一次成功提交；多个任务合写时不要求全部任务都有提交，由用户根据列表判断（沿用"已确认历史数据"的确认入口）。
4. **删除 ODS 构建相关逻辑**（迁移完成后，与 T03 同批上线）：ODS 构建与 `dts_schema_only` 物化、`modeling_ods_target` 归属、ODS 认领（`ods-preparation/adopt`）、`ODS_TARGET_OWNERSHIP_REQUIRED` / `ODS_EMPTY_DATA_EVIDENCE_REQUIRED`、ODS 有损改表备份（`OdsTargetSchemaInspector` 相关）、`ModelIngestionTargetService` 中供接入绑定和自动跟随的接口、`OdsManagedTargetPolicy` 中的 ODS 归属判断（改为 F2/S14/T01 所需的"是否模型产出表"只读判断）。
5. **页面**：模型列表、构建弹窗（`ModelReleaseProgressDialog`、`OdsPreparationPanel`）中删除 ODS 相关的状态、认领和历史数据确认入口；下游模型详情中显示所引用的 ODS 表及最近一次检查结果。
6. **血缘**：下游模型与 ODS 的关系按物理表身份记录，接入任务到 ODS 表的血缘由接入侧提供，两边按表身份连接。

## 验收条件

1. 接入按模板建表并落库后，下游 stg/DWD/DWS/ADS 不需要任何 ODS 模型即可构建和跑数；dbt 运行不会建、改或删 ODS 表。
2. ODS 表缺少下游用到的字段时，构建或跑数前列出具体表名和字段；接入放宽类型或新增列不影响下游。
3. 两个接入任务合写一张 ODS 表时，跑数前检查列出两个任务各自最近一次提交。
4. 页面上不再出现 ODS 归属、认领、ODS 构建状态等入口；其他模型原有菜单、步骤、权限不变。

## 验证方法

- 本机 `dts-platform` 单元与 PostgreSQL 集成测试（引用解析、预检、按表查接入记录、删除旧逻辑后的回归）；dbt 构建回归按 [governance 测试方法](../../../../../s10/datagovernance/) 现有方式执行；前端 `tsc`、Vitest、源码契约测试。编辑前执行 GitNexus impact，提交前执行 `detect_changes`。
