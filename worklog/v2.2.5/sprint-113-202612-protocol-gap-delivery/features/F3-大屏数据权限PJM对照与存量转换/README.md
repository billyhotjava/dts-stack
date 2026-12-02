# F3：大屏数据权限 PJM 部门编码对照与存量转换

> 当前复核状态为 **STAGE1_DONE（`4f6238c41` 二轮复核，待权威部门目录核对与实机验收）**。一轮发现的 PJM r8 ZIP 与 `delivery-manifest.json` 漂移已按当前源码重打包刷新；仍待在旧鲲鹏 `116.204.25.38` 正式包环境下结合 F5 权威目录与真实目标屏完成验收。下文保留原交付和验证记录，详见 [二轮复核报告](../../review/20261202-v2-gap-review-4f6238c41.md)。

- **标识**：`V225-F3`（承接 `v2.2.4` [Sprint 109 / F5/S4/T03](../../../../v2.2.4/sprint-109-202611-protocol-ui-review/features/F5-大屏数据权限与跨部门快速授权/stories/S4-查询与驾驶舱按范围执行/T03-PJM部门编码对照与存量目标屏平滑转换.md)）
- **归属**：[Sprint 113](../../README.md) · 分支 `v2.2.5`
- **对应验收用例**：[F5 测试方案](../../../../v2.2.4/sprint-109-202611-protocol-ui-review/features/F5-大屏数据权限与跨部门快速授权/assets/test-plan.md) 中的 **TC11、TC12、TC17、TC22**

## 1. 交付范围与实现摘要

### 1.1 PJM 部门编码精确对照（`dbt`：`worklog/v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/`）

1. **1:1 精确部门编码对照种子**：
   - 新增 [`seeds/pjm_dept_code_mapping.csv`](../../../../v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/seeds/pjm_dept_code_mapping.csv) 与 [`seeds/schema.yml`](../../../../v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/seeds/schema.yml)，在 [`dbt_project.yml`](../../../../v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/dbt_project.yml) 注册 `seed-paths: [seeds]` 及字段类型。
   - 覆盖 PJM 全部 10 个业务责任科室及主管/跨部门编码（`MDM`），并纳入 `dts-admin` 本地自建编码（`LOCAL_DTS`，强制 `DTS-` 前缀）；严格 1:1 等值对照，不做上下级层级递归。
2. **DWD / DWS 模型挂载规范编码与分子/分母保留**（保持原模型名与已有字段 100% 兼容，同步更新 `pm_schema_v2.yml` 强制契约）：
   - [`biz_dwd_project_node_v2.sql`](../../../../v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/models/dwd/biz_dwd_project_node_v2.sql) 关联 `pjm_dept_code_mapping` 挂载 `resp_dept_code`、`dept_mapping_status` 及 `project_code`；同期在 `biz_dwd_quality_issue_v2`、`biz_dwd_risk_info_v2`、`biz_dwd_tech_state_v2`、`biz_dwd_budget_v2` 及其对应 DWS 模型统一补齐 `resp_dept_code`。
   - [`biz_dws_progress_monthly_v2.sql`](../../../../v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/models/dws/biz_dws_progress_monthly_v2.sql) 扩展粒度至 `project_no × resp_dept_code × plan_month`，保留 `resp_dept_code`、`project_code` 以及 `completed_task_count`、`total_task_count`、`milestone_completed_count`、`milestone_total_count`，确保多部门合并与全所汇总按分子/分母精确重算，共同项目通过 `COUNT(DISTINCT project_code)` 不重复计数。
3. **构建期强校验与可复现验证脚本**：
   - [`tests/test_pjm_dept_code_mapping_valid.sql`](../../../../v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/tests/test_pjm_dept_code_mapping_valid.sql)（`severity='error'`）：对非法编码格式、非 `MDM`/`LOCAL_DTS` 来源、缺 `DTS-` 前缀、重复映射及事实表未映射部门在构建期直接报错。
   - [`tests/test_pjm_cross_dept_rate_recomputation.sql`](../../../../v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/tests/test_pjm_cross_dept_rate_recomputation.sql)（`severity='error'`）：核对跨部门汇总项目去重、分子/分母与 ADS 一致性。
   - [`tests/fixtures/verify_pjm_dept_mapping_and_rate_4375.sql`](../../../../v2.2.4/s10/datagovernance/03-modeling/pjm/dbt/tests/fixtures/verify_pjm_dept_mapping_and_rate_4375.sql)：固定 S-F5 16 行种子验证（A=4/10=40.00%、B=3/6=50.00%、A∪B 及全所=7/16=**43.75%**、共同项目去重=3、本地 `DTS-` 部门零数据到映射后可见、未映射检出）。

### 1.2 存量大屏部门绑定盘点与规范化转换引擎（`source/dts-analytics/`）

1. **可逆批次台账**：
   - 新增 Liquibase [`0058_screen_dept_binding_migration.xml`](../../../../../source/dts-analytics/src/main/resources/config/liquibase/changelog/0058_screen_dept_binding_migration.xml)（已在 `master.xml` 注册），创建表 `analytics_screen_dept_migration_record` 记录 `batch_id`、`screen_id`、`previous_version_id`、`migrated_version_id` 及 `previous_screen_updated_at`。
   - 新增实体 [`AnalyticsScreenDeptMigrationRecord.java`](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/domain/AnalyticsScreenDeptMigrationRecord.java) 与仓储 [`AnalyticsScreenDeptMigrationRecordRepository.java`](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/repository/AnalyticsScreenDeptMigrationRecordRepository.java)。
