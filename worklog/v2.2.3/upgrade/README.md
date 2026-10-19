# DTS 06patch → v2.2.3 升级工具说明

现场执行请优先阅读 [逐步操作手册](ON-SITE-RUNBOOK.md)，实际旧机参数和迁移阻塞见 [2026-10-19 旧环境实查](OLD-ENVIRONMENT-20261019.md)。本文件保留工具参数及技术约束。

适用：鲲鹏 ARM64、麒麟 OS；现场 DTS 为 06patch，新版为 v2.2.3；PostgreSQL 等公共组件保持原版本；部分新旧 DTS 应用镜像标签相同，须按实际 Image ID 区分。升级重点是已有大屏及其查询、权限、资源和播放入口；数据模型可按已确认范围重建。

本目录是正式发布流程的补充操作工具。工具不执行停服/启动、修改 Compose/.env、运行 init、清空业务表或代替现有升级器。源码与测试在远程 /opt/prod/s10/v2.2.3 完成；现场使用已提交版本随正式交付附带的工具，并记录工具与交付包校验和。当前目录的交付、客户部署和演练状态见 [验证记录](TEST-REPORT.md)。

**一、执行前填写**

| 项目 | 现场值 |
|---|---|
| 原部署目录 | /data/dts-stack |
| 拟运行新目录 | /data/newdts；属于部署路径变更，正式执行前明确确认 |
| 原实际 Compose 项目名/文件/override/env-file | 从现有容器标签及运维命令确认，不根据目录名猜测 |
| 新实际项目名 | 现场确定，例如 newdts |
| 原 PG 镜像完整引用、实际 Image ID、数据挂载 | 由盘点记录确认 |
| 目标包提交 SHA、包 SHA256、镜像清单 | 由正式交付记录提供，不能仅写 v1.0.0 |
| 原大屏数量/已发布 ID/关键屏负责人 | 升级前导出 |
| 停机窗口、最晚恢复时间、回退触发点 | 按实际复制/迁移/恢复演练耗时确定 |

默认正式目标仍按原约定为 /data/dts-stack。下面给出已讨论的 /data/newdts 独立副本切换流程；采用此路径前，现场配置必须已通过正式发布准备和确认。若保持原目录升级，使用现有正式升级器及其备份恢复路径，不套用独立目录回退步骤。

工具要求 Python 3.6+、标准库、Docker CLI、现场已有 docker-compose 1.29.2 或 Compose 插件、GNU cp。没有 Python 包安装或浏览器下载步骤。BMC 只用于进入节点执行命令；node2 切换后通过原域名用 PC Chrome 验收。

**二、文件说明**

| 文件 | 用途 |
|---|---|
| [run-ops.sh](run-ops.sh) | CLI 入口，可用 DTS_OPS_PYTHON 指定已有解释器 |
| [dts_upgrade_ops.py](dts_upgrade_ops.py) | 盘点、镜像备份/加载核验/恢复、PG 副本复制、运行核验 |
| [preflight.sql](preflight.sql) | 在各实际业务数据库执行的只读迁移预检 |
| [screen-inventory.sql](screen-inventory.sql) | 只读导出大屏定义指纹、发布版本与授权清单，用 compare-screens 对账 |
| [CHECKLIST.md](CHECKLIST.md) | 现场勾选清单 |
| [ACCEPTANCE.md](ACCEPTANCE.md) | 版本、恢复点、执行结果和大屏验收记录模板 |
| [test_dts_upgrade_ops.py](test_dts_upgrade_ops.py) | 隔离工具回归；Docker 为模拟器，文件复制使用真实临时目录 |
| [test_upgrade_sql.py](test_upgrade_sql.py) | 需显式指定授权测试 PG 容器；只创建会话临时表，验证 SQL 的旧库分支 |

所有示例中的发布批次、账号、容器名、项目名、镜像引用需按现场填写。不要把示例占位符当作现场值。以下 Bash 变量供后续命令复用：

~~~bash
DTS_OPS='/data/dts-upgrade-tools/实际已提交发布批次/upgrade'
DTS_OLD='/data/dts-stack'
DTS_NEW='/data/newdts'
DTS_RELEASE='/data/releases/实际正式发布批次'
DTS_BACKUP="/data/dts-backups/pre-v223-$(date +%Y%m%d-%H%M%S)"
DTS_ANCHOR='实际原DTS容器名'
DTS_NEW_PROJECT='实际新项目名'
DTS_PG_IMAGE='实际原PG镜像完整引用'
"$DTS_OPS/run-ops.sh" --help
~~~

