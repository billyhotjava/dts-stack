# T07：测试设计与隔离 PG 复现验证

类型：测试设计、复现与回归；负责人：测试、后端（待指派）；状态：**READY**（设计与复现部分）。
初估：1.5–2.5 人日。
需求依据：R16–R23（回归时含 R32–R35）；通用约束见 [F2](README.md)。
输入依赖：84.99 隔离 PG 与隔离 Compose 项目；T02–T06、T09–T12 的提测版本（回归部分）。
输出消费方：T02–T06、T09–T12 的 RED/GREEN 证据；T08。

## 目标

先复现（改造前 RED），再回归（GREEN），按 TC69–TC83 记录证据。首批先做大屏恢复（TC79–TC83），再做死锁链路（TC69–TC77）。

第三条线的 TC84–TC92 由 T13–T16 各自验证（定义见 [复核记录 §3](../../it/20261025-f2-pjm-model-rebuild-review.md#3-测试条件待并入-itreadme-6)）；本任务只在出包前把 TC79–TC92 作为一组在隔离环境回归一次，确认第三条线没有破坏大屏补算与 v3 检查。

## 工作内容

- 环境：84.99 上独立的 PG 17.6 容器与独立 Compose 项目，参照 `upgrade/v3/tests` 中隔离真实 PG 的做法；不连 `/data/dts-stack` 的正式容器。
- 大屏复现：用 84.99 升级前备份（`/data/dtsbackup/20261023/evidence/fix-platform-ingestion-apply-20261023-162115-2250983/pg-cluster.before.sql.gz`）在隔离项目中走 v3 升级，记录 8 个大屏无快照、补算 FAILED、gaoxin 管理页为空、v3 误报 PASS（RED）；修复后重复（GREEN）。
- 死锁复现：
  - 在隔离库中由“ingestion 侧”会话开一个不结束的事务（模拟事务内等待 HTTP），“platform 侧”执行与 C38 同类的 `CREATE INDEX CONCURRENTLY`，记录等待事件、阻塞关系与 Liquibase 锁行；
  - 等待中 `docker kill` 迁移方，记录后端是否继续存在、锁行状态（T04 改造前后对比）。
- 数据：老数据副本用 84.99 部署库的只读导出，记录来源、提交 SHA 与清理边界。
- 细化 TC69–TC78 的步骤与阈值，阈值写回 nfr-budget F2 节。

## Definition of Done

TC69–TC77、TC79–TC83 有改造前/后结果；TC78 交给 T08；缺陷与结论入 `it/`。

## 实际结果

尚未执行。
