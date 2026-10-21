# 06patch → v2.2.3 离线升级工具

> 现场升级请使用 [v3](v3/README.md)：只保留新节点拷库测试与生产原地升级两种方式实际用到的脚本。本目录其余内容为历史记录。

当前仅需恢复全部容器启动时，请从 [v2 第一阶段操作手册](v2/phase1/README.md) 开始：适用于新版本已部署、旧 PG 已拷入的现场。业务数据和配置迁移留到第二阶段。

本次最终目标和大屏/用户保留对账见 [保留范围与验收](PRESERVATION-ACCEPTANCE.md)。旧 dbt/建模元数据允许归档重建；大屏和 dts_admin/Keycloak 用户、原权限关系必须保留。

2026-10-20 已完成跨机 PG 冷复制、权限修复、旧模型归档及三项应用正式发布；原账号的大屏列表/编辑/预览、旧设备名称及 6 个指标已通过 Chrome 复测，大屏与用户指纹一致。1 个旧库原有未绑定数据源的模板完整保留，仍待配置。实际范围和交付清单见 [保留范围与验收](PRESERVATION-ACCEPTANCE.md)，逐步命令见 [跨机演练手册](PG-COPY-REHEARSAL-20261020.md)。新机保留升级旧库副本、23 条 DAG 暂停；客户全量已发布屏和实际 Chrome 95 仍需现场验收。下文同机 /data/newdts 方案另有适用范围。

现场先按 [ON-SITE-RUNBOOK.md](ON-SITE-RUNBOOK.md) 操作，配合 [CHECKLIST.md](CHECKLIST.md) 和 [ACCEPTANCE.md](ACCEPTANCE.md)。已核实环境见 [OLD-ENVIRONMENT-20261019.md](OLD-ENVIRONMENT-20261019.md)，验证范围见 [TEST-REPORT.md](TEST-REPORT.md)。

现场入口为 **run-ops.sh → dts-upgrade-shell.sh**，只使用 Bash、Docker/Compose、GNU coreutils/findutils、awk、diff、tar。数据库检查通过现有 PG 容器内的 psql 执行；宿主机无需安装 Python、jq、psql，也不联网安装任何依赖。已实查旧机 Bash 5.0.17、ARM64、麒麟 V10，所需命令齐全。Compose 本身也须是离线可执行的正式客户端，工具不会解决其自身运行环境。

## 交付与边界

- 工具作为正式升级附件独立打包。应用镜像仍走仓库正式构建，本文工具包不含应用镜像，不等于完成产品发版。
- 在干净、已提交的 v2.2.3 开发目录执行 package-upgrade-tools.sh，生成带源码 SHA、文件清单及 SHA256 的附件。包内没有 Python 文件。
- 操作对象为正式部署配置，不能用开发目录文件、容器内替换或临时镜像给现场打补丁。
- 主入口不执行服务启停或产品 init/apply。复制、镜像归档/加载和原引用恢复须显式 --yes；新增 site-secrets.sh 的 apply 会修改受控站点密钥，archive-06patch-sample.sql 仅在确认副本及显式 apply 时归档本次样本，两者均按审核后的维护方案执行。
- 同名 1.0.0 必须区分实际 Image ID；不得把旧镜像重新标为新版当作构建。
- 历史 dts_upgrade_ops.py、Python 测试和 JSON SQL 清单保留作开发历史参考，已退出现场入口；不放进本版工具包。旧 JSON 快照与新 TSV 不兼容，必须重新盘点，不能手工改后缀冒充。

工具附件打包命令（仅开发/构建端需要 Git）：

~~~bash
cd /opt/prod/s10/v2.2.3
bash worklog/v2.2.3/upgrade/package-upgrade-tools.sh \
  /opt/prod/s10/v2.2.3/builds/offline/dts-upgrade-tools-v223.tar.gz
~~~

在现场用附带的 .sha256 校验包，再解压至部署目录之外；进入 upgrade 目录执行 sha256sum -c SHA256SUMS。逐步手册中的 DTS_OPS 指向此目录。不要在原部署目录覆盖安装这套附件。

## 现场命令和输出

