# F6-T03：LEGACY_READONLY 模式与 Legacy 引用处置

**状态**：DRAFT；**类型**：开发；**优先级**：P1；**估算**：M
**负责人**：建模前后端，人员待定
**依赖**：F6-T02；**消费方**：F6-T04

## 工作内容

1. `CompatibilityMode.LEGACY_READONLY`：迁移后若仍有模型处于该模式，逐个处理：迁移为 CANONICAL，或者归档（ARCHIVED）。全部处理完后删除该枚举和相关分支。
2. `LegacySourceRef`、`LegacyStandardRef`、`LegacyRefs`：迁移为标准引用后，从契约、schema 和前端类型中删除。
3. 前端：删除对 legacy 字段的展示和兼容分支；旧路由跳转保留一个版本，并记录访问日志，之后删除。
4. 每一项都先执行 `gitnexus_impact`，确认风险等级后再改。

## 完成标准（DoD）

- [ ] 数据库中 `compatibility_mode = LEGACY_READONLY` 的行数为 0。
- [ ] 契约、schema、TS 类型中没有 `Legacy*` 定义（grep）。
- [ ] 黄金路径和模型列表加载通过。

## 实际结果

NOT_RUN。
