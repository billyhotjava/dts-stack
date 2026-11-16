# F3/S6/T01 执行时限与线程上限

仅为本机源码实施证据，Task 保持 IN_PROGRESS。范围、批次/分区/水位固定、扫描成本估算及运行计划提交检查仍待实现。

## 实现

- 平台运行规格新增 `executionBudget(timeoutSeconds, threads)`；正式数据运行与结构部署均下发。配置项为 `dts.modeling.materialization.execution-timeout-seconds`（1～86400 秒）和 `execution-threads`（1～32）。默认 3600 秒、4 线程为执行器保护上限，不是客户现场容量承诺。
- Airflow 使用独立单调时钟截止时间；等待进程和续租不重置时限。耗尽后复用现有停止/等待机制，回传绑定本次运行的 `DBT_EXECUTION_TIMEOUT`，不把凭据到期时间当成执行时限。
- dbt 入口使用基础镜像已有 GNU `timeout`，独立覆盖等待 `flock` 与 dbt 执行；TERM 后最多 10 秒发送 KILL，显式传入 `--threads`。保留上一版本六参数入口且同样有有限默认上限；显式空值/零/越界值拒绝执行。提前退出 137 不直接断言超时。
- 新旧平台/Airflow/dbt 运行文件须按同一源码提交正式交付；本轮未构建镜像或更新部署目录。ARM64 需验证 timer 工具、进程组停止、数据库请求释放及失败事实回流；本机替身脚本不能证明真实数据库后端已取消。

## 本机验证

Java 6 类 / 37 项、Python 67 项通过（含真实 Shell 入口的 5 项预算测试），另通过 `bash tests/test_dbt_run_output_isolation.sh`。原有运行规格测试的上游扩选预期已改为精确选择，不重新计算外部上游。

共享工作区首次 Java testCompile 受另一个 session 的未提交 `FileSourceRowClientTest.java:79` 泛型错误阻挡；保留该工作，使用相同 HEAD 的临时隔离检出，仅复制本轮 F3 文件运行 Maven。受测 Java 文件已逐字节核对。3 项既有失败回报测试依赖本机不存在的 `airflow.exceptions`，广泛发现时报导入错误；未伪造 Airflow，独立可运行的 9 项通过，其余待远程补跑。

命令：

```sh
mvn -pl dts-platform -am -Dmaven.test.skip=false -DskipTests=false \
  -Dtest=ModelExecutionBudgetTest,RuntimeSpecExecutionBudgetTest,ModelMaterializationRuntimeSpecServiceTest,PlanOperationalRuntimeSpecServiceTest,ModelMaterializationRuntimeSpecInternalResourceTest,PlanOperationalRunServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
python3 -m unittest discover -s services/dts-airflow/extra/tests -p test_dbt_task_factory.py
python3 -m unittest discover -s services/dts-airflow/extra/tests -p test_dbt_execution_budget.py
python3 -m unittest discover -s tests -p test_dbt_execution_budget.py
python3 -m unittest discover -s tests -p test_dbt_runtime_startup.py
bash tests/test_dbt_run_output_isolation.sh
```

详细计数、源码校验和及未执行阶段见 [verification.json](verification.json)；图分析风险与限制见 [graph-results.json](graph-results.json)。GitNexus 增量刷新丢失了部分符号锚点，已用 `--force --index-only --skip-fts` 完整重建并复核。全仓流程仍受工具裁剪限制，零受影响流程不代表安全通过。

正式构建/交付包、容器部署、真实数据库/dbt/Airflow功能、真实页面验收：NOT_RUN。
