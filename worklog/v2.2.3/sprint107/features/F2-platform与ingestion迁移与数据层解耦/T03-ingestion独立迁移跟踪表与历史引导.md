# T03：ingestion 独立迁移跟踪表与历史引导

类型：后端开发（含真实 PostgreSQL 测试）；负责人：后端（待指派）；状态：**DRAFT**（缺 D07/D08 冻结）。
粗估：2–3人日。
需求/设计依据：R08/R13；C18/C19/C24；设计 §4.1–§4.3、§4.6。通用约束见 [F2 README §3](README.md#全部-task-的通用约束)；设计见 [解耦设计](../../assets/05-platform与ingestion解耦设计.md)。
输入依赖：T02 冻结的 D07/D08 与配置键。输出消费方：T04/T05/T11/T12。

## 目标和范围

ingestion 使用自己的跟踪表和锁；存量库首次启动时自动、幂等地复制已有执行历史，0 个 changeset 重跑；可预演、可回退。不改 platform。

## 技术设计

- **输入契约**：类路径 `config/liquibase/changelog/*.xml` 路径集合；共享表 `public.databasechangelog`（可能不存在）；配置 `spring.liquibase.database-change-log-table`、`database-change-log-lock-table`。
- **输出契约**：`public.ingestion_databasechangelog`（结构同共享表，行为归属行）；Liquibase 自建 `public.ingestion_databasechangeloglock`；日志 `liquibase bootstrap: copied N ... unknown M`。
- **数据流**：启动 → 引导组件（单事务 + `pg_advisory_xact_lock`）→ 判定四种情况（已引导/新库/无 ingestion 历史/需复制）→ 复制并核对 → Liquibase（依赖引导 bean）→ 正常迁移。
- **错误路径**：复制行数不符或 `md5sum` 为空 → 回滚并启动失败，给出明确错误；不明行 → 只告警不复制；数据库不可达 → 与现状一致地启动失败。
- **复用点**：Spring Boot Liquibase 自动配置；不新增迁移框架；不删除共享表中的行。

## 影响范围

`source/dts-ingestion/src/main/resources/application.yml`（`:11-12` 附近）、新增引导组件与其配置、ingestion 现有 Liquibase 合约测试（`IngestionRollbackSagaLiquibaseContractTest` 等同类）的测试夹具。编码前做 GitNexus impact。

## Ready 条件

D07/D08 冻结；测试 PostgreSQL 可用（T01）；impact 完成。

## 完成标准与验证

- 真实 PostgreSQL 集成测试覆盖：新库、存量库（构造与 84.99 同形的共享历史）、已引导重启、两个实例并发引导、复制中途失败回滚、不明行告警（TC41–TC43）。
- 断言：新表行与源行逐列一致；Liquibase 本次执行 0 个 changeset；共享表行数不变。
- 预演模式只读，输出与实际复制行数一致。

## 实际结果

尚未执行。
