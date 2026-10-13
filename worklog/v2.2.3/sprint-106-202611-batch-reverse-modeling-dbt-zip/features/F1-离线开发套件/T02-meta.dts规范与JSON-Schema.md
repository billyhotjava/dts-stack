# F1-T02：`meta.dts` 规范与 JSON Schema

**状态**：DRAFT；**类型**：设计 + 开发；**优先级**：P0；**估算**：S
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

NOT_RUN。
