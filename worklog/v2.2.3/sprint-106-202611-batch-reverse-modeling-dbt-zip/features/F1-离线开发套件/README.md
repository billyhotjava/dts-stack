# F1：离线开发套件

**优先级**：P0；**状态**：IN_PROGRESS；**阶段**：N1
**修订**：2026-10-13（第 1 版）；**源码基线**：`b0b3435b1`；**负责人/容量**：待安排

## 1. 目标

线下开发人员接触不到客户数据库，也看不到平台。要让他们写出的 dbt 工程"导入即通过"，平台需要提供三样东西：

1. **开发包**：从平台导出已确认的 ODS 来源（`sources.yml`，含字段、类型、密级）、工程模板和目录约定。
2. **规范**：`meta.dts` 字段说明和 JSON Schema，IDE 中可以补全和校验。
3. **离线校验工具**：线下执行与平台导入相同的规则，输出相同的错误码。

## 2. 现状证据

- `DbtSourceService.refreshOdsSources()` 已为平台内 dbt 工程生成 `ods_sources.yml`，可复用其生成逻辑。
- 导入规则分散在 `AdvancedDbtDraftStaticValidator`（823 行）、`SourceOnlyJinjaGuard`（423 行）、`SourceOnlySchemaContractReader`（695 行）、`ModelPackageValidator`（936 行）、`DbtCompatibilityEvaluator`，目前只能在平台内执行。
- 没有对外的 `meta.dts` 文档；可用键只能从 `DbtModelPackageConverter.semanticFrom` 源码看出。

## 3. 需求

| 需求 | 可观察结果 | 验收 |
|---|---|---|
| R1 开发包 | 选择建模环境后一键下载 ZIP：`sources.yml`、`dbt_project.yml` 模板、目录骨架、`dts_project.yml` 约定、规范文档；源表与平台已确认来源一致 | IT-F1-01 |
| R2 规范可校验 | `meta.dts` 的 JSON Schema 在 VS Code 中可补全；写错键名有提示 | IT-F1-02 |
| R3 线下线上一致 | 同一工程离线校验和平台导入的问题清单（错误码、模型、位置）一致 | IT-F1-03 |

## 4. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-离线开发包导出.md) | 开发包导出接口与页面入口 | 开发 / 前后端 | F0-T02 | M | DONE（代码） |
| [T02](T02-meta.dts规范与JSON-Schema.md) | `meta.dts` 规范文档、JSON Schema | 设计 + 开发 | F2-T01 字段清单 | S | IN_PROGRESS |
| [T03](T03-离线校验工具与规则同源.md) | 离线校验命令行工具 | 开发 / 后端 | F0-T02 | L | IN_PROGRESS |
## 5. 完成标准

- [ ] 按开发包模板新建的工程，零修改即可导入（空工程 + 1 个示例模型）。
- [ ] 离线校验与平台导入使用同一份规则代码，无复制粘贴。

## 6. 当前状态（2026-10-19）

- T01：`GET /api/modeling/model-spec-imports/offline-kit?planId=` 导出开发包（来源 YAML、空表 DDL、工程模板、`dts_project.yml`、Schema、`kit-manifest.json`），页面入口在逆向建模页；导入时按来源逐个核对开发包是否过期（`POST .../offline-kit/freshness`）。首版取来源的缺陷已修正（`48d455f6a`）。
- T02：规范 `docs/user-guide/dbt-offline-package.md`，Schema `dts-meta-v1`、`dts-project-v1`、`dts-retire-v1`、`dts-model-package-v1`，一致性测试 `DtsMetaSchemaConsistencyTest`。
- T03：`ModelPackageOfflineCheck` 直接调用平台规则（含构建前读表核验），平台镜像内命令 `dts-model-check`。
- 剩余：dbt `schema.yml` 内嵌补全、`--pack` 与清单核对、按根因合并输出；独立分发待用户决定。
