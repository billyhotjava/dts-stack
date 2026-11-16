# 质量交接切片设计（2026-11-16）

归属：F2/S3/T03；Task 保持 IN_PROGRESS，血缘持久化交接另行实施。

## 已核实的问题和边界

既有成功事务会保存 PENDING、执行对应的 qualityPolicyRef 和 nextRetryAt；后台每轮最多选择 50 条成功执行。AttemptStore 使用短 REQUIRES_NEW 事务、行锁和 120 秒租约；平台调用使用 ingestion-quality:<datasetId>:<executionId> 幂等键，最多 3 次、失败间隔 30/60 秒。本切片复用这些字段和机制，不建立另一套待办引擎。

原调用的 try 同时包含平台请求及本地 complete 事务，导致平台已成功但本地回执提交失败时错误执行 fail。客户端还丢失 HTTP 状态类型，并记录原始响应正文；所有 RuntimeException 均进入自动重试。prepare 本身缺少数据成功门禁；旧 attempt 的迟到失败可能覆盖新 attempt 租约。

## 最终行为

1. prepare 只允许数据状态 success；非成功返回 DATA_NOT_COMMITTED，不持久化质量意图，不占用尝试次数。
2. 平台请求及回执结构验证是外部调用边界；本地 complete 在该 catch 之外。回执提交失败沿调用链传播，原 TRIGGERING 租约保留，到期后用同一执行幂等键补查。
3. 仅 ResourceAccessException 和 HTTP 408/429/500/502/503/504 自动重试。永久拒绝、配置错误及不完整协议响应记录 FAILED，不自动重发；EXHAUSTED 保留原上限。平台模块负责质量执行及结果，TRIGGERED 只代表流程已发起。
4. fail 携带 prepare 返回的尝试次数；行锁内核对仍为该次 TRIGGERING。旧失败不能覆盖更新的租约或已确认工作流。
5. 客户端让 HTTP/连接异常保留原类型，不记录平台响应正文。原有运行历史追加质量流程列，保留数据状态及所有原有操作、字段与菜单；未配置和未发起不显示为质量通过。

## 可执行验证与未完成部分

[实施记录](quality-handoff-implementation-20261116.md)及[证据](../../../it/f2-data-integration/quality-handoff-verification-20261116.json)记录实际命令、版本指纹和限制。真实 PostgreSQL 使用延迟约束触发器在本地回执事务 commit 时失败，验证原数据成功及租约保留、恢复关联原工作流、不重复派发已确认请求。

平台 HTTP 协议使用 MockRestServiceServer；质量工作流服务在事务测试中为确定性替身，不能代替真实平台的幂等账本联调。永久错误修复后的人工重试入口、真实质量/血缘/资产联调、血缘通知提交边界和投递恢复、共享调度隔离仍需后续任务验证。没有部署或真实 Chrome 95 页面验收。
