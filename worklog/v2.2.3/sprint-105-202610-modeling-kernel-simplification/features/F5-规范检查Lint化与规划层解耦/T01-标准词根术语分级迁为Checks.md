# F5-T01：标准、词根、术语、分级判定迁入统一核心

**状态**：DRAFT；**类型**：开发；**优先级**：P1；**估算**：M
**负责人**：建模后端，治理负责人确认口径，人员待定
**依赖**：F2-T03；用户决策 Q1 = A（2026-10-12 已决）；S104 F1-T03 的关闭情况；**消费方**：F5-T02、F2-T05

## 目标

把治理类判定迁入 F2-T03 的统一判定核心，消除"多处重复判定、口径不一致"的问题。**不改变** S104 已确定的质量策略（平台级 ADVISORY/BLOCKING），也不重复修复 S104 F1-T03 正在处理的 C02。

## 工作内容

1. **先核对 S104 F1-T03**：C02（按策略选出必绑字段后，证据适配器又遍历全字段）的修复是否已覆盖所有入口。已覆盖则只做迁移；未覆盖的入口登记给 F1-T03，不在本任务中另修。
2. 迁入统一核心的判定提供者：
   - `StandardBindingCheck`：沿用 S104 F1-T03 的策略范围（NONE/KEY_AND_MEASURE/ALL_FIELDS）；
   - `WordRootNamingCheck`：字段名和模型名是否符合词根规则（`ModelingWordRoot`）；
   - `GlossaryTermCheck`：术语引用是否有效；
   - `ClassificationCheck`：分级/密级完整，并与上游的继承关系一致；属于安全类硬条件，任何策略下都是 ERROR，读取失败拒绝。
3. **严重级别**：
   - 按用户决策 Q1 = A：默认值写在错误码目录（F2-T04），不提供配置入口；平台级 ADVISORY/BLOCKING 策略保持不变。
   - 不实现按检查码调整（原 Q1 = B 备选方案不执行）。
4. 删除 `GovernanceModelSpecStandardEvidenceAdapter` 中与统一核心重复的判定；`ModelClassificationPublishGate` 改为委托（随 F2-T03 删除）。

## 完成标准（DoD）

- [ ] 4 个提供者都有单测（PASS/FAIL/UNKNOWN），并登记到 `testIncludes`。
- [ ] 迁移前后阻断结论一致（全量模型等价性报告）。
- [ ] 分级读取失败时拒绝发布，并有测试；ADVISORY 下质量类只提示，与 F13-IT-21 一致。
- [ ] 系统中不存在按检查码调整严重级别的接口或配置项（Q1 = A）。

## 实际结果

NOT_RUN。
