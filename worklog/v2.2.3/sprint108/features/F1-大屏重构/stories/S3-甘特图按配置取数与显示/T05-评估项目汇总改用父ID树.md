# T05：评估项目汇总改用父 ID 树

归属：[F1 大屏重构](../../README.md) → [S3 甘特图按配置取数与显示](README.md)；任务ID：F1/S3/T05；历史别名：F3-T05。

**优先级**：P2
**状态**：DRAFT（只做评估，不改代码）
**依赖**：T01

## 目标

回答一个问题：能不能把“项目汇总”方式（重大项目 → 子项目 → 节点，固定三层，L13）也改成按父 ID 组织的树，让两种方式只剩一套层级代码，只是默认配置不同。结论写入 `assets/gantt-tree-assessment.md`，作为下个 Sprint 是否实施的依据。

## 评估内容

1. `aggregateMajorProjects` 现在做了哪些汇总：完成率、日期范围、风险最大值等。改用父 ID 树后，这些汇总放在前端算还是放进 SQL。
2. `gpmc-execution-board-v4.json` 的甘特 SQL 要怎么改：输出 `id`/`parent_id`/`level`；对应哪些 PJM 模型。
3. `HierarchicalGantt.tsx` 里 `equipment` 开关决定的差异（L14：左宽、行高、颜色、展开收起、缩进）有多少可以变成配置。
4. 对 S1 合并的影响：改 SQL 属于“数据”类改动，按默认规则会自动采用，现场不需要额外处理。
5. 工作量和风险，给出“做/不做/推迟”的建议。

## Definition of Done

- [ ] `assets/gantt-tree-assessment.md` 回答以上 5 点，并给出建议和初估。
- [ ] 结论写入 sprint README §14。
