# DTS Addax 6.3.0 升级与验证

发行包取自 [上游 6.3.0 release](https://github.com/wgzhao/Addax/releases/tag/6.3.0)。正式镜像由本分支 `imgversion.conf` 指定；包名、大小、下载地址和 SHA-256 以 `builds/offline-deps.manifest` 为准。已有 6.0.8 环境和历史任务不会因构建镜像而升级。

## 兼容性

- 保留 DTS Excel reader：已有任务依赖物理源行号、多工作表、解压限额和无效文件必须失败。这不是原生 6.3.0 Excel 流式 reader，不宣称获得该 reader 的大文件内存收益。
- 保留托管 CSV 的逻辑记录号、空值和预算，以及 PostgreSQL 严格类型和日期绑定。普通 JDBC 写入保留上游按目标位宽绑定 bit 和显式绑定 PostgreSQL 对象类型的行为。
- 上游启动脚本不再注入 `curr_date_*`、`curr_datetime_*`、`biz_date_*`、`biz_datetime_*`。切换前核对现场保存的任务模板、生成的 DAG 和自定义 transformer；历史业务日期应由调用方显式提供。不要用当前日期代替补跑日期。
- 检查现场显式配置的 Addax 镜像与已发布任务的运行时镜像快照。不要批量改写快照或把旧 tag 指向新镜像。

## 开发验证

本机验证使用 OpenJDK 17、真实发行包及 DTS 编译的插件，PostgreSQL 17.6 为临时测试实例。可用下列命令重跑；路径指向已按 Dockerfile 装入补丁的引擎目录。

```sh
python3 tests/test_addax_postgres_roundtrip.py /path/to/patched-6.0.8 /path/to/patched-6.3.0
ADDAX_RUNNER_JAR=/path/to/addax-env-runner.jar python3 tests/test_addax_postgres_roundtrip.py --check-bits /path/to/patched-6.3.0
```

两版对照：合法 CSV 写入和同一历史输入重跑均提交 2 行、引擎报告 2 条且 0 错；数据库中的日期、精度、NULL 和逻辑行号一致。非法日期作业失败且暂存表为空。6.3.0 另验证了 PostgreSQL 到 PostgreSQL 的 boolean、带前导零的 bit(3) 和 JSONB。以上是引擎与 runner 验证，不等于 Airflow 调度、DTS 审计或业务页面验收。

## 正式构建与回滚边界

在已同步且干净的 ARM64 工作区运行 `builds/offline-deps.sh import /path/to/addax-6.3.0.tar.gz`、`builds/offline-deps.sh verify dts-addax`。随后设置 `DTS_BUILD_EXPECTED_SHA` 为本次已推送完整 SHA，执行 `builds/dts-build.sh --legacy --image dts-addax`。使用构建清单核对 tag、源码 SHA、镜像 ID、镜像归档校验和，再运行 `bash tests/verify_offline_runtime_images.sh --airflow '' --dbt '' --addax dts-addax:6.3.0`，只验证本次构建的 Addax。

构建和隔离验证不改部署目录。正式切换另行确认；保留原交付配置、6.0.8 镜像及 ID。若需回滚，恢复原配置和对应镜像，勿覆盖旧标签。
