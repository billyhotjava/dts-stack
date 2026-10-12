# F6：Legacy 与迁移代码限期清退

**优先级**：P1；**状态**：DRAFT；**阶段**：M3
**修订**：2026-10-12；**源码基线**：`c9377b342`；**负责人/容量**：待安排

## 1. 目标

每一层"兼容旧数据或旧接口"的代码，都会让测试、门禁和新功能多一个分支。本 Feature 给所有 legacy 和迁移代码设定截止期：**一次性迁移 → 核验 → 冻结 → 下一个版本删除**。

## 2. 现状证据

- 迁移类：`ModelContextMigrationService`、`authoring/ModelAuthoringMigrationService`、`JpaLegacyCodeSetMigrationAdapter`/`LegacyCodeSetMigrationPort`、`goldenchain/modeling/GoldenChainDbtMigration*`（5 个类）、`imports/converter/LegacyTsvModelPackageAdapter`。
- 兼容模式：`ModelSpecContract.CompatibilityMode.LEGACY_READONLY`；`LegacySourceRef`、`LegacyStandardRef`、`LegacyRefs` 等 record。
- 表：`modeling_authoring_migration_batch/item`、`modeling_dimension_definition_legacy_map`、`modeling_dimension_definition_migration_batch`、`modeling_dbt_artifact_legacy_orphan`、`modeling_legacy_api_usage`、`modeling_legacy_object_migration(_batch)`、`modeling_legacy_plan_mapping`、`modeling_model_context_migration_batch/evidence/issue`。
- `service/modeling` 中有 33 个文件、共 136 处出现 legacy 字样。
- 已有退役先例：`20260719_07_legacy_object_retirement.xml`、`20260801_01_retire_legacy_semantic_modeling.xml`。

## 3. Task

| ID | 产出 | 类型 / 角色 | 依赖 | 估算 | 状态 |
|---|---|---|---|---|---|
| [T01](T01-Legacy清单与退役判据.md) | 清单、判据、截止版本 | 设计 / 后端 | F0-T02 | S | DRAFT |
| [T02](T02-一次性迁移执行与核验.md) | 存量迁移执行和核验报告 | 开发+运维 / 后端 | T01 | M | DRAFT |
| [T03](T03-LEGACY_READONLY模式与Legacy引用处置.md) | 去除兼容模式和 Legacy 引用 | 开发 / 前后端 | T02 | M | DRAFT |
| [T04](T04-Legacy代码与表删除.md) | 删除代码和表（前向 changeSet） | 清理 / 后端 | T02、T03 | M | DRAFT |

## 4. 完成标准

- [ ] `service/modeling` 中的 legacy 字样降到 10 处以内（只剩迁移历史注释或审计字段）。
- [ ] 迁移和 legacy 表全部删除或改为只读归档表。
- [ ] 测试环境和离线环境的存量数据在迁移后通过核验。

## 5. 当前状态

NOT_RUN。