**三、停机前：传包、盘点与旧镜像封存**

1. 先传输、解压并校验正式新包，确认包含 models/DAG/运行脚本/依赖。此时不 load/pull 同名 v1.0.0 新镜像，不运行新安装 init。
2. 新旧镜像均为 v1.0.0 时，以原容器实际 Image ID 作为旧版本依据。标签已指向其他镜像时，工具仍按实际旧容器 ID 记录，并输出待人工核实的警告。
3. 盘点不会修改原部署，但会在外部目录写入受限报告与配置副本：

~~~bash
"$DTS_OPS/run-ops.sh" inventory \
  --target "$DTS_OLD" --anchor "$DTS_ANCHOR" \
  --output "$DTS_BACKUP" \
  --compose-file docker-compose.legacy.yml
~~~

实际使用多个 Compose 文件时重复 --compose-file，必须与原部署一致。当前工具按 target 内 .env 和调用进程环境渲染，不提供 --env-file 参数；原部署若使用其他 env-file，须先准备并核实等效环境，不能省略后直接使用盘点结果。工具从配置、在役/停止容器和部分已知 dbt/Addax 运行时变量发现依赖；还须人工核对原任务运行时镜像，缺项使用 --runtime-image 完整引用重复补充。输出目录必须是新目录且在原部署目录之外。

baseline.json 记录项目、服务、实际 ID、挂载及 PGDATA。private-config 中的 .env、渲染配置等含凭据，仅现场受控保存，不上传聊天/公开报告。读取实际项目名：

~~~bash
DTS_OLD_PROJECT="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["project"])' "$DTS_BACKUP/baseline.json")"
~~~

盘点警告、未运行依赖、同一引用的不同版本必须先核清。完整备份旧镜像并校验：

~~~bash
"$DTS_OPS/run-ops.sh" backup-images --snapshot "$DTS_BACKUP" --yes
"$DTS_OPS/run-ops.sh" verify-images --backup "$DTS_BACKUP/images"
~~~

工具按实际 ID 创建唯一 dts-rollback/06patch 标签，保存归档、映射和校验和；原 v1.0.0 指向不改变。专用标签只用于备份归档，不是正式交付镜像，也不作为 Compose 应用引用；正式名称仍以原版本 imgversion.conf 为准。验证归档只含专用备份标签，避免加载旧归档时意外改生产标签。没有导出所有本地无关镜像，也没有删除镜像或卷。

将 images 子目录另保留一份。在获准的隔离 Docker 环境实际加载核对；该命令只加载专用备份标签，不恢复原 v1.0.0，也不启动服务：

~~~bash
"$DTS_OPS/run-ops.sh" verify-images \
  --backup '/实际隔离节点备份路径/images' --load --yes
~~~

SHA 校验、归档 manifest/config ID 校验、实际 Docker load、完整应用回退演练分别记录，不能互相替代。如果原正式引用为 repo@sha256:digest，工具不伪造摘要标签；恢复时必须该摘要可解析到原 ID，否则停止并通过正式回退配置明确本地引用。

**四、停机前：业务与迁移预检**

- 导出全部大屏 ID、发布版本、JSON、卡片/仪表板、SQL/查询、数据库 ID、来源表及接口。
- 保存查看/编辑权限、播放账号、分享/嵌入地址、图片/字体/附件、关键截图及同数据截点的指标。
- 备份 .env、证书、认证与加密密钥。模型可重建，原始业务数据及大屏依赖口径需要保留。
- 在实际平台/分析/接入等库分别执行 preflight.sql。文件包含只读事务、表列存在性判断和超时；缺表只报告，已知需处理的旧建模数据、旧接入 dbt 选择器或未设密大屏会返回错误。报错时保留完整输出，先在副本上制定迁移/归档/补齐方案，不自动清表或跳过 Liquibase。
- 只读预检覆盖已知旧表、ModelSpec 主表及历史版本的旧字段、旧资产目录引用，以及接入 dbt 选择器的索引/约束/视图依赖。它不覆盖每一项 Liquibase 结构前提或未知外键/视图，仍须以客户副本上实际升级与回退演练为准。

