# Sprint 109 F2/F3 复审修复（2026-11-18）

后续合并与容器更新已完成，见 [合并与部署记录](../f2-f3-merge-deploy-20261118/README.md)。以下保留本次修复阶段的原始验证边界。

基线：`v2.2.4@73365c42e0f08226e7491a072347662d53625ba8`。本次在本机独立 worktree `/tmp/s109-f2-f3-review-fix` 完成，未合并或覆盖主工作区其他会话的修改。

## 修复结果

- 平台不再直接查询 `ingestion_task`、`ingestion_execution`、`ingestion_task_revision`。接入服务新增 `POST /api/ingestion/internal/ods-maintenance/observations`，每批最多 500 个查询范围，只允许 `ROLE_SERVICE_DTS_PLATFORM`；通过一条批量 SQL 返回当前绑定、最近执行和指定物理表版本的最近批次。
- 观测响应仅包含白名单中的模型/目标标识、执行编号、校验和、封存标记、行数、状态、完成时间和字段溢出标记。凭据、运行快照、原始错误值及业务数据不外传。平台继续用自己的模型版本、构建候选、目标表和回执记录校验这些观测，保留最新失败覆盖旧成功、物理版本隔离和租户/环境隔离语义。
- `ModelProgressObservationRepository`、`OdsPreparationRepository` 和回执轮询均使用服务观测；接入不可用时，展示明确读取失败或让准入失败向上传播，不能借用旧成功。回执轮询每轮最多扫描 100 个目标，通过一批观测跳过已有回执，再按原流程验证并确认一个待处理目标；游标可越过没有待处理项的窗口。
- 手动运行恢复关联改为 `rp.consumed_run_group_id = d.id`。真实 PostgreSQL 回归验证未消费任务不领取、已消费任务使用原运行组恢复、同一时刻不重复领取。
- 工作台状态筛选使用 `NOT_READY/PROCESSING/READY/NEEDS_ATTENTION`，调用现有状态计算，在筛选后计数和分页；无规划草稿也按后端返回的四态筛选。移除设计版本旁重复的旧状态徽章，概览和关系图的模型状态使用相同后端事实。失败请求不会保留旧成功。
- 状态筛选每次最多计算 500 个候选模型，超过时明确提示先按部门、数据域或关键词缩小范围；无状态筛选的原分页不受此限制。筛选激活时持续刷新，覆盖空结果和已就绪项的状态变化。
- 接入向导将“已归档”改为“已删除或不可读取”，通过 GitNexus rename 预览更新 `modelTargetUnavailable` / `MODEL_TARGET_UNAVAILABLE_MESSAGE` 的定义、调用和测试；目标选择器去掉模型定义的草稿/发布标签。
- Java、JSON Schema 和 TypeScript 的模型定义状态均收敛为 `DRAFT/PUBLISHED`。鲲鹏库只读统计为模型 25 个 DRAFT、46 个 PUBLISHED，设计修订 42 个 DRAFT、67 个 PUBLISHED，没有三个被移除的中间态；没有迁移或改写历史设计修订。

## 发布候选状态的核对结论

`ModelLifecycleContract.DeliveryStatus` 是发布候选的内部操作流程，仍被构建、质量检查、评审、发布及回滚调用，不能直接替换成用户看到的模型四态。比如 `transitions()` / `allowedActions()` 以及 `ModelReleaseCandidateApplicationService` 使用它决定合法操作。此次保留这套真实在用的内部流程；用户可见的模型当前状态统一由 `ModelCurrentProgressResolver` 裁决。`ModelCurrentProgressQueryService.runState()` 对 `BUILT` 等运行阶段的处理也仍承担真实运行状态转换。

其他模块的规划、指标、标准、质量规则、资产归档状态不属于本次模型状态清理。

## 验证

