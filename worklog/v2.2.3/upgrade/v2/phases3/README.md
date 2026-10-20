# 一键处理 platform / ingestion 的旧库升级阻塞

适用：v2.2.3 已安装；停机一致性复制的 06patch PG 已能正常启动；其他组件可启动，platform / ingestion 卡在旧建模、旧 dbt selector 的 Liquibase 退役迁移。旧 Airflow/dbt 工作流确认废弃，大屏、用户及实体业务表必须保留。

这是新增的统一入口，**当前只生成源码并完成离线测试，尚未在重建环境执行**。两台环境由操作者重建，收到通知后再做真实旧库及容器验证。

## 文件与前提

入口：`01-fix-platform-ingestion.sh`。鲲鹏 ARM64、麒麟 OS，使用 root、Bash 4.4+、Docker、离线可用的 Compose、GNU 常用命令和 gzip；无需宿主机 Python、Java、jq、psql，也不联网安装或拉取镜像。

保留完整正式工具附件的 `upgrade/` 目录，**不要只复制这个入口文件**。它直接复用 phase2 的 07 归档脚本、01/02 清单采集与比较脚本及五份 SQL；缺少附件会在停服务之前提示具体缺失文件。无需第一阶段设置文件、完成标记或逐个运行先前编号脚本。

正式工具包须在本次新增文件提交后，通过开发目录的 `package-upgrade-tools.sh` 生成；原来不包含 phases3 的包不能代替新包。执行前在附件根目录校验 `SHA256SUMS`、核对 `SOURCE_COMMIT`。本次没有修改现有 phase1/phase2 实现、应用代码、镜像或部署配置。

目标默认 `/data/dts-stack`，项目默认部署目录名；现场有自定义项目名或 override，须显式带全 `--project` 和重复的 `--compose-file`。脚本只识别该正式项目，核对 PG 部署标签、实际 Compose 和两项正式 imgversion.conf 镜像；同名 tag 的实际 Image ID 记录后固定。现存镜像的源码 SHA 仍需以原交付记录核对。

## 先检查

```bash
export DTS_PHASE3=/data/dts-upgrade-tools/upgrade/v2/phases3
bash "$DTS_PHASE3/01-fix-platform-ingestion.sh" check
```

只读预览和诊断清单；创建部署目录外的新证据目录，不停服务、不改数据库。屏幕只输出进度和日志位置，完整错误在证据目录。检查失败时按 `FAILED stage=...` 找对应日志，不连续重试执行模式。

## 一条命令执行

维护窗口先冻结用户入口、上游回调和外部数据库写入，保留升级前 PG 冷备、旧配置及旧镜像。确认当前是新节点上的旧库副本，旧模型与调度允许退役。**`apply --yes` 同时表示上述确认，并允许短时停止同项目除 PG 外的服务。** 没有外部冻结时不能以清单 MATCH 宣称完整一致性。

```bash
bash "$DTS_PHASE3/01-fix-platform-ingestion.sh" apply --yes
```

非默认现场示例：

```bash
bash "$DTS_PHASE3/01-fix-platform-ingestion.sh" apply --yes \
  --target /data/newdts --project newdts \
  --compose-file docker-compose.legacy.yml \
  --compose-file customer.override.yml --timeout 900
```

执行顺序：

1. 检查完整工具、PG、镜像和旧配置适用性，记录原运行服务；检查失败不停止服务。
2. 保留 PG，停止该项目其余运行服务；ingestion/platform 即使正处于重启循环、不在运行列表中，也显式停止并确认已停，防止清理期间被重启策略拉起。保存当前 `.env`、Compose、版本配置和 Image ID。项目锁防止同时运行两个入口。
3. 经 PG 容器导出**整个集群的数据库和角色**为 `pg-cluster.before.sql.gz`，执行 gzip 与 SHA256 校验；采集大屏、用户、Keycloak、分析依赖和身份附加清单。
4. 复用 phase2/07：额外备份 `dts_platform`，事务归档并清理支持范围内的旧建模元数据、两类旧资产关系和旧 selector。保留采集任务、业务实体表、Liquibase 历史及其他业务数据。
5. 比较五份保留清单。全部 MATCH 才恢复原本运行的依赖服务，并等待其就绪。
6. 先启动 ingestion，healthy 后启动 platform；只使用本地已核对镜像、`--no-build --no-deps` 和原正式 Compose，不重跑 init。
7. 核对三个退役 changeset 为 EXECUTED/RERAN，拒绝 MARK_RAN 或缺失记录。
8. 按实际 Compose 的 depends_on，启动因 ingestion/platform 不健康而未创建或未运行的下游服务（如 dts-platform-webapp），Airflow 及只经 Airflow 依赖的服务除外；结果在 `dependents.tsv`。
9. 恢复执行前在运行的 Airflow 服务（webserver/scheduler/triggerer），全部就绪后才写 COMPLETE，结果在 `airflow.tsv`。不改 DAG 暂停状态；新部署只带新版 DAG 文件，旧库里已无文件的 06patch DAG 不会被调度。需要先人工核对 DAG 再启用时加 `--hold-airflow`，Airflow 保持停止，`airflow.tsv` 记为 held。

除第 8 步的下游服务外，原本停止的其他服务继续停止。迁移期间 Airflow 保持停止（列表在 `held-services.txt`），由第 9 步恢复。MDM 和其他外部写入仍依赖维护冻结。入口不重置 Airflow 库、不删除 PG 目录、不修全栈权限、不改 Liquibase 校验和、不临时替换应用文件。

## 结果、失败和回退

默认每次生成全新 `/data/dts-upgrade-evidence/phases3-时间-PID/`，包含数据库备份、私有现场配置、镜像清单、五项对账、两容器日志及迁移记录。可用 `--output /绝对路径/全新目录` 指定，不覆盖已有结果，不放部署目录或其父目录。

- `CHECK PASS`：仅预览通过；诊断副本不能冒充冻结验收。
- `PASS` 和 `COMPLETE`：本次两容器、下游服务及恢复的 Airflow 健康、迁移执行且准备前后五项指纹相同；不代表大屏浏览器验收完成。
- `FAILED stage=...`：保存全部证据，按阶段检查。备份失败不会进入清理；清理/对账失败不会启动应用；后续启动失败不自动回滚数据库或盲目恢复调度。

`preview.log`、`prepare.log`、`comparison.log`、`dts-ingestion.log`、`dts-platform.log`、`dependents.start.log`、`airflow.start.log` 对应主要失败阶段。中断留下项目锁时，核实相关进程已结束并审查证据后，再人工处理 `lock-path.txt` 对应的**空锁目录**；不要删除数据或证据。日志/备份可能含业务数据与密钥，保持 root 私有。

全集群逻辑备份不能代替经过演练的整机回退。尤其需要退回 06patch 时，使用原版本匹配的 PG 冷备、旧配置和旧镜像；不要直接让旧应用连接已完成新迁移的库，也不要向运行库直接灌回逻辑备份。保留 `.env`、MDM、上传资源的接续仍是独立工作，本入口不自动合并配置。

环境重建完成后，先真实执行 check，再在确认的维护窗口验证 apply、原用户登录、已有大屏链接、图表查询、资源与权限。当前新增脚本尚未完成这些实测。
