# T04：轻量 dbt SQL 文件与极简压缩包自由导入

归属 [V225-F8/S1](README.md) · 类型为前后端开发 · 状态 `DRAFT` · 负责人和估算待安排。依赖 `T02`、`S2/T01`（自动推导列结构时复用临时 Schema 隔离编译，纯草稿导入可先独立落地）。

## 一、现状过严的源码根因

当前逆向导入链路面向“完整治理交付包”设计，把静态契约校验全部前置到上传解压环节，导致线下随手写一个 dbt `.sql` 文件无法直接导入：

1. **格式与工程骨架强限制**：前端 [ReverseModelingInspectionSteps.tsx](../../../../../../../source/dts-platform-webapp/src/pages/data-modeling/prototype/ReverseModelingInspectionSteps.tsx#L140) 与后端 [SafeZipExtractor.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/imports/converter/SafeZipExtractor.java#L105-L114) 强制 `.zip`；[DbtModelArchiveInspectService.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/imports/converter/DbtModelArchiveInspectService.java#L58-L83) 与 [DbtSourceProjectModelPackageAdapter.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/imports/converter/DbtSourceProjectModelPackageAdapter.java#L123-L137) 强制必须有 `manifest.json` 或 `dbt_project.yml` + `models/` 目录。
2. **字段契约一票否决**：[DbtSourceProjectModelPackageAdapter.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/imports/converter/DbtSourceProjectModelPackageAdapter.java#L856-L858) 要求必须在 `schema.yml` 手工声明并核验全部字段类型，否则打标 `SOURCE_FIELDS_UNVERIFIED`；而 [DbtCompatibilityEvaluator.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/imports/converter/DbtCompatibilityEvaluator.java#L168-L176) 将其降级为 `STRUCTURE_VIEW_ONLY`，连草稿都无法导入。
3. **单文件增量引用直接阻断**：未把上游 `.sql` 一并打入当前包即报 `SOURCE_PACKAGE_MISSING`（L859-L861），无法直接 `ref()` 目标模块里已有的子模型。
4. **宏调用静态误杀**：SQL 调用平台内置宏（如 `dts_latest_snapshot`）但单文件未打包宏定义，直接触发 `SOURCE_MACRO_DEPENDENCY_UNVERIFIED`（L869-L871）导致不可导。
5. **治理元数据强前置**：[ModelConversionClassifier.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/imports/classifier/ModelConversionClassifier.java#L103-L133) 缺少 `modelType`、`layer`、`grain`、`sourceRefs`、`consumptionScenarios` 即标为 `BLOCKED`，强制用户在导入向导中手填完整语义表后才允许落库。

在 `V225-F8` 引入**私有草稿 + 临时 Schema 真实 `dbt compile` / PG `EXPLAIN` + 手动构建模块**后，导入入口不再承担上线门禁职责，可将轻量研发导入与正式交付包导入解耦。

## 二、目标方案（双通道并存，不破坏既有正式交付包链路）

保留既有完整离线交付包导入（`T03`），新增**轻量 SQL / 极简压缩包导入**通道：

1. **放宽输入形态**：
   - 支持上传**单个 `.sql` 文件**、**多选多个 `.sql` 文件**，或**任意仅含 `.sql` 的极简 `.zip`**（无需 `manifest.json`、无需 `dbt_project.yml`、无需 `catalog.json` / `package-contract.yml`；如压缩包内可选附带 `schema.yml`、`macros/*.sql`、`seeds/*.csv` 则自动一并识别）；
   - 上传入口选定目标模块（`plan_id`），保留现有逆向导入页与工作台入口，不裁剪既有能力。
2. **模块上下文感知的宽松解析**：
   - **模型名与默认分层推断**：去后缀文件名作为默认模型名与目标物理表名；按约定前缀/目录自动给出可编辑默认值（`stg_*` → `STG`、`dim_*` → `DWD/DIMENSION`、`biz_dwd_*`/`dwd_*` → `DWD/FACT`、`biz_dws_*`/`dws_*` → `DWS`、`biz_ads_*`/`ads_*` → `ADS`；其余默认 `DWD` + `table`）；若 SQL 头部含 `{{ config(materialized=..., alias=...) }}` 则优先读取；
   - **`ref()` 上下文解析**：优先在 **“本次上传文件集合 + 目标模块已有子模型 + 已登记 ODS / 公共基础只读维表”** 中解析，不再因单文件未打包上游而报 `SOURCE_PACKAGE_MISSING`；跨业务模块 `ref()` 明确标出告警/提示；未解析到的引用仅标警告，不阻止导入为草稿；
   - **放行平台内置宏**：识别平台 `dts_platform` 内置宏库及目标模块已有宏，不再以 `SOURCE_MACRO_DEPENDENCY_UNVERIFIED` 阻断导入；
   - **字段结构与业务语义后置**：不强制提前编写 `schema.yml` 或填完粒度/消费场景；导入为草稿后，可点击“自动识别输出列”复用 `S2/T01` 临时 Schema 空壳编译（`CREATE TABLE ... WITH NO DATA`），直接从 PostgreSQL `pg_attribute` 反推精确字段名与数据类型，业务语义可在工作台后续补充。
3. **默认落为私有草稿，明确同名覆盖策略**：
   - 导入默认写入当前用户的**私有草稿（`Draft`）**（遵守 `T02` 三态快照规则，绝不改动 PG 正式表、主实现或日常调度）；
   - 若目标模块内已存在同名子模型（或同物理表名），导入确认列表显式标注“更新为该模型的个人草稿”并展示与当前已提交版本的 SQL diff，不静默覆盖也不产生重复物理表写方；
   - 若目标物理表已被**其他模块**占用，按 S17 单一写方门禁拦截并提示改名（`alias`）或调整归属；
   - 如用户确认全部静态自检通过，可在导入完成页一键跳转工作台执行试算、提交与模块构建（或显式勾选“校验通过的简单模型直接提交”，仍不自动构建正式表）。
4. **必须保留的 5 条不可妥协安全底线**：
   - **租户/部门/维护权限校验**照旧（只读用户不可导入）；
   - **文件与压缩包安全校验**照旧（单文件大小上限、条目数上限、ZIP 炸弹压缩比上限、路径穿越与嵌套压缩包拦截、UTF-8 编码校验）；
   - **SQL 与 Jinja 静态安全守卫**：拦截显式 DDL/DML 危险语句（如 `DROP`/`TRUNCATE`/`ALTER`/`GRANT`/`COPY` 等非查询语句）与危险 Jinja 调用（如任意执行宏/文件读取）；
   - **S17 物理表单一写方底线**不可突破（不允许跨模块抢占同名物理表）；
   - **零正式表副作用**：轻量导入绝不自动修改 PG 正式表结构、不触发全量重算、不影响模块当前 `ACTIVE` 调度。

## 三、产出

- **后端**：
  - 新增 `LightweightDbtSqlImportAdapter`（或扩展 `DbtModelArchiveInspectService` 与 `ModelSpecImportResource`），支持 `.sql` 单/多文件上传及无 `dbt_project.yml`/`manifest.json` 的极简 `.zip` 解析；
  - 接入目标模块上下文解析 `ref()` 与平台内置宏白名单，将非安全类缺失（`SOURCE_FIELDS_UNVERIFIED`、`MISSING_GRAIN` 等）转为草稿可编辑提醒而非 `STRUCTURE_VIEW_ONLY` 阻断；
  - 新增“轻量 SQL 导入落地为私有草稿”命令接口及“从临时 Schema 编译反推字段结构”接口。
- **前端**：
  - 在现有逆向导入页与建模工作台工具栏“导入”入口扩展支持 `.sql`（单选/多选）与极简 `.zip` 上传（更新 `accept=".zip,.sql,application/zip,text/plain"`，保留原完整交付包导入流程不变）；
  - 轻量预览表清晰展示：识别出的模型名、默认分层/物化方式（可一键修改）、命中动作（新建草稿 / 更新已有模型草稿 / 写方冲突阻断）、引用的上游与告警项；
  - 严格兼容 Chrome 95。

## 四、验证

- 后端单元与 PostgreSQL 17.6 集成测试覆盖：
  - 仅上传 1 个不含 `dbt_project.yml`/`schema.yml` 的手写 `biz_dws_custom.sql`（内部 `ref()` 目标模块已有 DWD 表并调用 `dts_latest_snapshot` 宏），成功导入为私有草稿，PG 正式表与正在运行的调度无变化；
  - 一次上传 3 个互相 `ref()` 的 `.sql`（或打成的极简 `.zip`），正确识别依赖顺序并落为草稿；随后触发临时 Schema 编译自动推导出完整输出列与精确 PG 类型；
  - 同名子模型再次上传提示“更新个人草稿”并展示差异，不触发写方重复；抢占其他模块物理表时被 S17 写门禁拦截；
  - 含 `DROP TABLE`、路径穿越、超限文件或无维护权限的上传均被安全守卫拒绝；
  - 既有正式离线 dbt 交付包（含 `manifest.json` / `package-contract.yml`）导入回归全通过。
- 前端 Vitest 与 Chrome 95 构建通过。

对应 `F8-AC07`、`F8-AC11`。当前未执行。
