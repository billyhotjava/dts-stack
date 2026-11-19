# 模型编辑简化与 ODS 改字段（2026-11-12）

分支 `feat/model-edit-simplify`（工作树 `/opt/prod/s10/wt-model-edit`），基于本地 v2.2.4 `0350eb962`。尚未合并、推送、构建或部署。

## 背景

现场 `ods_tech_state_measure_v2.change_item` 超过 `varchar(500)`，在页面改模型字段不能解决。原因有三处类型定义没有同步：页面字段类型（导入时把 `varchar(500)`/`text` 都归成 `varchar`），模型包 SQL 里的 `dts_columns`（ODS 准备和 dbt 实际按它建表），接入任务建表时的 `varchar(500)`。另外，表上有平台自己的 `stg_pm__*` 视图时，任何改长都被拦下。

已确认的方向：ODS 贴源结构以平台字段为准，由平台生成 `dts_columns`，只允许改长，重新导入取较宽的类型；工作台改为一层页签。菜单、路由和角色不变。

## 本次提交

1. `fe7ef6b6b` 工作台一层页签：字段 / 业务定义 / 上游模型 / 加工配置 / 构建与检查放在同一行；当前分区写在地址栏 `section` 参数里；字段工具栏合成一行，列显示设置放在工具栏右端；只读时显示“只读”提示，列显示设置仍可用。
2. `d1d8df74e` 有视图也能改长：检查时逐个列出依赖对象（`VIEW` / `VIEW_IN_USE` / `MATERIALIZED_VIEW` / `RULE` / `FOREIGN_KEY` / `CONSTRAINT`）。只有普通视图、且没有被其他对象引用时，迁移计划加上 `REBUILD_VIEW`：在同一个加锁事务里先记下视图定义、选项、属主、注释和授权，删视图，改字段，再按原样重建，并核对字段名和权限；不一致就整体撤回。其他依赖照旧拦下，提示里写出对象名。准备面板显示“视图 x：改字段时先删除，再按原定义、权限和注释重建”。
3. `8d47c1288` 不再“保存成功但不生效”：表结构来自导入包的 ODS 模型，即使已转为平台维护，页面上增删字段、改名、改类型或改可空都会被拦下（`MODEL_ODS_STRUCTURE_FROM_PACKAGE`），提示到模型包中修改后重新导入；业务名称、说明、密级照常可改。

## 验证

源码/测试（84.99，maven:3.9.9-eclipse-temurin-21，一次性 postgres:17.6 库 `f2_ods_probe`）：

- `Ods*` 与 `ModelingBuildReviewRegressionTest` 共 139 项，1 项失败：`ModelingBuildReviewRegressionTest.equivalentPostgresTypeNamesPreserveTheExistingTable`，在未改动的 `be19ee8ea` 上同样失败，与本次无关。
- 新增：`OdsSchemaDiffTest` 3 项、`OdsBlockerTextTest` 1 项、`OdsTargetSchemaInspectorPostgresIT` 2 项（真实库上重建跨 schema 视图并保留数据、选项、注释、PUBLIC 授权；被引用视图、带规则的视图、物化视图仍拦下且表不变）、`ModelSpecOfflineFieldStructureTest` 1 项、`ModelImplementationMaintenanceServiceTest` 1 项，均先红后绿。
- `ModelSpecResourceTest` 16 项、维护方相关 8 项通过。
- 前端：vitest 跑 `src/pages/data-modeling`、`src/features/modeling`、`src/api`，1099 通过，7 项失败（`ModelingWorkbenchPage.modal-refresh` 4 项、`ModelReleaseScopeSummary` 1 项、`dbtImplementationDraftApi.source-contract` 1 项、`modelingRelationshipGraphService` 1 项），在 `be19ee8ea` 上逐项同样失败；另有若干 `node:test` 写法的文件 vitest 不识别，不计入；`OdsPreparationPanel.test.tsx` 6 项通过；`tsc --noEmit` 通过；Biome 对改动文件的问题数与改动前相同。

正式构建/交付包：未执行。容器部署：未执行。真实页面验收：未执行。

## 未完成

- B2-2：平台生成的表结构（SCHEMA_ONLY）支持自增列和固定默认值（`odsColumnOptions`），需要同时改 `ModelLifecycleContract` 设置白名单、`ModelSchemaOnlySupport.columnConfig`、`OdsPreparationService.columns` 和前端保存设置。
- B2-3：导入的 ODS 结构转为平台生成（模型改为 DESIGNER_GENERATED、字段带准确类型、实现换成 SCHEMA_ONLY）。这会替换“已发布模型创建新草稿”时按 SQL 源码建草稿的路径（codex `0350eb962` 刚修好），需确认后再做。
- 导入保留准确类型（`varchar(500)`、`numeric(18,2)`、`timestamptz`），需与前端第二步同时上线，否则保存时可能丢精度。
- 重新导入取较宽类型的合并规则。
- 前端第二步：类型列显示和编辑长度；ODS 隐藏代码视图和离线提示；导入 ODS 结构的字段类型和可空在页面上直接置灰。
- 接入任务建表仍是 `varchar(500)`（待办 #1–2）。
- 浏览器验收新工作台布局。
