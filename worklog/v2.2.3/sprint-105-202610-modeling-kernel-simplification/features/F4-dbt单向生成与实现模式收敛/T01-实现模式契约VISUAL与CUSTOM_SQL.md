# F4-T01：实现模式契约——VISUAL 与 CUSTOM_SQL

**状态**：DRAFT；**类型**：设计+开发；**优先级**：P1；**估算**：M
**负责人**：建模后端，前端参与评审，人员待定
**依赖**：F1-T01；用户决策 Q2 = A（2026-10-12 已决）；S104 F1-T07（输入方式与执行能力边界）；**消费方**：F4-T02–T05、F7-T04

## 目标

把"实现方式"定义成 ModelSpec Revision 中的显式字段，两种模式各自有清楚的事实归属，从根上消除双向同步的需求。

## 契约草案

```text
implementation:
  mode: VISUAL | CUSTOM_SQL
  visual:            # mode=VISUAL 时必填
    sources, joins, filters, mappings, aggregations ...   # 现有可视化配置
  customSql:         # mode=CUSTOM_SQL 时必填
    sql: string      # 只允许 SELECT，经现有 SQL 安全校验
    refs: [modelSpecId@revision]   # 显式声明依赖，用于锁定和影响分析
fields:              # 两种模式都必须声明，是对下游的契约
```

规则：

- VISUAL：SQL 由编译器生成，不可手工编辑；"查看生成代码"只读。
- CUSTOM_SQL：SQL 由人维护；`fields` 是契约，构建后由 T03 校验。
- VISUAL 切到 CUSTOM_SQL：用当前生成的 SQL 作为初始值，可视化配置保留在历史 Revision 中（新 Revision 中不保留）。
- CUSTOM_SQL 切到 VISUAL：不做 SQL 解析，从空的可视化配置开始，页面给出明确提示。

## 与现有行为的关系

S104 已实现"代码编辑后保留只读的可视化设置"。本契约的"VISUAL 切到 CUSTOM_SQL 后可视化配置只保留在历史 Revision 中"会改变这一行为：

用户已确认 Q2 = A（接受单向）：按本契约实施，并在切换时明确提示用户。S104 `7b8f96d85`、`cb7bf034e` 引入的回推与只读保留行为由 F4-T05 下线；Q2 = B 的备选方案不再执行。

## 工作内容

1. 盘点现有 `modeling_model_implementation.settings_json`、`modeling_dbt_implementation_draft(_file)` 中的模式信息，确定存量数据的归类规则：有可视化配置且没有手改 → VISUAL；存在手改 dbt 文件 → CUSTOM_SQL，以最后一次提交的 SQL 为准。
2. 实现 schema 校验（更新 `model-spec-v2.schema.json` 和 Java 契约），以前向迁移给存量模型补 `mode`。
3. 存量归类报告：测试环境和离线环境逐模型列出归类结果，CUSTOM_SQL 的模型须人工复核。

## 完成标准（DoD）

- [ ] 契约评审通过；schema、Java 契约和生成的 TS 类型三处一致（F7-T03 落地后由生成机制保证）。
- [ ] 存量模型 100% 有 `mode`，归类报告归档。
- [ ] 两种模式互相切换的单测和组件测试通过，且有不丢配置的证明。

## 实际结果

NOT_RUN。