下面示例的数据库与账号必须现场填写，不把密码放命令行；使用现场已有认证方式：

~~~bash
cd "$DTS_OLD"
docker-compose -p "$DTS_OLD_PROJECT" -f docker-compose.legacy.yml exec -T dts-pg \
  psql -X -v ON_ERROR_STOP=1 -U '实际运维账号' -d '实际业务数据库' \
  < "$DTS_OPS/preflight.sql"
~~~


大屏机器清单需在第 5 节冻结业务后、停库前保存。提前预检使用其他文件名，冻结基线与 PG 恢复点共同保留。

**五、维护窗口：冻结、停服和数据库副本**

1. 暂停编辑/发布、MDM 同步、接入、数据加工和调度，排空在途工作；记录各 DAG 启停状态，处置队列中未执行命令。仅停 scheduler 不等于队列已清空。
2. 确认正式配置中的自动同步/出站任务也已暂停。现有升级器会启动整套 Compose，该暂停状态必须先在副本演练。

冻结完成后，在停库前生成最终大屏基线。提前预检时使用其他文件名，不能拿未冻结的初步清单替代最终基线。以下操作只读数据库；输出目录已由 inventory 创建：

~~~bash
(
  umask 077
  set -o noclobber
  cd "$DTS_OLD"
  docker-compose -p "$DTS_OLD_PROJECT" -f docker-compose.legacy.yml exec -T dts-pg \
    psql -X -q -A -t -v ON_ERROR_STOP=1 -U '实际运维账号' -d '实际分析数据库' \
    < "$DTS_OPS/screen-inventory.sql" > "$DTS_BACKUP/screens-before.json"
)
~~~

清单包含大屏 ID/名称、定义指纹、全部版本的发布状态和授权条目；包含 v2_spec_json 的内容指纹，不导出原始组件 SQL。MD5 只用于内容相等对比；交付包和备份完整性仍使用 SHA256。它不能替代 PG 备份、应用导出、数据源/查询资产清单或实际查询验收。SQL 缺少必需的大屏表时会失败，不将缺表当作零条记录。

3. 在用户已确认的维护窗口，使用原实际 Compose 参数停止旧栈。无 -v、无 --rmi；没有镜像清理步骤：

~~~bash
cd "$DTS_OLD"
docker-compose -p "$DTS_OLD_PROJECT" -f docker-compose.legacy.yml down
~~~

实际 override/env-file 必须带齐。另核对未受 Compose 管理的 dbt/Addax 容器和其他写入进程。工具不会代为终止这些任务。

4. 按实际挂载正常停库后复制 PG。工具要求目标为空/不存在、PG 镜像 ID 与原一致，没有 postmaster.pid、没有运行容器使用相关挂载。外部 WAL、表空间、PGDATA 下的独立子挂载或其他符号链接会拒绝，需另外制定完整备份方案；不删除 pid 文件绕过。

~~~bash
"$DTS_OPS/run-ops.sh" copy-pg \
  --snapshot "$DTS_BACKUP" \
  --destination "$DTS_NEW/services/dts-pg/data" \
  --target-image "$DTS_PG_IMAGE" \
  --receipt "$DTS_BACKUP/pg-copy.json" \
  --verify-sha256 --yes
~~~

采用真实 cp -a，保留权限/属主，创建独立文件；复制后校验源未变化、文件及 pg_control，并原子发布副本。--verify-sha256 做全文件校验，会增加停机时间；不带时只记录元数据与 pg_control 校验，不能称为全量字节校验。空间与耗时先实测。

磁盘预算至少覆盖原 PG、独立新副本、升级器对新目标再次生成的冷备，以及镜像归档/导入空间。不要默认使用 --skip-db-backup 缩减保护。

另备份必要现场文件和命名卷。Kafka/Elasticsearch 的命名卷不在部署目录内，必须明确独立复制、重建或受控复用的恢复方案。旧文件归档用于恢复，不直接覆盖新版运行库和脚本。原目录保持为旧恢复点，禁止新栈写回旧目录。

**六、维护窗口：正式升级新副本**

/data/newdts 的应用文件来自正式交付，现场配置按已审核的迁移清单恢复；不能先启动新 PG 再覆盖旧数据，也不能删除旧 .env 重新生成密码/密钥。新目录至少核对：

