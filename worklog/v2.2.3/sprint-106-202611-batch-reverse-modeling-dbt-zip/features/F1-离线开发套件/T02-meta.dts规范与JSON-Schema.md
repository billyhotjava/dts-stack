# F1-T02：`meta.dts` 规范与 JSON Schema

**状态**：DONE（代码；正式交付包和 VS Code 实测待 F7）；**类型**：设计 + 开发；**优先级**：P0；**估算**：S
**负责人**：建模后端 + 实施，人员待定
**依赖**：F2-T01（新增字段清单）；**消费方**：T01、T03、线下开发人员

## 目标

把 `meta.dts` 从"读源码才知道"变成有文档、有 Schema 的公开约定。

## 工作内容

1. 规范文档（中文）：逐键说明含义、取值、默认值、是否必填、示例；覆盖现有键（PJM 使用的 camelCase 写法为主：`modelType`、`layer`、`grain`、`factShape`、`timeSemantics`、`domainCode`、`sourceRefs`、`fieldRoles`、`consumptionScenarios`、`dimension*`、`technicalOnly`、`overrideSource`，并注明 snake_case 别名）和 F2-T01 新增的包内分组键；明确说明包内键不是目标环境编码，目标对象在导入时逐键确认。列级 `meta.dts`（如 `dimension_attribute_code`）单列一节。
2. JSON Schema：从 `ModelPackageContract.SemanticMetadata` 生成或与之做一致性测试（字段增减时测试失败），避免文档和代码漂移。
3. 同时说明 `dts_project.yml`（目录约定）和 `dts_retire.yml`（下线声明，F5-T03）的格式。
4. 版本号：规范带 `schemaVersion`，平台兼容旧版本。

## 完成标准（DoD）

- [ ] JSON Schema 与 `SemanticMetadata` 的一致性测试通过。
- [ ] VS Code（YAML 插件）中可补全 `meta.dts` 键。

## 实际结果

2026-10-18 切片 11（分支 `feat/s106-meta-spec`）：

- 规范文档：[`docs/user-guide/dbt-offline-package.md`](../../../../../../docs/user-guide/dbt-offline-package.md)（中文，覆盖 `meta.dts` 全部键与别名、列级键、包内键与逐键确认、`dts_project.yml`、`dts_retire.yml`、维护边界、限额）。未加入用户手册发布索引（避免影响 Word/PDF 出版流程），待评审后再定。
- Schema：`src/main/resources/modeling/dts-meta-v1.schema.json`（模型级 + `$defs.columnMeta`）、`dts-project-v1.schema.json`、`dts-retire-v1.schema.json`，`$id` 沿用现有 `https://dts.local/schemas/modeling/` 前缀。
- **防漂移**：`DtsMetaSchemaConsistencyTest` 用覆盖全部 Schema 键的样例调用 `semanticFrom`，断言样例键集合等于 Schema 键集合、且 `SemanticMetadata` 每个字段都被读到；同时核对约定规则可设置字段与 `PackageConventionRules.SET_KEYS`、下线声明字段与读取器一致。2 项通过。
- **未做**：`schemaVersion` 字段与旧版本兼容策略（当前仅 v1）；dbt `schema.yml` 内嵌 `meta.dts` 的 IDE 补全（需与 dbt 官方 Schema 组合，随 F1-T01 开发包一起提供）。
- 正式构建/交付包、容器部署、真实页面：NOT_RUN。

## 交接：剩余工作（2026-10-19）

- **剩余 1：dbt `schema.yml` 内嵌补全**。新增 `resources/modeling/dts-dbt-schema-v1.schema.json`：只描述 dbt `schema.yml` 中与本平台相关的路径（`models[].meta.dts`、`models[].config.meta.dts`、`models[].columns[].meta.dts`、`sources[].tables[].meta.dts`），其中 `meta.dts` 以 `$ref` 引用 `dts-meta-v1.schema.json`，其他 dbt 键 `additionalProperties: true`，避免与 dbt 官方 Schema 冲突。加入开发包 `schemas/`（`ModelImportOfflineKitService.SCHEMAS`），在用户文档 §8 说明 VS Code 模式行写法，并在 `DtsMetaSchemaConsistencyTest` 中验证 `$ref` 可解析。
- **剩余 2：`schemaVersion`**。`dts_project.yml`、`dts_retire.yml` 已有 `version: 1`；`meta.dts` 没有版本键。建议不加到每个模型的 `meta.dts`，而是在开发包 `kit-manifest.json` 与 `dts_project.yml` 中声明规范版本，平台读到更高版本时给 WARNING。
- **验收**：VS Code（YAML 插件）中在 `schema.yml` 的 `meta.dts` 下可补全；一致性测试通过。

## 2026-10-19：内嵌补全与规范版本

新增 dts-dbt-schema-v1.schema.json，描述 models.meta.dts、models.config.meta.dts、列级和来源表元信息；其他 dbt 属性开放。元信息 Schema 支持读取器已有的 snake_case 别名。开发包包含五份 Schema 和 .vscode/settings.json，使用相对引用，无需访问 dts.local。来源表 asset_key/classification 单独定义，避免与模型语义混淆。

规范版本声明于 kit-manifest.json 和 dts_project.yml；未声明兼容 v1，声明较新版本产生 WARNING 并继续检查已知字段。警告由平台和离线共用检查入口返回，并纳入包 checksum。dwd_ 默认模板补齐 FACT，其他默认前缀已核对。

源码/测试：53 项通过，无失败/跳过；实际离线 JSON Schema 样例验证通过（包含别名、模型与来源结构以及非法值拒绝）。真实 VS Code 补全、正式交付包、容器部署和页面验收均未执行。详见 [实现记录](../../it/offline-schema-20261019.md)。
