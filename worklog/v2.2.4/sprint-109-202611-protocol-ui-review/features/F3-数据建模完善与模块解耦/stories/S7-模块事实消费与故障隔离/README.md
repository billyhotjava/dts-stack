# S7：模块事实消费与故障隔离

状态：**IN_PROGRESS**；场景：其他模块提供事实，建模和运行只对自身操作作判断。

本Story共4个Task，全部为正式产品待实施事项；责任人和容量待安排。输入、输出、状态与跨模块边界遵守[F3能力设计](../../assets/capability-and-design.md)。

| Task | 职责 | 状态 | 验证 |
|---|---|---|---|
| [T01 提供按版本范围查询的事实接口](T01-提供按版本范围查询的事实接口.md) | 平台/建模后端 | DRAFT | `TC-S7-T01` |
| [T02 消费接入覆盖范围并保持独立](T02-消费接入覆盖范围并保持独立.md) | 建模与F2接口负责人 | DRAFT | `TC-S7-T02` |
| [T03 质量按物理目标与数据版本独立检测](T03-质量按物理目标与数据版本独立检测.md) | 质量/建模后端 | IN_PROGRESS | `TC-S7-T03` |
| [T04 资产目录异步登记并独立管理发布](T04-资产目录异步登记并独立管理发布.md) | 资产/平台后端 | IN_PROGRESS | `TC-S7-T04` |

验证成功路径、关键失败和状态一致性后逐项记录证据，不以Demo点击成功关闭产品Task。

本批进展见[运行版本与资产登记编码记录](../../assets/implementation-asset-handoff-20261116.md)。原登记队列承接最终发布快照；发布前的目录准入依赖仍需继续拆解。

2026-11-19 四态事实消费与故障隔离收敛（详见[专项 Review](../../../../review/03-four-state-and-multiuser-build-review-20261119.md)）：
1. **按生效物理版本计算运行四态**：`ModelProgressObservationRepository`、`OdsPreparationRepository.unconfirmedIngestion` 与 `ModelCurrentProgressQueryService` 统一按当前环境已部署生效的物理版本核验结构、接入绑定与最近运行，不再与可变头修订 `s.revision` 硬比较；他人仅保存 `r2` 草稿时，线上正常写入的 `r1` 保持“已就绪”且可被下游运行消费，界面旁注 `当前设计 r2，线上 r1`。
2. **接入读取异常按依赖范围局部隔离**：`ModelCurrentProgressQueryService` 在本批无 ODS 观测需求时不请求 `dts-ingestion`；对 `observations(...)` 的 `RestClientException` 做局部捕获，仅对 ODS 模型及确实等待该未读接入事实的下游模型提示“接入状态暂不可读”，不再让同页已有独立运行结果的无关模型整批掉为读取失败。本轮仅更新文档，源码修改与测试为 NOT_RUN。