所有输出必须使用未存在的绝对路径；失败产物保留供核对，不删除后盲目重跑。脚本不 source/eval 清单内容，凭据仅存在受限的 private-config 中。

| 命令 | 用途与输出 |
|---|---|
| inventory | 读取实际 Compose 和现有容器；生成 shell-tsv-v1 快照及 SHA256SUMS |
| backup-images | 根据 images.tsv 中实际 ID 执行 docker save；不创建备份标签，不改变正式标签 |
| verify-images | 校验 images/images.tar 的 SHA256 和 tar 可读性；不是 Docker load 验证 |
| restore-images | 停机检查后加载归档、核对每个 ID，再将原引用恢复到对应旧 ID；不启动服务 |
| assert-stopped | 旧项目必须停机，且无运行中的旧镜像任务或旧数据挂载；只报告，不停止其他容器 |
| copy-pg | 全集群冷复制到不存在的新目录；生成 TSV 回执；总是做 SHA256、权限/属主和独立 inode 校验 |
| copy-volume | 复制已盘点的 local/Options=null 默认卷到新项目的新卷，保留旧卷，生成 TSV 回执 |
| verify-runtime | 对照快照检查实际 ID、服务状态、PGDATA 和旧目录/旧可写挂载；接口和页面仍为 NOT_RUN |
| screens | PG 容器内只读导出大屏/版本/授权 ID、数量和内容指纹；输出 TSV |
| compare-screens | 检查清单完整性，再用 diff 比较；新增/缺失/变更返回 3，报告保留变化行 |

用 run-ops.sh --help 查看完整参数，使用示例和执行顺序以逐步手册为准。

快照文件：

| 文件 | 内容 |
|---|---|
| meta.tsv | 原 Docker daemon、Compose 项目、部署根目录 |
| services.tsv | Compose 服务与镜像引用 |
| containers.tsv | 实际容器 ID、服务、Image ID、镜像引用、状态、健康、退出码、工作目录 |
| images.tsv | 原镜像引用 → 实际 ID；缺少容器的配置镜像也须在本地存在 |
| mounts.tsv | 容器/服务/挂载类型/源/目标/可写状态/卷名 |
| pg.tsv | PG bind 根、相对 PGDATA、实际镜像 ID/引用 |
| private-config/ | 原 .env、Compose 文件和完整渲染结果；含密钥，禁止上传 Git 或公开粘贴 |
| COMPLETE、SHA256SUMS | 完整快照标记及上述非敏感清单校验和 |
| images/images.tar、images/SHA256SUMS | 旧实际镜像归档及校验和，由 backup-images 另行生成 |

必须人工补查 Compose 之外的 dbt/Addax 工作镜像，以 --runtime-image REF 纳入；不同引用指向同一个 ID 会合并归档。**同一引用对应多个实际 ID 会失败**，包括仍保留的旧初始化容器：不能随意挑一个、改清单或删除容器掩盖差异，应先保全证据并确定可恢复的正式版本集合。

## 冷复制和运行检查

PG 镜像必须与原实际 ID 完全一致，不只比较 PostgreSQL 主版本。完整复制 bind 根内的 PGDATA；拒绝 pid、符号链接/外置 WAL/表空间、PGDATA 内子挂载、已有目标、运行容器占用或源/目标重叠。PGDATA 外的日志子挂载允许存在，其独立新路径由正式配置负责。目的目录父目录须由正式交付准备，目标本身不能先 mkdir。

复制前后检查源内容/属主/权限未变化；目的内容和元数据相符；每个文件与源 inode 独立。失败的 .dts-pg-copy.* 及卷保留，禁止自动删除重跑。SHA256 只能证明文件复制一致，不能代替真实数据库恢复、应用迁移和大屏验收。

copy-volume 只支持从实际容器反查的默认 local 卷，Options 必须为 null。新卷必须不存在且名称为 新项目_卷键。NFS/外部卷、非空匿名卷、软链接及特殊文件需单独正式方案。Kafka/ES 默认卷有项目名前缀，换目录和项目不会自动继承数据。

