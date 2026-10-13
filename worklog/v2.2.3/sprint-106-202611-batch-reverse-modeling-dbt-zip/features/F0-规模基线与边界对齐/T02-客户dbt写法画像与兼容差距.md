# F0-T02：客户 dbt 写法画像与兼容差距

**状态**：DRAFT；**类型**：设计；**优先级**：P0；**估算**：S
**负责人**：建模实施 + 后端，人员待定
**依赖**：客户或实施团队提供的样例 dbt 工程（脱敏）；**消费方**：F1-T01 模板、F1-T03 校验规则

## 目标

线下 dbt 写法千差万别。先统计真实写法，决定哪些由平台支持、哪些在规范里禁止、哪些在离线校验时提示改写。

## 工作内容

1. 收集样例：至少一个客户工程或实施团队按客户业务写的工程；PJM 包（43 个模型）作为已知可用样例。
2. 统计：物化方式（table/view/incremental/ephemeral/snapshot）、宏和 Jinja 用法（`ref`/`source`/`var`/自定义宏/`dbt_utils`）、`packages.yml` 依赖、seeds、tests、`schema.yml` 结构、`meta` 用法、目录组织。
3. 对照平台现有支持（`AdvancedDbtDraftStaticValidator`、`SourceOnlyJinjaGuard`、`DbtCompatibilityEvaluator`）逐项标注：支持 / 不支持需规范禁止 / 可支持需开发。
4. 输出兼容差距清单，排序依据为"受影响模型数"。

## 完成标准（DoD）

- [ ] 差距清单每项有受影响模型数和处置结论。
- [ ] 结论同步到 F1-T01（模板）和 F1-T03（离线规则）。

## 实际结果

NOT_RUN。
