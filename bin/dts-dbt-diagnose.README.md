# dbt 现场诊断（鲲鹏 / 麒麟 OS）

现场使用 `dts-dbt-diagnose.sh`。主机需要 Bash 4.3+、Docker 和 GNU 系统命令，不需要 Python、jq 或联网安装。工程校验、线程探测和 Airflow 元数据查询使用运行中产品容器自带的 Python；容器探针不可执行时会记录 INCOMPLETE，并继续其他检查。原 `.py` 文件保留为历史参考，新 Shell 文件可单独拷贝使用。

```bash
# 基础诊断：不指定运行，不自动选最新失败任务
bash /root/Downloads/20261108/dts-dbt-diagnose.sh

# 已知 Airflow job：定位该 job 对应的 dbt_build
bash /root/Downloads/20261108/dts-dbt-diagnose.sh --job-id 835

# 已知精确 DagRun
bash /root/Downloads/20261108/dts-dbt-diagnose.sh \
  --dag-id dts_release_build_postgres_primary --run-id 'manual__实际运行ID'
```

默认部署目录为 `/data/dts-stack`，可用 `--stack-root` 指定。默认日志为 `/var/tmp/dts-dbt-diagnose-时间-pid.log`，终端会打印实际路径。`--output` 可指定日志文件，但路径必须不存在；日志权限为 0600。`--help` 显示全部选项。

检查内容包括 Docker/内核/系统版本、KySec/SELinux 状态、内存/磁盘/inode、镜像声明与实际 ID、seccomp、挂载和跨容器目录可见性、线程/cgroup/ulimit、自检程序、运行脚本和公共宏校验值、精确任务状态与日志标记，以及本次工程与产物。`--reference-root` 可比较同版本正式包，`--expected-dbt-image-id` 可比较正式交付镜像 ID。未提供这些依据时，对应项标记 SKIP，不表示交付一致性已证明。

只创建本次诊断日志，不构建模型、不重启服务、不安装依赖、不修改配置。Airflow 查询使用只读事务；不读取 profiles 或 XCom。日志仅保留白名单元数据、固定错误码和统计标记，不保存原始日志、SQL或密码。单项默认超时30秒；Docker 客户端超时不保证容器探针同时终止，探针自身采用有界扫描和读取。

退出码 0 表示未发现 FAIL/INCOMPLETE；1 表示发现 FAIL；2 表示采集不完整或参数错误。WARN/SKIP 需要人工核对。KySec 开启或线程失败本身不能单独认定故障原因。

新版运行产物按 `.dts-run-artifacts/<runGroupId>` 检查，缺少精确运行身份时不回退到旧 target。历史运行的产物可能已经清理，或者来自旧目录布局；缺失记录不能单独证明当时没有启动 dbt。应结合该次任务日志、时间、generated_at 和 invocation_id 判断。`--latest-project` 仅按工程目录时间选排查线索，不能证明与失败任务有关。

开发侧验证：

```bash
bash -n bin/dts-dbt-diagnose.sh
bash tests/test_dbt_diagnose_shell.sh
python3 -m unittest discover -s tests -p 'test_dbt_diagnose_shell_probes.py'
```

最后一项为开发侧探针回归，现场执行 Shell 无需运行开发测试。
