# T03：日常调度按模块运行、Airflow 互斥排队与范围补数

归属 [V225-F8/S2](README.md) · 类型为后端与 Airflow 调度开发 · 状态 `DRAFT` · 负责人和估算待安排。依赖 `S1/T02`、`T02`、决策 4。

## 产出

1. **按模块动态拉包运行（补齐 P1-3，彻底去掉“同步/切换任务”）**：
   - 改造 [dbt_task_factory.py](../../../../../../../services/dts-airflow/extra/dts_runtime/dbt_task_factory.py#L708) 与 `PlanOperationalRuntimeSpecService`，去掉定时 DAG 文件里写死的 `deployment_checksum`；
   - 每次定时调度触发时，Airflow `prepare_runtime` 向 `dts-platform` 请求该模块当前 `ACTIVE` 构建号对应的 `projectBundleChecksum` 与运行清单（仅受限于模块处于 `ACTIVE` 状态，不受未提交草稿或未构建新提交影响）；
   - 删除 [ModelRunPlanService.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelRunPlanService.java#L572) 的 `requireCurrentSelection`（“存在更新已核验模型即拒绝运行”）与 [ModelScheduleAutoFollowService.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelScheduleAutoFollowService.java) 自动跟随服务及其错误账本。
2. **Airflow 侧构建与日常运行真正互斥排队（补齐 P1-3）**：
   - 为每个模块配置单槽并发隔离（模块级 Airflow Pool `slots=1`）或在 `prepare_runtime` 中通过 Airflow Sensor / `AirflowRescheduleException` 等待模块构建锁释放（配可配置最大等待超时与过期锁回收），确保构建期间触发的定时运行进入**排队等待**状态而非直接标 `FAILED`；
   - 等待结束后重新校验模块状态：若模块变为 `ACTIVE`，拉取最新构建包自动续跑；若模块变为 `BUILD_FAILED`，明确中止本次日常运行并告警，禁止在损坏/未生效物理表上执行旧 SQL。
3. **默认全量与大明细表增量例外（D6）**：
   - 日常运行默认模块全量；仅允许 `S1/T01` 决策 4 批准的白名单大明细表启用 `INCREMENTAL`（强制校验三条件：明细层、业务键稳定、无物理删除），不满足条件的增量配置被拒绝；
   - 为白名单增量表配置定期全量校准周期与过期未校准告警。
4. **精准错误提示与范围补数收口**：
   - 运行阶段彻底移除“版本不一致”类报错；ODS 缺数时在运行记录和页面健康摘要中明确列出具体 ODS 表名、期望批次与当前状态，替换 [PlanExecutionHealthService.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/PlanExecutionHealthService.java#L329) 的误导文案；
   - 范围补数仅允许用于“源数据更正、口径未变”，按模块执行；执行前校验模块内各层日期字段和粒度一致，不一致则拒绝并引导改为模块全量；取消 [ModelChangeImpactPolicy.java](../../../../../../../source/dts-platform/src/main/java/com/yuzhi/dts/platform/service/modeling/ModelChangeImpactPolicy.java) 中“口径变更可用补数覆盖”的路径。

## 验证

- 单元测试、PostgreSQL 17.6 集成测试与 Airflow 任务工厂 Python 单元测试覆盖：
  - 存在未提交草稿或未构建 V2 提交时，定时调度照常按 `ACTIVE`（V1）动态拉包执行；完成 V2 模块构建后，下一次定时调度无需任何任务切换即自动跑 V2；
  - 模块 `BUILDING` 期间触发日常运行进入排队等待，构建变为 `ACTIVE` 后自动续跑；构建变为 `BUILD_FAILED` 后排队任务唤醒立即中止并告警；
  - 默认全量；非白名单或缺失三条件的表启用增量被拒绝；
  - 各层日期粒度不一致的范围补数被拒绝，口径变更无法走补数；
  - ODS 缺数提示精准指向具体 ODS 表与批次。

对应 `F8-AC04`、`F8-AC06`。当前未执行。
