# 旧环境实查记录：116.204.25.38

采集日期：2026-10-19，Asia/Shanghai，约 11:28 起。用户指定的旧环境；用于模拟客户 node2 的盘点与操作流程，不代表已取得客户现场的完整数据。

## 已确认的部署基线

| 项目 | 实际结果 |
|---|---|
| 主机 | ecs-old，116.204.25.38 |
| 系统/架构 | Kylin Linux Advanced Server V10 (Tercel)，aarch64 |
| Docker / API | 18.09.0 / 1.39 |
| Compose / Python | docker-compose 1.29.2 / Python 3.7.4 |
| 在役旧项目 | 06patch |
| 实际工作目录 | /opt/s10-stack/06patch |
| Compose | docker-compose.legacy.yml；LEGACY_STACK=true |
| PG 容器 | 06patch_dts-pg_1 |
| PG 挂载根 | /opt/s10-stack/06patch/services/dts-pg/data |
| PGDATA | 上述根下 pgdata |
| PG 版本/镜像 | PostgreSQL 17.6，postgres:17.6 |
| PG Image ID | sha256:fd0bfa08287c27c8dc5187c93e041d60e6dac623a65117d3ac7f7e7988e01608 |
| PG 数据目录实占 | du -sh 约 202 MiB；不是客户库容量 |
| 根文件系统 | ext4，约 491 GiB，总可用约 338 GiB；/data 同盘 |
| 盘点 | 21 个服务、18 个镜像引用、0 条警告 |
| 镜像大小加总 | 唯一 Image ID 的 Size 合计 14,839,239,193 bytes；共享层会重复计入，不能当作实际归档大小 |
| 旧业务入口 | https://bi.old.yuzhicloud.com/ |
| 旧 SSO | https://sso.old.yuzhicloud.com/ |
| 拟新目录 | /data/newdts，实查时不存在，未创建 |

该目录当前 Git 分支为 06patch，提交 86b93022c25b85086db2bd08a7ea111f2a117c43。用户先前给出的客户基线为 0f16f02f8cd4817e5aab43f13b34964b966c06af，两者不同。所查旧应用镜像没有 org.opencontainers.image.revision 标签，不能用 checkout 的 SHA 推定实际镜像的源码提交。

抽查实际旧镜像：

| 引用 | 容器实际 Image ID |
|---|---|
| dts-platform:1.0.0 | sha256:84b62b2d57d17f667c73adb1aa8fab93eed0983b5d23259f0faeb9c0a6e36687 |
| dts-analytics:1.0.0 | sha256:36340f0504914851b0bb8429ed012ff2a0bbf1daf4bbdb4a1eb25caddc2104cc |
| dts-dbt:1.11.2 | sha256:8f3897d407703cf2350b7767d32e563281bd75b84589b5fc509ac08ff2a3ed2b |

旧 dbt 容器内 Python 包元数据实测：dbt-core=1.11.2，dbt-postgres=1.10.0。检查时新版开发分支声明 IMAGE_DBT=dts-dbt:1.10.0，部分 DTS 应用已采用其他标签；最终发布仍须核对正式包及实际内置版本。

## 默认卷已确认

Compose 只声明 dts-kafka-data、maven-cache、elasticsearch-data，没有自定义 name、external 或 driver_opts。实际业务数据卷如下：

| 容器目标 | 实际 Docker 卷 | Driver / Options | 本次大小 |
|---|---|---|---|
| Kafka /var/lib/kafka/data | 06patch_dts-kafka-data | local / null | 约 4.8 MiB |
| ES /usr/share/elasticsearch/data | 06patch_elasticsearch-data | local / null | 约 4.3 MiB |

两卷实际 Mountpoint 均在 /var/lib/docker/volumes/<卷名>/_data，不在部署目录内；Labels=null，用 docker volume ls 的项目标签过滤会漏掉它们。本次按容器 Mounts 与 docker volume inspect 确认。

Kafka 另外有两个镜像声明的匿名卷，目标为 /etc/kafka/secrets、/mnt/shared/config。两个卷的普通文件数均为 0（本次为空）。客户实际卷必须重新检查，不能由“默认卷”推定无数据。

新项目为 newdts 且新 Compose 保持默认声明时，会使用 newdts_dts-kafka-data、newdts_elasticsearch-data。只换目录而复用旧项目名仍会写旧卷；只复制部署目录或 PG 都不会迁移这两个命名卷。

## 旧库预检：存在确定阻塞

preflight.sql 以 READ ONLY 事务执行，未修改业务表：

| 数据库 | 结果 |
|---|---|
| dts_platform | 退出码 3，UPGRADE_PREFLIGHT_REVIEW_REQUIRED |
| dts_analytics | 退出码 0，READONLY_PREFLIGHT_COMPLETE |

平台库发现：

| 对象 | 数量 |
|---|---:|
| modeling_plan | 1 |
| modeling_sql_model | 14 |
| modeling_plan_version | 1 |
| asset_grant 的旧模型资产引用 | 14 |
| asset_ownership 的旧模型资产引用 | 14 |

所查旧语义建模表均为 0 行，接入任务的直接 dbt 选择器内容及相关索引/约束/视图依赖均为 0。

这些是新版退役旧结构的迁移条件，不是数据质量告警。处理方式是在副本上归档/迁移并清理对应旧身份引用，保留旧库作回退；本次没有执行该处理，也未提供未经审核的清表 SQL。仅有“模型可以重建”的业务意见，不能将大屏、目录授权或整个数据库一并清空。

## 大屏、调度与入口

| 项目 | 结果及边界 |
|---|---|
| 大屏清单 | 2 个大屏、0 个版本、0 个当前发布版本、0 条授权 |
| Airflow DAG | 3 个，1 个暂停；本次未改变暂停状态 |
| 活跃 DAG Run | 0 |
| 待处理 Task Instance | running/queued/scheduled/restarting/up_for_retry/up_for_reschedule 合计 0 |
| 容器运行比对 | 与旧机盘点比较镜像 ID、运行状态和 PG 挂载通过 |
| 本机代理入口 | 对 bi.old.yuzhicloud.com 使用 --resolve 到 127.0.0.1，HTTP 200 |
| 本机 SSO 发现入口 | /realms/master/.well-known/openid-configuration，HTTP 200 |
| 浏览器 | 未运行 PC Chrome，不代表证书链、普通账号、播放链接或客户 Chrome 95 验收通过 |

当前旧机数据不能覆盖客户“大量已发布大屏”的升级验证，仍需客户 PG 副本和完整大屏/查询/权限/资源清单。

## 证据位置和执行边界

旧机仅新增受限盘点报告和配置副本：

/data/dts-upgrade-evidence/readonly-20261019-112952

其中 baseline.json、private-config、runtime-readonly.json 均只供受控现场使用，含敏感配置的文件不进入 Git。

本次没有执行：旧镜像 save/load/重打标签、暂停 DAG、停服、复制 PG/卷、创建新部署目录、修改 .env/Compose、重新 init、apply/rollback、清理旧建模记录、真实页面验收。因此只读核验有结果，完整升级/恢复演练仍为 NOT_RUN，旧库迁移准备为 GAP。

## 离线工具更新

2026-10-19 后续只读核对：Bash 5.0.17，GNU 常用命令及 Docker/Compose 已存在。现场工具入口已切换纯 Bash + 容器内 psql，不再依赖宿主机 Python。上文 Python 版本和 JSON 快照是此前实查历史记录，不能与新版 shell-tsv-v1 清单混用。没有因此执行停机、数据库迁移或镜像恢复。