- STACK_ROOT、DTS_DBT_HOST_PROJECT_DIR、驱动、上传与 DAG 路径。
- 固化在旧 DAG/任务记录中的原路径；模型和调度按新版方案重建后再启用。
- 原数据库密码、数据源密钥、Fernet key、OIDC/SSO、证书、域名及缺少的新版服务令牌。
- 实际 Compose 项目名、固定容器名、dts-core 网络、命名卷；新旧栈先后运行。
- PG 继续用已确认的原镜像；新包即使标签相同也要比较 Image ID。

在新目录已准备好正式配置与 PG 副本后，从新包执行计划检查；显式指定目标，避免默认操作原目录：

~~~bash
COMPOSE_PROJECT_NAME="$DTS_NEW_PROJECT" bash "$DTS_RELEASE/dts-stack/bin/dts-upgrade-lite" plan \
  --target "$DTS_NEW" --source "$DTS_RELEASE/dts-stack" \
  --images-dir "$DTS_RELEASE/images" --extra-dir "$DTS_RELEASE/misc"
~~~

extra 目录按实际包结构填写，可能名为 misc 或 extra。计划报告也可能含凭据，受限保留。升级器内部不传 -p，COMPOSE_PROJECT_NAME 须与显式使用的实际项目名保持一致。lite 默认保留现场 Compose，报告中的必要配置差异必须已通过正式发布配置解决；此工具不自动合并它们。

计划及配置处理确认后，按已演练流程执行正式 apply：

~~~bash
COMPOSE_PROJECT_NAME="$DTS_NEW_PROJECT" bash "$DTS_RELEASE/dts-stack/bin/dts-upgrade-lite" apply \
  --target "$DTS_NEW" --source "$DTS_RELEASE/dts-stack" \
  --images-dir "$DTS_RELEASE/images" --extra-dir "$DTS_RELEASE/misc" \
  --force-recreate --yes
~~~

该命令导入镜像并启动服务。旧栈必须已经停止，避免旧任务按 v1.0.0 启动新版运行时。记录每个新 Image ID 并与正式包清单比较。显式使用正式入口的 --force-recreate；不能用 restart 换镜像。apply 会运行数据库迁移，公共组件版本相同不会免除旧建模数据等应用迁移条件。

**七、验收**

在新版第一次启动前，镜像已导入、配置已就位且该新项目无残留旧容器时，保存新的“预期运行清单”。核对其 ID 与正式包一致，不能从错误运行实例反推正确版本：

~~~bash
"$DTS_OPS/run-ops.sh" inventory \
  --target "$DTS_NEW" --project "$DTS_NEW_PROJECT" \
  --output "$DTS_BACKUP/new-expected" \
  --compose-file docker-compose.legacy.yml
~~~

若正式 apply 把导入/启动封装在一起，则以正式包对应的 ID 清单先核实每个新容器，再保存新快照；不以“快照自己等于自己”代替交付一致性。这个工具只负责比对，不生成正式镜像版本清单。

运行检查使用实际新项目名，指定一次性服务，带上旧快照和 PG 复制回执：

~~~bash
"$DTS_OPS/run-ops.sh" verify-runtime \
  --snapshot "$DTS_BACKUP/new-expected" \
  --target "$DTS_NEW" --project "$DTS_NEW_PROJECT" \
  --previous "$DTS_BACKUP" --pg-receipt "$DTS_BACKUP/pg-copy.json" \
  --one-shot dts-airflow-init --one-shot dts-openmetadata-init \
  --one-shot dts-openmetadata-ingestion \
  --output "$DTS_BACKUP/new-runtime.json"
~~~

一次性服务按实际配置填写。脚本检查 Image ID、健康状态、工作目录、PG 副本挂载及准确 PGDATA 相对路径和另一版本目录引用；共享旧可写命名卷默认失败。确有经确认的复用方案时，用 --allow-shared-volume 指定实际卷名，并在验收记录注明该卷的回退方式。


新版迁移结束、编辑与调度仍暂停时，在新项目导出清单并与冻结基线对账：

~~~bash
(
  umask 077
  set -o noclobber
  cd "$DTS_NEW"
  docker-compose -p "$DTS_NEW_PROJECT" -f docker-compose.legacy.yml exec -T dts-pg \
    psql -X -q -A -t -v ON_ERROR_STOP=1 -U '实际运维账号' -d '实际分析数据库' \
    < "$DTS_OPS/screen-inventory.sql" > "$DTS_BACKUP/screens-after.json"
)
"$DTS_OPS/run-ops.sh" compare-screens \
  --before "$DTS_BACKUP/screens-before.json" \
  --after "$DTS_BACKUP/screens-after.json" \
  --output "$DTS_BACKUP/screen-compare.json"
