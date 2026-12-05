# T01：临时 Schema 隔离编译与级联诊断

归属 [V225-F8/S2](README.md) · 类型为后端与 dbt 引擎开发 · 状态 `DRAFT` · 负责人和估算待安排。依赖 `S1/T02`。

## 产出

1. **模块级 dbt 编译与静态规则校验（D3）**：
   - 从 `S1/T02` 唯一模块范围查询读取本模块全部子模型的最新已提交快照（及模块内 `seeds` 定义；可视化模型先投影为 dbt SQL），通过 [DbtScopedProjectService.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/etl/DbtScopedProjectService.java) 组装受限 dbt 项目并执行 `dbt compile`；
   - 基于编译产物 manifest 校验：
     - **跨模块 `ref()` 拦截**：仅允许引用本模块子模型、已登记 ODS 桥接表与公共基础只读维表（ODS/MDM 层），违规直接报错并指出模型与目标；
     - **循环依赖校验**：检测并列出完整环路；
     - **S17 单一写方校验**：确认本模块产出物理表与模块内/外其他写方无冲突；
   - 删除 [GeneratedModelDependencyPins.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/GeneratedModelDependencyPins.java#L114) `freeze()` 中的修订号比对。
2. **独立临时 Schema 空壳建表 + PostgreSQL `EXPLAIN`（绝不锁正式表）**：
   - 在目标 PG 库创建一次性临时 Schema `__dts_compile_<runId>`（不触碰正式 Schema 中任何表，严禁在正式表上执行 DDL + `ROLLBACK` 获取 `ACCESS EXCLUSIVE LOCK`）；
   - 将本模块编译 SQL 中对本模块子模型的 Schema 限名重写至 `__dts_compile_<runId>`，ODS 表与公共基础只读维表保持指向正式 Schema；
   - 按拓扑顺序在 `__dts_compile_<runId>` 中创建空壳表（`CREATE TABLE ... AS (...) WITH NO DATA`）/ 视图（`CREATE VIEW ...`）并执行 `EXPLAIN`，确保上游新增列或变更列类型能真实反映到下游 `EXPLAIN`；
   - 无论成功或失败，`finally` 中强制清理 `DROP SCHEMA IF EXISTS __dts_compile_<runId> CASCADE`（并配定时巡检清理异常进程遗留的超期 `__dts_compile_*`）。
3. **结构化诊断与级联错误口径**：
   - 一次返回模块内全部无依赖关系的独立错误（含 `modelSpecId`、模型名、字段名、SQL 行列号、错误码、建议及编辑入口）；
   - 若上游模型 A 编译或空壳建表失败导致下游 B 无法获得 A 的新结构，将 B 显式标记为 `BLOCKED_BY_UPSTREAM`（附上游失败模型 A 标识），不产生误导性缺列噪声；
   - 提供可单独调用的“编译模块”接口（不触发重算，不改动 PG 正式表，不改变模块 `ACTIVE` 状态）。

## 验证

- PostgreSQL 17.6 集成测试覆盖：
  - 上游删列、改不兼容类型：编译失败并列出模型/字段/SQL 位置，上游阻塞下游标出阻塞源，PG 正式表结构与数据零变动，且并发读正式表无排他锁阻塞；
  - 上游新增列 + 下游立即引用该新列：临时 Schema 空壳编译与 `EXPLAIN` 一次通过；
  - 上游仅加列而下游未改：编译通过；
  - 跨业务模块 `ref()` 报错，读取公共基础只读维表放行；
  - 循环依赖报错；
  - 编译成功/失败/异常中断后 `__dts_compile_*` 临时 Schema 均被彻底清理。

对应 `F8-AC02`、`F8-AC03`。当前未执行。
