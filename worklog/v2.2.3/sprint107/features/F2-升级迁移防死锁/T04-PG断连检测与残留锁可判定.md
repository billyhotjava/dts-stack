# T04：PG 断连检测与残留锁可判定

类型：部署配置，含隔离 PG 测试；负责人：交付运维、后端（待指派）；状态：**READY**（D19 待确认）。
初估：0.5–1 人日。
需求依据：R17；通用约束见 [F2](README.md)。
输入依赖：D19；T07 的隔离环境。
输出消费方：T06/T07/T08；v3 的残留锁判定。

## 目标

持有 Liquibase 锁的 JVM 被杀后，对应的 PG 后端在预算时间内结束，锁行成为确定无人持有的残留，v3 的有条件释放可以安全处理；客户端在线的查询不受影响。

## 现状（C39）

三套 Compose 的 dts-pg 启动参数没有 `client_connection_check_interval`。PG 默认不在执行或等锁期间检测客户端断开，JVM 退出后后端可能一直在等（例如等建索引的前置事务），锁行仍被一个“活着”的后端持有，无法安全判定。

## 技术设计

- 在 dts-pg 的启动参数中增加 `-c client_connection_check_interval=10s`：
  - `docker-compose-app.yml:1139` 起的 `command` 列表；
  - `docker-compose.legacy.yml:150` 的 `command` 数组；
  - `docker-compose.dev.yml` 中 dts-pg 的 `command`（`max_connections=300` 所在段，约 `:1327`）。
- 该参数自 PG 14 起提供，依赖 Linux；现场与 84.99 为 PG 17.6（鲲鹏/麒麟）。生效需重建 dts-pg 容器，随正式升级进行，不单独操作。
- Liquibase 锁行由应用提交写入，后端结束后锁行仍为 LOCKED；这是预期，由 v3 现有判定处理（无持有会话、无等待者时有条件释放）。
- 不设全局 `idle_in_transaction_session_timeout`；T07 观察 ingestion 改造后的事务时长后再评估是否按角色设置。

## 验证

TC72：等锁或建索引等待中 `docker kill` platform，后端在预算内结束，v3 判为可释放并释放，重启后迁移完成。TC73：客户端在线的长查询与正常迁移不受影响；`SHOW client_connection_check_interval` 返回 `10s`。

## Definition of Done

三套 Compose 改动随正式包；TC72/TC73 在隔离 PG 通过，证据入 `it/`。

## 实际结果

尚未执行。
