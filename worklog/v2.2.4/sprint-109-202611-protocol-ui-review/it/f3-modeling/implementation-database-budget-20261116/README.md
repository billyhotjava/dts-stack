# F3/S6/T01 数据库语句超时补充

在执行进程时限之外，受管 dbt 入口为本次进程设置 `PGOPTIONS`，把已校验的执行秒数转换为毫秒，设置 `statement_timeout` 与 `lock_timeout`；不继承可禁用时限的同名容器环境值。参数不含凭据。`run`、`build` 和建结构入口均使用这一设置。

已检查 `builds/dts-dbt/requirements.lock` 中固定的 `dbt-postgres==1.10.0` wheel，下载哈希与锁文件匹配。适配器通过 psycopg2/libpq 建立连接，仅当 profile 非空 `search_path` 时显式传入 `options`；当前 `DbtRuntimeProfileLeaseService` 生成的受管 profile 不设置该字段，因此不会覆盖 `PGOPTIONS`。将来扩展 profile 时必须保留此约束或合并连接选项，不能只看环境变量存在就声称 SQL 时限已生效。依据：[PostgreSQL libpq 环境变量文档](https://www.postgresql.org/docs/current/libpq-envars.html)、[固定适配器官方发布包](https://pypi.org/project/dbt-postgres/1.10.0/)。包地址与校验和见 [verification.json](verification.json)。

本机使用实际 Shell 入口和替身 dbt 验证：2 项连接参数测试、5 项执行预算测试、7 项启动测试通过，运行产物隔离脚本通过。覆盖继承环境中 `statement_timeout=0` 被替换、最大秒数转换不溢出、超时停止进程组及等待执行锁计时。

每条 SQL 的时限不能代替总运行范围、扫描预算，也不证明到达总运行截止时间时 PostgreSQL 后端已立即停止。真实 PostgreSQL/dbt/Airflow 下的超时、取消、连接释放和成功事实保留仍须在 84.99 验证。本轮无真实数据库测试、正式构建、部署或页面验收；S6/T01 仍为 IN_PROGRESS。
