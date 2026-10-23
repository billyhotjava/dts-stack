# T07：测试设计与隔离 PG 复现验证

类型：测试设计、复现与回归；负责人：测试、后端（待指派）；状态：**READY**（设计与复现部分）。
初估：1–2 人日。
需求依据：R16–R20；通用约束见 [F2](README.md)。
输入依赖：84.99 隔离 PG 与隔离 Compose 项目；T02–T06 的提测版本（回归部分）。
输出消费方：T02–T06 的 RED/GREEN 证据；T08。

## 目标

先在隔离环境复现死锁链路（改造前 RED），再对 T02–T06 回归（GREEN），按 TC69–TC78 记录证据。

## 工作内容

- 环境：84.99 上独立的 PG 17.6 容器与独立 Compose 项目，参照 `upgrade/v3/tests` 中隔离真实 PG 的做法；不连 `/data/dts-stack` 的正式容器。
- 复现：
  - 在隔离库中由“ingestion 侧”会话开一个不结束的事务（模拟事务内等待 HTTP），“platform 侧”执行与 C38 同类的 `CREATE INDEX CONCURRENTLY`，记录等待事件、阻塞关系与 Liquibase 锁行；
  - 等待中 `docker kill` 迁移方，记录后端是否继续存在、锁行状态（T04 改造前后对比）。
- 数据：老数据副本用 84.99 部署库的只读导出，记录来源、提交 SHA 与清理边界。
- 细化 TC69–TC78 的步骤与阈值，阈值写回 nfr-budget F2 节。

## Definition of Done

TC69–TC77 有改造前/后结果；TC78 交给 T08；缺陷与结论入 `it/`。

## 实际结果

尚未执行。