2. **盘点、转换与回退服务**：
   - 新增 [`ScreenDeptBindingMigrationService.java`](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ScreenDeptBindingMigrationService.java)：
     - `preview`：只读扫描未归档已发布大屏（含 `componentsJson`、`pagesJson` 与 `drillDown.levels`），分类为 `CONVERTIBLE` / `ALREADY_NORMALIZED` / `WHITELISTED_PUBLIC` / `CONFLICT` 并输出 SQL 差异预览。
     - `apply`：默认冲突即停（`abortOnConflict=true` 返回 `409 Conflict` 且零写入）；对干净目标屏去除部门可选块 `[[...]]` 并将 `= {{deptVar}}` / `= ${deptVar}` 规范为 `IN ({{deptVar}})`，生成新 `analytics_screen_version`（`current_published=true`），原布局、标题、大屏密级及已有共享权限完全不变；二次重跑 100% 幂等（0 差异）。
     - `rollback`：按批次将仍停留在迁移版本且未被后续编辑的大屏安全回退至 `previous_version_id`，对迁移后被重新发布或编辑过的大屏自动跳过并报告 `SKIPPED_EDITED_AFTER_MIGRATION`。
   - 新增 REST 入口 [`ScreenDeptBindingMigrationResource.java`](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/web/rest/ScreenDeptBindingMigrationResource.java)（`/api/analytics/screens/dept-binding-migration/{preview,apply,rollback,batches/{batchId}}`，兼容 `/api/screens/dept-binding-migration/...`），按管理/治理角色鉴权（未登录 401、普通员工 403）。
3. **运行态兼容收敛**：
   - 更新 [`ScreenPublishedQueryService.java`](../../../../../source/dts-analytics/src/main/java/com/yuzhi/dts/analytics/service/ScreenPublishedQueryService.java)：将 `resp_dept_code` 纳入严格编码列识别；在仅对已核验 `scope=ALL` 且未选部门筛选的场景下，将迁移后的非可选 `IN ({{deptVar}})` 条件中性化为 `1 = 1`，同时保持 `DEPTS` / `NONE` 全程 fail-closed。

## 2. 需求用例追溯（TC11 / TC12 / TC17 / TC22）

| 用例 | 验证内容 | 本机 Stage 1 证据 | 状态 |
|---|---|---|---|
| **TC11** | dbt 部门编码 1:1 映射、支持 `DTS-` 本地编码、未映射与非法编码构建期报错 | `PjmDeptCodeMappingAndRateTest` + 真实 PG 17.6 `dts-dbt:1.10.0` `dbt build`（243/243 PASS）及注入未映射部门负向测试（`test_pjm_dept_code_mapping_valid` FAIL=1 拦截） | Stage 1 PASS |
| **TC12** | 多部门合并与全所汇总按分子/分母重算完成率 = 43.75%，共同项目不重复计数 | `PjmDeptCodeMappingAndRateTest` + `ScreenDeptBindingMigrationPostgresIT#pjmSeedVerificationSqlRunsCleanlyOnRealPostgresAndConfirms4375Percent` + 真实 dbt `biz_dws_progress_monthly_v2` 实算（A=4/10=40.00%、B=3/6=50.00%、A∪B=7/16=43.75%、distinct_projects=3） | Stage 1 PASS |
| **TC17** | 存量大屏转换预览、冲突即停、首跑转换、幂等重跑、保留布局/标题/密级/权限与安全版本回退 | `ScreenDeptBindingMigrationServiceTest`（5/5 PASS）+ `ScreenDeptBindingMigrationPostgresIT`（3/3 PASS，真实 PG 17.6 + Liquibase 0001..0058 + MockMvc 全链路） | Stage 1 PASS |
| **TC22** | 本地 `DTS-` 部门零数据与映射后立即可见 | `PjmDeptCodeMappingAndRateTest` + `verify_pjm_dept_mapping_and_rate_4375.sql` 在 PG 17.6 验证 `DTS-LOCAL-SPECIAL` 0 行 → 映射后 1 行立即可见 | Stage 1 PASS |

## 3. 分阶段验证状态

| 阶段 | 状态 | 说明 |
|---|---|---|
| 源码与本机测试（含单元、契约、真实 PG 17.6 IT、真实 `dts-dbt:1.10.0` 构建） | **PASS** | `mvn test -Dtest="*DeptBindingMigration*,*Pjm*Test,ScreenPublishedQueryAndGrantScopeTest,ReportWordRendererTest"` 18/18 PASS（3 IT skipped without flag）；真实 PG 17.6 `ScreenDeptBindingMigrationPostgresIT` 3/3 PASS；真实 PG 17.6 `dbt build` 243/243 PASS + 负向阻断验证通过 |
| 正式构建 / ARM64 交付包（`116.204.25.38`） | **PENDING** | 待本轮代码收口后在旧鲲鹏 `116.204.25.38` 按 `imgversion.conf` 正式构建 |
| 容器部署（`/data/dts-stack`） | **PENDING** | 尚未执行 |
| 真实页面验收 | **PENDING** | 尚未执行 |

## 剩余工作与验收

以 F5 权威部门目录和同源正式模型归档为前置，在旧鲲鹏 `116.204.25.38` 正式部署后复验 TC11、TC12、TC17、TC22 并联动 `GAP-29` 真实驾驶舱验收。 [Sprint 113 补齐计划](../../remaining-work.md#3-f2f6-核心能力剩余清单)
