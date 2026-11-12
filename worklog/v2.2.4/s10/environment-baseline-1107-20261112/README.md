# 25.38 模拟现场环境：1107 基线同步记录

日期：2026-11-12。116.204.25.38 已通过正式升级入口同步到 116.204.84.99 当时运行的 1107 基线，保留测试服务器自己的域名、配置、数据库和业务数据。

## 环境分工

| 主机 | 用途 | 目录 |
| --- | --- | --- |
| 116.204.84.99 | 开发、测试源码、正式构建和出包 | /opt/prod/s10/v2.2.4，分支 v2.2.4 |
| 116.204.25.38 | 模拟客户现场，接收正式交付包做升级回归 | /data/dts-stack，Compose 项目 dts-stack |

25.38 为 linux/arm64，Docker 18.09.0、docker-compose 1.29.2，使用 docker-compose.legacy.yml。后续开发代码不直接覆盖此测试基线，升级必须明确选择交付包。此次未编译应用、未构建新镜像，未运行 init.sh，也未清理模型或业务数据。

## 交付来源和校验

- 原始 1107 正式运行文件：84.99 的 /root/Downloads/20261108/release。受管理运行文件与源环境当前部署文件逐项比对一致；复制前核对原交付校验和。
- 镜像：导出源环境实际配置的 9 个 DTS 镜像，逐项记录 ID、架构和源码提交。基础设施镜像 ID 原已一致。
- 同步归档：84.99 的 /var/tmp/dts-1107-sync-xy1n1y3q/dts-1107-environment-sync.tar.gz。
- 归档 SHA256：`60d7a6133f3423656ba55b8fd7aff6fefea070192deba6c8a3a0319b7a1939a7`。
- 目标归档：25.38 的 /var/tmp/dts-1107-baseline-backup-dgkwp2yh/incoming-1107.tar.gz，传输后核验 SHA256。
- 完整镜像来源见 [images.json](images.json)。1107 基础包及当天正式补丁包含多个源码提交，不能以一个提交代表全部镜像。基础包提交为 96361d08dcf203883ae74ff91ca5463c7d65bd35。
- 本记录对应仓库提交为应用后的运维文档记录，不是上述历史镜像的源码提交。

## 升级执行

先备份目标站点配置、PostgreSQL 冷数据和原镜像，再执行包内正式入口：

```bash
/var/tmp/dts-1107-baseline-backup-dgkwp2yh/release/dts-stack/bin/dts-upgrade-lite apply \
  --target /data/dts-stack \
  --source /var/tmp/dts-1107-baseline-backup-dgkwp2yh/release/dts-stack \
  --images-dir /var/tmp/dts-1107-baseline-backup-dgkwp2yh/release/images \
  --extra-dir /var/tmp/dts-1107-baseline-backup-dgkwp2yh/release/extra \
  --report-dir /var/tmp/dts-1107-baseline-backup-dgkwp2yh/apply \
  --force-recreate --yes
```

实际日志：25.38 的 /var/tmp/dts-1107-baseline-backup-dgkwp2yh/apply.log；升级结果为 final status: success。

升级同步了 dbt 构建脚本、Airflow dbt 任务工厂、运行文件策略、复位/诊断脚本及 init.sh 文件。站点 Compose、业务 DAG、已导入模型、SQL 资源、上传文件、证书及数据库均按交付策略保留。init.sh 仅同步文件，没有执行。

计划发现包内 Compose 的 dbt 默认值为 1.10.0、目标 Compose 默认值为 1.11.2；目标 .env 已明确指定 IMAGE_DBT=dts-dbt:1.10.0，最终解析值一致，因此保留站点 Compose。没有修改其他站点参数。

## 核验结果

- [verification.json](verification.json)：17 个声明的运行镜像 ID 全部与源环境匹配，其中包含本次同步的 9 个 DTS 镜像。
- 20 个 Compose 服务：17 个常驻容器运行，3 个一次性容器退出码为 0。10 个配置健康检查的常驻容器全部 healthy。
- 平台入口 https://bi.old.yuzhicloud.com/、管理入口 https://biadmin.old.yuzhicloud.com/ 返回 HTTP 200。
- 平台 /api/session/status 返回 HTTP 200，未登录状态正常。
- SSO 的 /realms/S10/.well-known/openid-configuration 返回 HTTP 200。此站点 realm 为 S10。
- dbt 容器验证：dbt-core 1.10.22、dbt-postgres 1.10.0，psycopg2 可导入。
- PostgreSQL 挂载与升级前相同，目标目录 inode 15996102 保持不变。
- 保留 bi.old.yuzhicloud.com、biadmin.old.yuzhicloud.com、sso.old.yuzhicloud.com；没有复制开发服务器数据库或业务数据。

源码/单元测试：本次仅改环境说明，未变更应用源码，未重复应用测试。正式构建：未执行，复用 1107 正式产物；同步包校验通过。容器部署：完成并通过健康/API 检查。真实页面验收：未执行登录、模型导入及数据接入操作，仍由现场模拟测试确认。此次未实际执行升级回滚演练。

## 备份和回滚

以下文件均在 25.38，含站点配置或业务数据，应按备份权限保存，不提交 Git：

- /var/tmp/dts-1107-baseline-backup-dgkwp2yh/site-and-postgres-before.tar.gz：停库时复制的 PG data，以及升级前站点配置、证书、上传文件、模型和业务 DAG。
- /var/tmp/dts-1107-baseline-backup-dgkwp2yh/old-dts-images.tar：升级前 9 个 DTS 镜像及原标签。
- /var/tmp/dts-1107-baseline-backup-dgkwp2yh/apply/backup/：正式升级入口保留的配置/运行文件备份和 services/dts-pg/data 冷备。
- /var/tmp/dts-1107-baseline-backup-dgkwp2yh/old-image-tags.json：原镜像标识；containers-before.private.json 为敏感容器快照。

需要恢复升级前镜像、配置与数据库时，先确认可以丢弃备份后产生的数据，再在 25.38 root 终端执行以下命令。此处只记录，当前未执行：

```bash
docker load -i /var/tmp/dts-1107-baseline-backup-dgkwp2yh/old-dts-images.tar
/var/tmp/dts-1107-baseline-backup-dgkwp2yh/release/dts-stack/bin/dts-upgrade-lite rollback \
  --target /data/dts-stack \
  --backup-dir /var/tmp/dts-1107-baseline-backup-dgkwp2yh/apply/backup \
  --restore-db
```

回滚入口会停服、恢复运行文件和数据库并重建容器；完成后仍须核对镜像 ID、健康状态和页面。不要在数据库运行时直接覆盖 PG data。若只需应用回滚且已确认数据库兼容，可评估省略 --restore-db；本次未演练该路径。

传输使用内网临时 TLS 通道，已关闭监听并删除传输令牌、私钥与客户端认证配置。
