# T03：禁止新增 CONCURRENTLY 迁移

类型：后端/构建检查；负责人：后端（待指派）；状态：**READY**（D17 待确认，可先实现检查）。
初估：0.5 人日。
需求依据：R16；通用约束见 [F2](README.md)。
输入依赖：D17；C38 的允许清单。
输出消费方：T07/T08；之后所有新增 changeset。

## 目标

以后新增的 changeset 不再使用 `CONCURRENTLY`，在 `mvn test` 阶段自动拦截；已发布的 8 个文件不改。

## 技术设计

- 新增测试 `LiquibaseChangelogConventionTest`，dts-platform 与 dts-ingestion 各一份，参照现有 `*LiquibaseTest` 读取 changelog 文件的写法。
- 扫描本服务 `src/main/resources/config/liquibase/changelog/*.xml`；文件内容出现 `CONCURRENTLY`（不区分大小写，含注释）且文件名不在允许清单时失败。
- 允许清单（C38）：
  - platform：`20260724_05_dimension_definition_name_uniqueness.xml`、`20260725_02_catalog_tag.xml`、`20260731_01_relationship_graph_dependency_index.xml`、`20260815_01_model_release_candidate_published_history.xml`、`20260819_01_model_query_dataset_projection.xml`
  - ingestion：`20260801_01_ingestion_admission_dag_reconciliation.xml`、`20260801_05_ingestion_runtime_resilience.xml`、`20260828_01_ingestion_execution_command_idempotency.xml`
- 失败信息：文件名，以及“升级在停服务状态下执行迁移，请改用普通 CREATE INDEX；CONCURRENTLY 会等待同库其他服务的事务”。
- 允许清单只减不增；需要增加时必须在本 Feature 或后续 Sprint 记录决策。

## 验证

TC71：新增含 `CONCURRENTLY` 的测试 changelog 时失败；当前源码通过；允许清单中的文件不被修改（checksum 不变）。

## Definition of Done

两份测试进入正式构建的 `mvn test`；TC71 证据入 `it/`。

## 实际结果

尚未执行。
