# F0-T05：与 Sprint-104 边界对齐与状态校准

**状态**：DRAFT；**类型**：协调/架构；**优先级**：P0；**估算**：M
**负责人**：架构师 + S104 F13/F14/F15/F5/F12 负责人，人员待定
**依赖**：F0-T02；[Sprint-104 复审与对齐记录](../../assets/Sprint104复审与对齐-20261012.md)；**消费方**：F1、F2、F3、F4、F7

## 目标

S104 的文档状态与代码事实已经脱节。例如 F15 文档仍为 DRAFT，但构建与发布分离的代码在 09-25 已合入；F13/F14 的文档状态也落后于代码（S104 整体评审 T1）。如果 S105 以文档为准规划，就会重复实现已有能力，或者在过期假设上设计。本任务先按代码事实校准，再划定类级边界和时间线。

## 工作内容

1. **按代码事实校准 S104 状态**：对 F1、F3、F4、F5、F12、F13、F14、F15 中与建模内核相关的 Task，逐个核对代码证据（提交、类、接口、迁移），输出"文档状态 / 代码事实 / 差异"表。复审记录中的已知差异：
   - F15：`build-status`/`build-workspace`、登记持久任务（`registration_task`）、部署后需启用（`activation_required`）已实现；
   - tbd 阶段 1–5：未开始，`isCandidateBuilding` 临时守卫仍在；
   - F13 `qualityRoundId`、F14 恢复 `operationId`：代码中尚不存在；
   - 评审 R2 `release-plan.md`、D1 F2 替代标记、D3 错误码目录：未处理。
2. **提交差异清单**：差异表交 S104 负责人更新 S104 文档。S105 不直接修改 S104 文档，避免两个 sprint 同时编辑同一文件。
3. **类级归属**：对复审记录第 5 节"不得抢做"的内容，列出涉及的类（`ModelReleaseCandidate*`、`ModelMaterializationDispatchService`、`ModelMaterializationRunArtifactService`、`CandidatePublication*`、`ModelPublicationQualityReconciler`、`ModelDeliveryStatusQueryService` 等），并标注每个类在每个时间段的唯一修改方。
4. **联合时间线**：明确 S104 哪些节点（F13/F14 M0、F14-T04/T05、F15-T05、F11 身份结论、F12-T02）完成后，S105 的哪些 Task 才能进入 READY。
5. **契约继承清单**：F5 `UpstreamPin` 与 `issues[]`，F15 K1–K6，F13/F14 A01–A05、错误表达字段（`stage/code/category/message/correlationId/occurredAt/retryable/allowedActions`）。S105 引用时只能扩展，不能另起一套。
6. 更新 `worklog/v2.2.3/sprint-queue.md` 中两个 sprint 的依赖说明。

## 不做

- 不修改 S104 的 Feature、Task 文档。
- 不替 S104 关闭任务，也不把 S104 的代码成果计为 S105 完成。

## 完成标准（DoD）

- [ ] `assets/S104状态校准-<日期>.md`：覆盖上述 8 个 Feature，每条差异都有代码证据。
- [ ] 类级归属表和联合时间线经 S104、S105 负责人确认。
- [ ] 不存在两个 sprint 在同一时间段修改同一个类同一职责的计划。
- [ ] S105 各 Task 的"依赖"字段已按时间线更新。

## 风险与回退

S104 延期会顺延 S105 的 F3。F3 的设计（T01 的契约、回填方案）可以先行，但代码改动必须等对应 S104 节点完成。

## 实际结果

NOT_RUN。
