# F3 运行恢复、上游预览与清洗提交编码批次

日期：2026-11-17。阶段：CODING。用户要求全部编码结束后再执行测试，本批没有执行测试；不标记任何 Task DONE。

## 已写入代码

- 运行收尾先锁定现有 dispatch 行，再处理终态；重复或乱序成功/失败回调返回已保存结果，不按调用参数伪报成功或改写终态。
- 现有 pipeline run 行新增 `operational_output_claim_key`。受控写入按数据源、数据库、产出表名冻结占用，数据库唯一索引跨计划/租户/环境标签处理冲突。当前省略 schema，属于保守互斥；不是新的物理对象或资产台账。正常终态释放占用，UNKNOWN 保留。
- 物理观察与逐模型 BUILT 状态通过 `PlanOperationalRunEvidenceService` 同一元数据事务提交。仓库探测在事务外完成，结果同步失败先记录待核验，不抢先将未确认结果全部判失败。
- 平台物化的事务标记记录实际 `invocation_id`；`ModelCommittedOutputRecovery` 按固定六项版本、运行组和计划校验和查找已提交模型，并重新探测物理结果。结果文件缺失不直接清除已提交成功事实；无法核对时保留 UNKNOWN。
- 生产执行输出 `input_receipt.json`，记录实际复制的来源/上游行数与时间；服务端核对输入计划、批次和总行数预算。只读试算继续使用独立 `trial_results.json`。
- 停止确认分为本次进程组停止和数据库会话停止。Airflow 传递 `stoppedLeaseId`；平台使用同一固定目标及凭据版本确认本次 application_name 的数据库会话结束，再清理本次临时命名空间。过期 tmpfs profile 不作为“已停止”的证明。
- `stop-process` 通过进程组而非仅首进程确认退出；识别受控执行命令与本次租约，停止与启动继续共享锁和取消标记。超过两天且不存在 profile/执行状态的技术标记会清理。
- 停止恢复请求保存在原 dispatch 行，由 `ModelRunRecoveryService` 交给独立技术 DAG `dts_model_run_recovery`。每个请求使用确定的 DagRun id；已执行失败的恢复不自动再次运行。恢复只停止、清理和核对提交，不生成新业务执行。
- 运维原页面补“重新确认停止”。STOP_RUN / RECOVER_RUN 与 RUN_NOW 分开判断，运行期间仍能停止；权限仍由发布运维角色、规划与绑定权限检查。每次明确的新恢复请求使用新 UUID，网络结果不明的同次提交重用 UUID。
- 受控项目副本移除默认 `ensure_date_helpers` 初始化钩子，其他工程执行钩子或模型授权/执行钩子明确拒绝。原部署工程不变；必要初始化仍属于结构部署。受控 SQL 继续复用现有纯表达式业务宏解析器。
- 节点预览支持已固定实现的 UPSTREAM_MODEL，复用来源权限和脱敏策略；规划与缓存检查精确的数据版本，在同一读取事务中先锁关系，再核对事务标记。先取样后转换，实际上游输入计数和查询成本受预算限制，页面展示本次上游模型/加工/数据运行版本。
- 预览缓存同时检查实现修订号与校验和；分区表原行定位同时使用 tableoid/ctid，不把不同分区的同一 ctid 当作同一来源行。
- 清洗表达式对非 NULL 且解析失败的日期/金额/时间拒绝提交，保留正常 NULL；需要把空字符串当作空值时显式使用 EMPTY_TO_NULL。底层容错解析器仍可返回 NULL，由统一表达式层区分非法值与正常空值。内部错误只携带稳定原因及长度，不携带原文。
- 指定顺序的去重、画布 DEDUP、ROW_NUMBER 及逐行累计窗口增加实际排序组合唯一性检查；RANK/DENSE_RANK 保留业务并列。旧平铺去重 SQL 保持原有生成形态，新的受控运行要求先补齐排序；旧清洗/排序编译产物缺少相应检查时要求重新编译部署，不原地替换历史包。

## 接口与运行文件

- `POST /api/modeling/plans/{planId}/execution-bindings/{bindingId}/runs/{groupId}/recover`，请求 `{requestId}`；原 cancel 入口保留。
- `GET /api/internal/modeling/execution-bindings/run-groups/{groupId}/recovery/{requestId}` 仅供成对认证的 dts-airflow 服务读取非敏感恢复身份。
- 现有 finalize / trial-finalize 增加可选 `stoppedLeaseId`；旧构造入口保留，新受控运行缺少确认时保持 UNKNOWN。
- 运行文件沿用 `services/dts-dbt/run-model-build.sh`、`run-with-plan.py`、`services/dts-airflow/extra/dts_runtime/dbt_task_factory.py` 和既有 DAG 原子写入入口；不新增镜像标签、现场补丁或业务运行台账。

## 迁移及待验证

`20261116_20_model_run_plan.xml` 增加 output claim、恢复请求及并发索引的 changeset。应用前要求无存量活动 OPERATIONAL_RUN，避免旧运行缺少占用键；索引使用 CONCURRENTLY，失败的无效索引需按正式迁移恢复流程处理。回退前同样需要停止并确认活动运行。此处仅编写迁移，未应用数据库。

最新本机主代码编译：`mvn -pl dts-platform -am -Dmaven.test.skip=true -DskipTests=true compile`，BUILD SUCCESS，2026-11-17 01:35:03 +08:00，日志 `/tmp/f3-coding-run-recovery-compile.log`。前端只运行指定文件的 Biome format。

测试、测试源码编译、浏览器、真实数据库/进程故障、正式构建/交付包、部署与页面验收均未执行。本批新增依赖需要在统一测试阶段同步测试装配；旧解析“非法值返回 NULL”的表达式级预期需按本次明确提交语义调整，不能改写底层容错解析器的既有规则来掩盖差异。

GitNexus 编辑前影响记录在 `/tmp/f3-*-impact.log`：项目组装服务 HIGH（27 个直接引用、58 个关联符号）；共享前端 API File CRITICAL（51 个直接引用、160 个关联符号，实际只扩展动作类型）；其余相关类 LOW/MEDIUM。Python/Shell/内部 REST 部分为 UNKNOWN，已核对入口调用及认证，不视为无影响。后续提交前仍需重新进行完整变更分析。

任务台账同步为 40 IN_PROGRESS、17 DRAFT、0 DONE。剩余编码仍包括完整物理对象/DDL 维护方、物理版本对接 F2、迁移回退、按版本范围的模块事实、历史批次及更正/删除、参考码表、ODS 发起与版本关系图谱，以及相应测试代码与交付资料；本批不声称这些范围完成。