| 检查 | 结果 | 证据 |
| --- | --- | --- |
| 标准 Maven 编译全部平台/接入测试源码，并运行本轮定向测试 | 平台 57 项、接入 14 项通过，无跳过 | [Maven](evidence/maven-final-tests.log) |
| 前端组件、服务、关系图、概览、向导与 CSS 降级测试 | 15 文件、144 项通过 | [Vitest](evidence/frontend-tests.log) |
| 文件接入源码契约（Node test runner） | 4 项通过 | [源码契约](evidence/frontend-node-contract.log) |
| `pnpm build`（默认 `LEGACY_BROWSER_BUILD=1`） | TypeScript 与 Chrome 95 目标构建通过 | [构建](evidence/frontend-build.log) |
| 首次缺陷复现 | 缺失接入私有表和手动恢复错误列两个 PostgreSQL 用例失败 | [修复前](evidence/red-postgres.log) |
| 扩展 ODS 准备回归 | 19 项中 8 项失败；从基线提取相关生产类和原测试重新编译后复现同样 8 项，失败集合一致 | [对比](evidence/baseline-comparison.json)、[基线](evidence/ods-preparation-exact-baseline.log)、[修复树](evidence/platform-tests.log) |

主要 PostgreSQL 用例不创建任何接入私有表，验证平台仅依赖自身表和服务观测；接入侧用例验证最新批次、封存/校验和、零行成功、环境及物理表版本隔离、敏感内容不外传，以及批量请求边界。接口权限测试验证普通用户、操作管理员和 Airflow 服务不能读取此端点。

扩展回归的八项既有失败涉及 ODS 归属、删除模型后的表名继承和重建保护，不在本次状态/服务观测修复中扩大修改。不能据本轮结果声称全仓全部测试通过。

### 主要命令

```sh
# 在临时 PostgreSQL 17.6 数据库 f2_ods_probe 中设置 DTS_F2_PG_URL / USER / PASSWORD 后：
mvn -f source/pom.xml -pl dts-platform,dts-ingestion -am -Dspotless.skip=true -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ModelProgressObservationRepositoryPostgresIT,PlanManualRecoveryPostgresIT,ModelCurrentProgressResolverTest,ModelCurrentProgressQueryServiceTest,OdsIngestionObservationClientTest,ModelWorkbenchCatalogQueryServiceTest,ModelReleaseCandidatePreflightServiceTest,ModelLifecycleImportedDbtImplementationTest,OdsObservationPostgresIT,OdsReadinessEvidencePostgresIT,OdsObservationResourceSecurityTest test
cd source/dts-platform-webapp
pnpm build
node --experimental-strip-types --test src/pages/foundation/access/FileAccessStep.source-contract.test.ts
```

`spotless.skip=true` 用于避免 Maven 自动格式化整个仓库；没有排除测试源码编译。测试容器均由本轮创建并在完成后停止删除，未使用现场数据库或已有运行容器。

## 影响分析与交付边界

GitNexus 绑定主仓库索引 `73365c42e`，变更分析显式使用本修复 worktree。运行派发仓库风险 HIGH（17 个直接引用），模型契约整体风险 CRITICAL（118 个直接引用），已预警并将改动限定为错误列和定义枚举。`OdsCurrentBatchSql` / `ModelStatus` 等 UNKNOWN 结果通过源码消费点检查和编译、行为回归补充，未当成“无影响”。

提交前变更分析列出 98 个已索引符号、8 条受影响流程，风险 HIGH；`partial=false`、`truncated=false`，已按实际修复 worktree 完整检查（见 [分析结果](evidence/detect-changes.json)）。新增端点不在基线索引中，另以逐文件审查、编译和接口权限/数据回归补验。归档日志仅去掉行尾空白。

本轮完成源码和开发期测试，尚未执行 ARM64 正式镜像/交付包构建、容器部署或真实页面验收；没有修改镜像标签、部署目录或现场业务数据。远程验收须待修复与其他会话工作合并、提交推送后，从同一干净 SHA 正式构建，再按仓库发布流程执行。