verify-runtime 指定 --previous 时必须带 --pg-receipt，拒绝旧目录和共享旧可写挂载。仅 /var/run/docker.sock、/run/docker.sock 系统接口允许复用，它们不是业务恢复数据。--one-shot 只用于应成功退出的服务，必须 exited/0；长期运行服务要求 running，带健康检查时必须 healthy。无健康检查只证明进程运行，不证明业务可用。

## 数据库与 Airflow

preflight.sql 为只读事务检查，发现已知迁移阻塞即报错；它不包含全部 Liquibase 结构前提，更不会清理旧表或修改迁移账本。模拟旧机已发现旧模型及授权/归属引用，仍需在独立副本制定和演练归档方案，不能直接 apply。

screen-inventory-tsv.sql 为 REPEATABLE READ READ ONLY；输出三类记录的数量、ID 和稳定指纹，包含大屏定义、历史版本/当前发布状态、授权。缺少必需表会失败，缺行/截断或重复 ID 会被工具拒绝。MD5 用来比较内容一致性，交付包和归档完整性使用 SHA256；均不导出原始组件 SQL 或完整定义作为备份替代品。

Airflow 原启用 DAG 通过元数据库只读 SELECT 获取，暂停/恢复仍用 airflow CLI，不直接 UPDATE 元数据库。检查到在途或排队任务时 SQL 报错阻止继续；平台接入、MDM、外部写入仍须另行冻结。

## 回退和验收

先停新栈及工作任务，再恢复旧实际镜像和原标签，最后按原项目/原目录/原卷启动旧服务。另一授权隔离节点上使用 --allow-other-daemon 验证加载时，要求该节点没有任何运行容器；不可用客户运行节点冒充隔离演练环境。

容器健康、大屏指纹相同、HTTP 200 都不是完整业务通过。必须经 node2 原入口，以客户实际账号和 Chrome 95 验证全量已发布屏、查询结果、数据源、权限、播放链接、资源及交互，再受控验证接入→dbt→Airflow→状态回写→大屏刷新。各阶段分别记载，未执行仍为 NOT_RUN。


## 复制旧库后保留旧密钥

现场已有新安装时，其加密和 OAuth 密钥通常与旧库不同。site-secrets.sh 用旧 .env 为只读来源，仅迁入 AIRFLOW_FERNET_KEY、ANALYTICS_ENCRYPTION_SECRET、DTS_INFRA_ENCRYPTION_KEY、OAUTH2_ADMIN_CLIENT_SECRET、OAUTH2_PLATFORM_CLIENT_SECRET、OPENMETADATA_JWT_SECRET。新域名、路径和镜像配置保留。PG 账号/密码等共同键不一致会停止，须另行核对；本工具不替操作者判断全部站点兼容性。

先用 plan 生成受限报告，核对键名和变更范围；apply 要求整个目标项目已停止，并核对来源、目标和计划文件摘要。计划内 before.env/after.env 含明文配置，不能进 Git；工具不打印密钥，不启动服务。不要用环境变量或临时镜像覆盖正式镜像配置。

~~~bash
bash "$DTS_OPS/site-secrets.sh" plan   "$DTS_BACKUP/private/old-site.env" "$DTS_NEW/.env"   "$DTS_BACKUP/private/secret-plan"
# 整个新项目停止、检查计划键名后：
bash "$DTS_OPS/site-secrets.sh" apply   "$DTS_BACKUP/private/secret-plan" "$DTS_NEW_PROJECT" --yes
~~~

## 旧模型归档：本次样本专用 SQL

archive-06patch-sample.sql 只适用于本次已核实的数据库副本：1 个旧计划、14 个旧 SQL 模型、1 个旧版本、0 个旧评审，以及各 98 条旧模型授权/归属引用。模型均未绑定新版 ModelSpec；SQL 拒绝未知外键、未审查删除触发器、已有归档或不同数据。它将完整行归档到受限 schema，逐行校验后移出待退役的旧表，继续由正式 Liquibase 执行迁移。

必须先保存整库冷备和模型导出。执行需要 -v copy_confirmed=true；默认事务回滚，只有明确 -v apply=true 才提交。此脚本不是客户通用清理工具，数据不同必须重新审查，不能改计数凑通过。产品完成旧结构退役后，回退依靠完整冷备和匹配的运行配置，归档表不代替整库恢复。