~~~

缺失、新增或变化都会返回非零并列出各分组 ID。获准的初始化内容或迁移变化也需要复核记录，不能直接视为丢失或静默放行。内容指纹变化后，可用已保留的应用导出/副本定位具体组件；工具不修改任何大屏。即使对账一致，真实接口与页面仍标为 NOT_RUN。

容器通过后，真实接口和页面仍是 NOT_RUN。通过 node2 原入口，用真实普通用户与播放账号完成：

- 全量已发布大屏 ID/版本/依赖对账；逐组件查询，不能仅看 HTTP 200 或登录页。
- 所有屏幕打开及资源加载，关键屏筛选、联动、钻取、甘特、弹窗、自动刷新。
- 对照同一数据截点的核心口径；空结果按业务预期判断。
- 客户 Chrome 95（实际版本）兼容、网络和控制台错误；模拟接口回归不计为现场真实数据验收。
- 受控验证一次接入→dbt→Airflow→平台状态→大屏数据更新；通过后按原清单逐步开放调度。

使用 [验收模板](ACCEPTANCE.md) 分别记录源码/工具、正式交付、容器、真实接口、大屏页面与回退结果。

**八、失败回退：先恢复旧镜像，再启动旧服务**

1. 保持业务写入暂停，停止新栈及工作任务；保存失败证据，不删除新目录。
2. 恢复旧镜像与原 v1.0.0 标签。工具要求旧项目和指定的新项目均已停止，核对归档、镜像 ID 后再恢复，不启动服务：

~~~bash
"$DTS_OPS/run-ops.sh" restore-images \
  --backup "$DTS_BACKUP/images" \
  --stopped-project "$DTS_NEW_PROJECT" --yes
~~~

在另一授权隔离节点做完整恢复演练才使用 --allow-other-daemon。摘要引用无法离线恢复时停止，不把它改成猜测标签。

3. 若旧目录、PG 和其他状态确实未被新栈修改，按原正式 Compose/原项目恢复；否则先恢复完整旧集合。旧镜像必须在任何旧应用启动前恢复，包括调用会自动启动服务的正式 rollback 入口之前。
4. 原正式配置重建服务时使用 --no-build、--force-recreate，保持调度暂停；镜像必须已就位，现场不 pull/build。
5. 比对旧实际容器 ID 与原快照，检查旧数据挂载：

~~~bash
"$DTS_OPS/run-ops.sh" verify-runtime \
  --snapshot "$DTS_BACKUP" \
  --target "$DTS_OLD" --project "$DTS_OLD_PROJECT" \
  --one-shot dts-airflow-init --one-shot dts-openmetadata-init \
  --one-shot dts-openmetadata-ingestion \
  --output "$DTS_BACKUP/rollback-runtime.json"
~~~

6. 旧大屏、查询、普通账号权限通过后再恢复原调度。若新版本已产生业务写入或外部副作用，先明确这些数据的保留/补偿，不能直接丢弃。

核对过的升级器会导入新镜像，回退恢复文件/可选数据库后自动启动服务；没有替操作者恢复旧 v1.0.0 镜像。因此镜像恢复是独立的前置步骤。

**九、完成与停止条件**

放行需要旧恢复集合齐全、实际恢复演练通过、应用数据库迁移完成、正式镜像一致、大屏真实查询和页面通过、维护及回退时间充足。任何关键屏不可用、旧数据迁移条件未满足、镜像/挂载不符或回退时间不足，都停止放行并按已确认方案处理。

本工具不包含自动清空旧建模数据、修改 Liquibase 账本、绕过来源密级/权限、覆盖已有 PG 数据、删除镜像/数据卷或自动接通外部生产写入。

官方依据：[Docker save](https://docs.docker.com/reference/cli/docker/image/save/)、[load](https://docs.docker.com/reference/cli/docker/image/load/)、[Compose 项目名](https://docs.docker.com/compose/how-tos/project-name/)、[PostgreSQL 文件冷备](https://www.postgresql.org/docs/17/backup-file.html)。
