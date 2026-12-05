# T03：离线 dbt 模型包导入与模块归属适配

归属 [V225-F8/S1](README.md) · 类型为后端开发 · 状态 `DRAFT` · 负责人和估算待安排。依赖 `T01`（决策 5）、`T02`。

## 产出

1. **导入预检适配模块与写方契约（D2、D7）**：
   - 在 [ModelSpecImportPreviewService.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/imports/preview/ModelSpecImportPreviewService.java) 中补充模块级检查：
     - 校验导入包内所有 `ref()` 仅指向本包/目标模块子模型或已登记的 ODS / 公共基础只读维表，跨业务模块 `ref()` 在预检阶段直接报 `BLOCKED`；
     - 保持并复用 S17 物理写方冲突检查（含目标模块内同名表与跨模块同名物理表冲突）；
     - 识别包内 `seeds/` 声明并纳入模块编译与构建资产清单。
2. **导入落地与三态快照衔接（D1、D7）**：
   - 在 [ModelSpecImportApplyService.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/imports/apply/ModelSpecImportApplyService.java) 中将导入结果按不可变已提交快照写入目标模块（`plan_id`），统一按单一逻辑版本号递增，保留 `DBT_MANAGED` 维护来源标记；
   - **保护未提交私有草稿**：重导新版 ZIP 包时，绝不静默覆盖或删除建模人员当前打开的私有草稿，而是标记该草稿基线已落后并在工作台提示对比；
   - **不自动改写正式表**：导入完成仅更新模块“最新已提交快照”，不自动触发 PG 正式表结构变更或全量重算，提示用户前往工作台执行“编译 / 构建模块”。
3. **多业务线合包拆分/归属处理（按决策 5）**：
   - 针对 `finance` 等包含多条独立业务线的存量离线包，按 `T01` 决策 5 落实方案（支持按包内连通分量/子集导入指定模块，或提供安全校验后的模型模块归属迁移接口，保证迁移前后无跨模块 `ref()` 残留且不破坏 S17 写方与历史账本）。

## 验证

- 单元测试与 PostgreSQL 17.6 集成测试覆盖：
  - 使用仓库现有离线交付包（如 `finance`、`eqp`、`pjm` 含 `seed`、`procurement`）验证预览、导入落地为不可变已提交快照；
  - 重导新版包时不覆盖私有草稿、不自动触发正式构建、不中断当前 `ACTIVE` 版本的日常调度；
  - 含跨模块 `ref()` 或物理表名冲突的非法 ZIP 包在预检阶段被阻断并给出明确指引；
  - 模块归属迁移（若决策 5 启用）后，原模块与目标模块均可独立编译构建。

对应 `F8-AC02`、`F8-AC07`。当前未执行。
