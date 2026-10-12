# F8-T02：golden 文件编译测试框架

**状态**：DRAFT；**类型**：开发；**优先级**：P1；**估算**：S
**负责人**：建模后端，人员待定
**依赖**：无；**消费方**：F4-T02、F4-T05

## 工作内容

1. 用 JUnit 5 参数化测试遍历 `src/test/resources/modeling/golden/*/`：读取 `input.json`（Revision snapshot），调用编译器，与 `expected/` 中的文件逐个比较（规范化换行）。
2. 不一致时输出统一 diff；`-Dgolden.update=true` 时重写 expected 文件。
3. 提供用例模板和 README（如何从真实模型导出 snapshot 并脱敏）。
4. 接入 CI，作为后端测试的一部分。

## 完成标准（DoD）

- [ ] 框架加上 3 个示例用例合入；故意修改编译器输出时测试失败，且 diff 可读。
- [ ] 更新模式只改动 expected 文件，不碰其他文件。

## 实际结果

NOT_RUN。
