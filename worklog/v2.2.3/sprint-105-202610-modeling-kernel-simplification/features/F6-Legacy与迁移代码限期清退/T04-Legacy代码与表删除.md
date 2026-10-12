# F6-T04：Legacy 代码与表删除

**状态**：DRAFT；**类型**：清理；**优先级**：P1；**估算**：M
**负责人**：建模后端，人员待定
**依赖**：F6-T02 完成标记、F6-T03；**消费方**：F9-T04

## 工作内容

1. 按 T01 清单逐批删除：迁移服务、Legacy 适配器、`GoldenChainDbtMigration*`（迁移完成后）、legacy 相关 Resource、测试。
2. 删除表：用前向 changeSet `dropTable`；有审计保留要求的表改名为 `*_archive` 并只保留读权限。删除前确认 T02 的备份已归档。
3. 每批次执行 `gitnexus_detect_changes`，结果与清单一致。
4. 更新 F0-T04 冻结规则的白名单（删除已不存在的项）。

## 完成标准（DoD）

- [ ] F6 README 中的完成标准达成，并有 F0-T01 度量证明。
- [ ] 正式构建、全量测试、黄金路径通过。
- [ ] changeSet 在空库和存量库上都执行成功。

## 实际结果

NOT_RUN。
