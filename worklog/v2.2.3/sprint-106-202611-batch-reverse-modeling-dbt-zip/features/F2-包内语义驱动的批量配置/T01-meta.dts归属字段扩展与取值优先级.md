# F2-T01：`meta.dts` 归属字段扩展与取值优先级

**状态**：DRAFT；**类型**：开发；**优先级**：P0；**估算**：M
**负责人**：建模后端，人员待定
**依赖**：F0-T03（Q2 决策；S104 F12 负责人确认优先级变更）；**消费方**：T02–T04、F1-T02

## 目标

逐模型的归属语义可以写在包里，并按确定的优先级与整包设置合并。

## 工作内容

1. `SemanticMetadata` 新增可选字段（向后兼容构造器，与现有做法一致）：`business_process_code`、`data_mart_code`、`subject_domain_code`、`display_name`（中文名）、`owner`（负责人，稳定 ID 或账号，导入时解析）、`classification_floor`（密级下限建议）、`tags`。列级新增 `display_name`、`classification_floor`。
2. 解析：`DbtModelPackageConverter`、`SourceOnlySchemaContractReader` 两条路径都支持；`DtsSemanticOverrideReader` 的 JSON 覆盖文件同样支持新字段。
3. 合并优先级（Q2 = A，B3）：页面单项覆盖 > 模型 `meta.dts` > 目录约定规则（T02）> 整包设置。合并结果为每个字段记录 `valueSource`（`ITEM_OVERRIDE` / `PACKAGE_META` / `DIRECTORY_RULE` / `BATCH_DEFAULT`）。
4. 校验：编码必须在目标规划中存在且导入人可用；数据域变更使业务过程待重选、集市变更清空主题域（沿用 S104 F12 规则）；不合法的值按根因合并报告，不静默丢弃。
5. 密级：`classification_floor` 只作为下限；最终发布密级仍取上游最高值与下限中的较高者，并需显式确认（权限方案 8.1 第 3 条），包内值不能降低密级。

## 完成标准（DoD）

- [ ] 新字段两条解析路径各有单元测试；旧包回归通过。
- [ ] 四级优先级的组合测试（16 种组合）通过，`valueSource` 正确。
- [ ] 包内密级低于上游最高值时，结果取上游最高值并提示。

## 实际结果

NOT_RUN。
