# 跨机 PG 冷复制与权限故障演练操作手册（2026-10-20）

本次已真实停止新栈、冷备新库、删除新 PG 数据目录、执行 chown -R root .、普通复制旧库并启动。PostgreSQL 权限故障已复现并修复，旧模型归档后产品数据库迁移完成，新栈 17 个常驻容器运行、3 个初始化容器退出码为 0。

**最新结果：原账号大屏 3 的列表、编辑和预览已通过真实 Chrome 复测；大屏与用户数据保留对账通过。** 已通过正式产品修复解决历史密级补齐、repeat() SQL、元数据连接和甘特名称兼容。3 屏内容保留，2 屏密级 APPLIED；屏 2 原本就有未绑定 {{DATABASE_ID}} 的导入模板，完整保留并继续报来源错误。完整提交、镜像/包、指标与覆盖限制见 [保留范围与验收](PRESERVATION-ACCEPTANCE.md)。下文早期失败均为修复前证据，不再需要等待新增管理员账号。

用户明确选择：**保留旧库升级后的演练环境**。新机保持该副本；旧机已恢复原服务；新机全部 23 条已有 DAG 保持暂停。没有恢复演练前的新数据库，也没有清理备份。

## 1. 范围、目录和先读顺序

| 项目 | 旧服务器 | 新服务器 |
|---|---|---|
| SSH | root@116.204.25.38，密钥认证 | root@116.204.84.99，密钥认证 |
| 部署根目录 | /opt/s10-stack/06patch | /data/dts-stack |
| Compose 项目 | 06patch | dts-stack |
| PG 容器 | 06patch_dts-pg_1 | dts-stack_dts-pg_1 |
| 业务入口 | https://bi.old.yuzhicloud.com | https://bi.test.yuzhicloud.com |
| 本次结果 | 恢复运行；未执行模型清理/迁移 | 保留旧 PG 升级副本，调度暂停 |
| PG | postgres:17.6，ARM64 | 同一实际 Image ID |

开发、提交、打包只在新机 /opt/prod/s10/v2.2.3、v2.2.3 分支完成。/data/dts-stack 只执行本次授权的停启、数据恢复、权限及站点密钥维护；没有覆盖应用代码、JAR、静态资源或 Compose。

本手册是**跨机复制到已存在的新部署**。客户在 node2 同机切到 /data/newdts 时，继续使用 [同机切换手册](ON-SITE-RUNBOOK.md)，不要混用目录、项目名或域名。正式现场还须先完成该手册的旧镜像 save/load 回退验证、非 PG 资产备份及全量大屏验收；本次没有替代这些工作。

本次只迁移 PG。Kafka、ES 使用各自现有默认卷，未从旧机迁移，也未删除；不能据此宣称 Kafka 积压、ES 索引或上传资源已完整迁移。

以下命令用于**下一次经授权的演练/维护窗口**，先设置真实路径并使用新备份目录；不要对当前保留环境重复执行复制或初始化。

## 2. 维护前：核实实际挂载、镜像和任务

在两机分别核对 PG 容器的 Compose 标签、PGDATA、Mounts、实际 Image ID；完整 inspect/Compose 渲染可能包含凭据，只写入外部私有目录，不贴到聊天或 Git。

~~~bash
bash
set -euo pipefail
umask 077
DTS_NEW=/data/dts-stack
DTS_PROJECT=dts-stack
DTS_PG=dts-stack_dts-pg_1
DTS_E="/data/dts-upgrade-evidence/pg-copy-$(date +%Y%m%dT%H%M%S)"
install -d -m700 "$DTS_E/private"
docker inspect "$DTS_PG" > "$DTS_E/private/pg-inspect.json"
docker inspect "$DTS_PG" --format '{{.Image}} {{ index .Config.Labels "com.docker.compose.project" }} {{ index .Config.Labels "com.docker.compose.project.working_dir" }}'
docker inspect "$DTS_PG" --format '{{range .Mounts}}{{.Source}} -> {{.Destination}}{{println}}{{end}}'
cp -p "$DTS_NEW/.env" "$DTS_E/private/site.env"
find "$DTS_NEW" -xdev -printf '%U:%G\0%p\0' > "$DTS_E/private/owners-before.nul"
# 本次机器有 getfacl，另存完整 ACL/权限；现场没有该工具时先准备正式离线依赖。
getfacl -R -p -n "$DTS_NEW" > "$DTS_E/private/acl-before.txt"
~~~

本次 PG 实际挂载：

- services/dts-pg/data → /var/lib/postgresql/data
- PGDATA=/var/lib/postgresql/data/pgdata
- logs/postgresql → /var/lib/postgresql/data/log，Compose 带 :z

本次 PG 实际 Image ID：
sha256:fd0bfa08287c27c8dc5187c93e041d60e6dac623a65117d3ac7f7e7988e01608。
容器内 postgres UID:GID 为 **999:999**。这个数字必须从目标实际镜像核对，不能照搬其他发行版的 70、999 或宿主机用户名。

先冻结编辑、发布、接入和调度，确认没有活跃/排队任务及 Compose 外部工作容器。检查 PG 内外的 WAL、表空间、符号链接和子挂载；有外置存储时必须完整纳入备份，不能只复制 data。

在原镜像标签被新镜像覆盖前完成镜像归档。首次冷复制阶段没有换镜像。后续正式修复已先归档原实际 16 镜像集合，再正式 build/load 三项应用；本次没有自建标签。正式现场统一的 1.0.0 标签必须按实际 Image ID 留存回滚集合。

## 3. 旧机：正常停库、冷归档、立即恢复原服务

在旧机运行，备份目录取新值。先把同一已校验工具附件解压到旧机外部目录，并将 DTS_OPS 指向其中 upgrade 目录；先导出冻结大屏清单，再停止服务。原模型和大屏数据保持原状。

~~~bash
DTS_OLD=/opt/s10-stack/06patch
DTS_OLD_PROJECT=06patch
DTS_OLD_E="/data/dts-upgrade-evidence/pg-copy-$(date +%Y%m%dT%H%M%S)"
install -d -m700 "$DTS_OLD_E/private"
docker ps --filter "label=com.docker.compose.project=$DTS_OLD_PROJECT" \
  --format '{{.Label "com.docker.compose.service"}}' \
  | sort -u > "$DTS_OLD_E/running-services.txt"
cp -p "$DTS_OLD/.env" "$DTS_OLD_E/private/old-site.env"
docker exec -i 06patch_dts-pg_1 sh -c 'exec psql -X -q -U "$POSTGRES_USER" -d dts_analytics -v ON_ERROR_STOP=1' \
  < "$DTS_OPS/screen-inventory-tsv.sql" > "$DTS_OLD_E/screens-before.tsv"
cd "$DTS_OLD"
docker-compose -p "$DTS_OLD_PROJECT" -f docker-compose.legacy.yml stop -t 120
test -z "$(docker ps -q --filter "label=com.docker.compose.project=$DTS_OLD_PROJECT")"
test ! -e services/dts-pg/data/pgdata/postmaster.pid
(
  cd services/dts-pg
  find data -type f -print0 | sort -z | xargs -0 -r sha256sum
) > "$DTS_OLD_E/old-pg-files.sha256"
tar --numeric-owner --acls --xattrs -cpf - -C services/dts-pg data \
  | gzip -1 > "$DTS_OLD_E/old-pg-data.tar.gz"
(cd "$DTS_OLD_E"; sha256sum old-pg-data.tar.gz > old-pg-data.tar.gz.sha256)
# 不重跑初始化容器，只恢复停机前正在运行的服务。
xargs -r docker-compose -p "$DTS_OLD_PROJECT" -f docker-compose.legacy.yml start \
  < "$DTS_OLD_E/running-services.txt"
~~~

归档失败也须先检查并恢复旧服务，不能留下停机无人处理。恢复后检查旧 PG/Keycloak/业务服务健康、原大屏入口，再继续新机。不要对运行中的 PG 数据目录直接 scp/cp。

本次旧项目恢复为 18 个常驻容器运行，3 个既有一次性容器退出码 0。旧机后续继续提供服务，冻结备份之后的新增写入不会进入本次副本。

把归档、两个 SHA256 清单、冻结大屏 TSV 和受限 old-site.env 通过 SSH 传到新机外部证据目录。只使用密钥或交互认证，不将密码写入命令/脚本。

## 4. 新机：独立备份，再恢复旧库

先停止新项目；若选择 down，不加 -v。确认没有残留容器占用 PG 路径，再做冷备。

~~~bash
cd "$DTS_NEW"
docker-compose -p "$DTS_PROJECT" -f docker-compose.legacy.yml stop -t 120
test -z "$(docker ps -q --filter "label=com.docker.compose.project=$DTS_PROJECT")"
test ! -e services/dts-pg/data/pgdata/postmaster.pid
cp -a --reflink=never services/dts-pg/data "$DTS_E/new-pg-data"
(
  cd services/dts-pg/data
  find . -type f -print0 | sort -z | xargs -0 -r sha256sum
) > "$DTS_E/new-pg-files.sha256"
(cd "$DTS_E/new-pg-data"; sha256sum --status -c "$DTS_E/new-pg-files.sha256")
~~~

原始库冷备校验通过、独立 inode 已核实后，才处理原 data。正常升级建议将停止后的原 data 改名保留，避免立即删除；目标 data 必须不存在，不要把复制变成 data/data 嵌套。

旧库恢复使用保留数值 UID/GID 的方式：

~~~bash
(cd "$DTS_E"; sha256sum -c old-pg-data.tar.gz.sha256)
install -d -m700 "$DTS_E/old-pg-staging"
tar --numeric-owner --same-owner --acls --xattrs -xzf "$DTS_E/old-pg-data.tar.gz" \
  -C "$DTS_E/old-pg-staging"
(cd "$DTS_E/old-pg-staging"; sha256sum --status -c "$DTS_E/old-pg-files.sha256")
# 已冷备、停止并确认无占用后，保留原 data 到外部证据目录。
test ! -e "$DTS_E/new-pg-original-retained"
mv -- "$DTS_NEW/services/dts-pg/data" "$DTS_E/new-pg-original-retained"
test ! -e "$DTS_NEW/services/dts-pg/data"
cp -a --reflink=never "$DTS_E/old-pg-staging/data" "$DTS_NEW/services/dts-pg/data"
~~~

普通 scp、cp -R 后由 root 创建的文件，不能等同于保留原属主的恢复。宿主机将 UID 999 显示为 systemd-coredump 之类的名字是数值映射结果；用 stat 的 %u:%g 核实。

## 5. 本次故障复现与修复：只改 PG，不再整目录 chown

**故障复盘，本次已执行：** 新原库冷备校验后删除 data；在 /data/dts-stack 执行 chown -R root .；用普通 cp -R 恢复旧 data；只启动 PG。

启动前外层 data、内层 pgdata 都为 0:0、700；日志实际出现：

~~~text
mkdir: cannot create directory ‘/var/lib/postgresql/data’: Permission denied
~~~

官方入口可修复 PGDATA 子目录的用户，却不会替 postgres 打通 root:root、700 的外层 data；实查失败后外层仍为 0:0、700，子目录变成 999:0、700。因此只改 pgdata 内层仍不足。root 启动 Docker/Compose 不代表 PG 进程以 root 运行。

**实际有效的修复：** 先停 PG，核对当前镜像的 UID/GID、真实数据和日志挂载后执行。以下 999:999 只对应本次实际镜像。

~~~bash
cd /data/dts-stack
docker-compose -p dts-stack -f docker-compose.legacy.yml stop -t 120 dts-pg
test ! -e services/dts-pg/data/pgdata/postmaster.pid
chown -hR 999:999 services/dts-pg/data logs/postgresql
chmod 700 services/dts-pg/data services/dts-pg/data/pgdata
chmod 750 logs/postgresql
stat -c '%n %u:%g %a' services/dts-pg/data services/dts-pg/data/pgdata logs/postgresql
docker-compose -p dts-stack -f docker-compose.legacy.yml up -d --no-build dts-pg
docker exec dts-stack_dts-pg_1 sh -c 'pg_isready -U "$POSTGRES_USER" -d postgres'
~~~

预期：data 和 pgdata 为 999:999、700；日志目录为 999:999、750；pg_isready 接受连接，PG healthy，不再重启。本次新机 SELinux 为 Disabled；现场若 Enforcing，还须核对正式 Compose 的卷标签和 AVC 记录，不能靠 chmod 777 或关闭安全机制解决。

整目录 root chown 还影响 Airflow、ES、dbt 等不同运行用户。本次依据事前 NUL 数值属主清单恢复 **16,050 个非 PG 路径**，再单独设置 PG 数据/日志。不要把整个部署目录统一改成 999、1000 或 root。

若已错误修改全目录：先停栈，用事前完整元数据/ACL 备份还原对应路径，再恢复正确 PG 属主。仅恢复 owner 不能补回被 chown 清除的 setuid/setgid/capability；没有基线时依据每项正式挂载和目标镜像核实，不凭文件用户名猜测。

## 6. 拷旧库也要保留旧数据密钥，保留新机域名/路径

本次公共 PG 库名、账号和口令对应值一致。仍发现六项数据绑定密钥不同：

~~~text
AIRFLOW_FERNET_KEY
ANALYTICS_ENCRYPTION_SECRET
DTS_INFRA_ENCRYPTION_KEY
OAUTH2_ADMIN_CLIENT_SECRET
OAUTH2_PLATFORM_CLIENT_SECRET
OPENMETADATA_JWT_SECRET
~~~

复制 Keycloak 数据库后，用新环境原 client secret 请求返回 401，旧 secret 返回 200。这是凭据不匹配，反复调整启动顺序不能修复。

使用已提交、校验过的工具附件；不要 source/eval 旧 .env，不要整份覆盖新 .env：

~~~bash
DTS_OPS=/data/dts-upgrade-tools/本次工具提交/upgrade
DTS_SECRET_REPORT="$DTS_E/private/site-secret-plan"
(cd "$DTS_OPS"; sha256sum --status -c SHA256SUMS)
bash "$DTS_OPS/site-secrets.sh" plan \
  "$DTS_E/private/old-site.env" "$DTS_NEW/.env" "$DTS_SECRET_REPORT"
cat "$DTS_SECRET_REPORT/keys.tsv"
# 审核计划后，应用要求整个目标 Compose 项目停止。
docker-compose -p dts-stack -f "$DTS_NEW/docker-compose.legacy.yml" stop -t 120
bash "$DTS_OPS/site-secrets.sh" apply "$DTS_SECRET_REPORT" dts-stack --yes
~~~

计划只替换上述六个键，其他新机域名、SSO 地址、路径和镜像设置保留；before.env/after.env 属于机密备份。源/目标/计划有漂移、PG 凭据/库名等对应项不一致、项目仍在运行、重复执行或符号链接目标都会拒绝。失败后不要手改计划绕过摘要校验；重新核实生成新计划。

本次计划已 APPLIED，不要重复应用。PG 此时如仍在运行，应先停全栈，再执行 apply；apply 不会自动启动服务。

## 7. 旧模型阻塞：先归档副本，再让产品正常迁移

第一次全栈启动，平台在 20260801_05_retire_modeling_plan_version_review.xml 报 MODELING_PLAN_VERSION_REVIEW_RETIREMENT_BLOCKED。这是数据前置条件，不是权限修复失败或启动顺序问题。

2026-10-20 冻结样本：1 个计划、14 个 SQL 模型、1 个版本、0 个评审、各 **98** 条旧模型授权/归属。10-19 记录的各 14 条是当时快照；不得硬套到当前数据或客户库。

只在**新机独立副本**执行 archive-06patch-sample.sql。该 SQL 为本次样本专用；会检查精确数量、外部 FK、DELETE 触发器、ModelSpec 绑定和已存在归档。数据不同就停止，另外评审方案。

~~~bash
# 所有应用保持停止，先再次冷备整个 PG；目标目录必须不存在。
test -z "$(docker ps -q --filter label=com.docker.compose.project=dts-stack)"
test ! -e "$DTS_NEW/services/dts-pg/data/pgdata/postmaster.pid"
test ! -e "$DTS_E/old-copy-before-model-archive"
cp -a --reflink=never "$DTS_NEW/services/dts-pg/data" "$DTS_E/old-copy-before-model-archive"
(cd "$DTS_NEW/services/dts-pg/data"; find . -type f -print0 | sort -z | xargs -0 -r sha256sum) \
  > "$DTS_E/before-model-archive-files.sha256"
(cd "$DTS_E/old-copy-before-model-archive"; sha256sum --status -c "$DTS_E/before-model-archive-files.sha256")
docker-compose -p dts-stack -f "$DTS_NEW/docker-compose.legacy.yml" up -d --no-build dts-pg
docker exec -i dts-stack_dts-pg_1 sh -c \
  'exec psql -X -U "$POSTGRES_USER" -d dts_platform -v ON_ERROR_STOP=1 -v copy_confirmed=true' \
  < "$DTS_OPS/archive-06patch-sample.sql" > "$DTS_E/archive-dry-run.log" 2>&1
grep DRY_RUN_ROLLED_BACK "$DTS_E/archive-dry-run.log"
# 校验 dry-run 后源记录仍存在、归档 schema 不存在，再批准应用到副本。
docker exec -i dts-stack_dts-pg_1 sh -c \
  'exec psql -X -U "$POSTGRES_USER" -d dts_platform -v ON_ERROR_STOP=1 -v copy_confirmed=true -v apply=true' \
  < "$DTS_OPS/archive-06patch-sample.sql" > "$DTS_E/archive-apply.log" 2>&1
~~~

本次完整行归档位于 dts_platform.dts_upgrade_archive_20261020，PUBLIC 无访问权限；使用 JSON 双向 EXCEPT ALL 比较后，才移除在线旧模型记录及精确类型的旧资产引用。没有删除仓库业务表、分析大屏或其他资产。SQL 默认 ROLLBACK；缺少或拒绝副本确认时实际退出 3，已在 PG 17.6 验证。此前发现并修复 psql 忽略 "\quit 2" 参数的问题，必须使用修复后的工具附件。

随后对实际 dts_platform、dts_analytics 跑附件 preflight.sql 并检查退出码。接入服务本次共用实际平台库，没有名为 dts_ingestion 的独立库；不要凭服务名拼数据库名。

模型允许重建，不代表可删除原表、原建模档案或大屏查询依赖。归档不是通用客户清库脚本；不得在旧机原库执行，不修改 Liquibase 账本，不跳过 changeSet。

## 8. 启动前暂停副本 DAG，启动后逐层验收

在停止应用、仅 PG 运行时，记录副本 airflow 库的 dag_id/is_paused，再在副本把已有 DAG 置为暂停。本次实际 23 条、原 22 条未暂停，操作记录留在 copied-dags-paused-before-new-start.log。原服务器 DAG 未作暂停/恢复状态修改。

~~~bash
cd "$DTS_NEW"
docker-compose -p dts-stack -f docker-compose.legacy.yml up -d --no-build
docker ps -a --filter label=com.docker.compose.project=dts-stack \
  --format '{{.Names}} {{.Status}}'
docker exec -i dts-stack_dts-pg_1 sh -c \
  'exec psql -X -q -U "$POSTGRES_USER" -d dts_analytics -v ON_ERROR_STOP=1' \
  < "$DTS_OPS/screen-inventory-tsv.sql" > "$DTS_E/screens-after.tsv"
diff -u "$DTS_E/screens-before.tsv" "$DTS_E/screens-after.tsv"
~~~

等依赖健康和初始化结束，不反复 down/init。检查实际容器 Image ID 对应冻结清单；同名 tag 相同不等于实际镜像相同。每个初始化容器都须确认退出码 0，常驻容器按各自有无 healthcheck 判断。

首次启动时平台迁移到 20261019_04_model_import_durable_job_inputs.xml、账本锁 false；当时新项目 20 容器实际 Image ID 均与演练前一致、16 个原标签指针未变。后续已从正式包更新三项应用，见下方最新记录。3 个大屏、0 个版本、0 个授权的 TSV 完全一致。

### 首轮失败证据（正式修复前，保留供排障）

实际调用 Google Chrome 154，通过 CDP 完成登录、列表、编辑/预览访问，另在旧域名同账号对照；证书忽略仅用于此测试，不证明客户证书信任或 Chrome 95 兼容。

| 检查 | 旧机 | 新机副本 |
|---|---|---|
| xiezm 登录 | 成功 | 成功 |
| /bi/api/screens | 200，可见大屏 3 | 200，空数组 |
| /bi/api/screens/3 草稿 | 200 | 403 Forbidden |
| 大屏 3 预览 | 200，Chrome 可见原看板及甘特 | 409，密级快照失效/重算中 |
| 大屏内容数据 | 冻结清单有 3 个 | 对账完全一致 |
| 新版密级快照 | 原版本不依赖该快照 | 3 个快照 ID 均空 |

三个屏的既有密级/手工下限分别 INTERNAL、INTERNAL、SECRET。本次没有改成公开，没有扩大用户角色/授权，也没有保存加载失败的空白编辑画布。

现成迁移入口：AnalyticsClassificationMigrationResource；需要 ROLE_ADMIN / ROLE_GOV_ADMIN / ROLE_DATA_STEWARD / ROLE_INFRA_ADMIN 之一。用 xiezm 调用 dry-run 实际被拒绝，HTTP 500、message=Access Denied，迁移 run 表仍为 0。这是首轮历史失败。后续已发布自动、幂等的正式补齐 Worker，复用同一迁移服务并保留原密级，不再依赖新增管理员账号；最新结果见下一小节。

自动补齐受控关闭、暂停或需要人工处置时，管理员可登录**新机**按顺序使用正式接口：

| 顺序 | 方法与路径（业务域名前缀 /bi） | 操作要求 |
|---|---|---|
| 1 | POST /api/admin/classification-migrations/dry-run | JSON：idempotencyKey 取本次唯一编号，batchSize=200；保存返回 id |
| 2 | GET /api/admin/classification-migrations/{id}/items | 核对每项来源、既有密级和 decision；BLOCKED 项须逐项处理 |
| 3 | POST /api/admin/classification-migrations/{id}/apply?batchSize=200 | 用审核后的同一 run，逐批执行；记录 APPLIED/FAILED/SKIPPED |
| 4 | GET /api/admin/classification-migrations/{id} | 不只看 HTTP 200；确认状态和失败数，并复核全部 item |
| 5 | 原查看/编辑账号重登 | 检查列表、编辑、预览、原链接、组件查询及同截点指标 |

这些接口会写迁移台账和派生密级元数据。仍须审查依赖、保留原下限，不能直接用 SQL 伪造 CURRENT 快照或打开权限兜底。若源身份/表/连接无法解析，先补齐正式资源映射，再重试失败项。不可把数据库行数一致当作客户大屏可用。

### 最新正式修复后的现场检查顺序

1. 使用正式交付包与其 manifest 核对三项应用；旧实际镜像先 save，按 ID 留存。最新源码、包 SHA256 和镜像 ID 见 PRESERVATION-ACCEPTANCE.md，不能仅看 :1.0.0。
2. 用包内 dts-upgrade-lite plan 核对 runtime 文件、Compose、env 和 PG 兼容性；有真实差异按正式 apply 处理。本轮最终 plan 无差异，仅由部署 Compose 加载正式归档并 force-recreate 三项服务，未复制开发文件。
3. 等待健康和初始化成功；自动 Worker 启动约 60 秒后补齐，每 60 秒重试。使用 PRESERVATION-ACCEPTANCE.md 的只读台账 SQL 查 run 与每项，不能仅看 HTTP 200。
4. 当前固定批次 3 项：屏 1/3 APPLIED；屏 2 FAILED。旧机只读查询确认屏 2 原定义就有 12 处 {{DATABASE_ID}}，不是升级新引入；不猜连接、不删屏。批次整体仍为 FAILED，交业务确认待配置草稿。
5. 按保留验收文档同时导出 dts_admin、dts_keycloak、dts_analytics 指纹，与冻结副本 diff，三份差异必须为空或有逐项批准的真实解释。
6. PC 用原账号原域名，Ctrl+Shift+R / Ctrl+F5 完整刷新，再检查列表、编辑、预览、原链接和全部查询。仅跳同一 hash 路由会继续使用内存中的旧 JS。不得保存加载失败的空画布。
7. 本轮原账号仅拥有屏 3：列表返回 [3]，草稿/预览均 200、28 个组件；六 KPI 与旧版一致，甘特恢复原名称。真实 Chrome 154 在 1366×768、768×900 验证 20 行展开/2 行收起、月/季度切换，控制台/HTTP 错误为 0。未替代客户全量屏/发布/授权/Chrome95 验收。

## 9. 保留状态与回退

按用户选择，新机保留已修复的旧库升级副本、23 个 DAG 暂停，继续等待客户全量资产及受控加工验收；旧机继续原服务。不要自动恢复新机原库，不要删除任何备份。

如果后续明确决定回退新机演练环境：停止整个新项目 → 冷归档当前失败/升级副本 → 用 new-pg-data 独立恢复原新库 → 恢复配套 private/site.env → 修复匹配的数值权限 → 用原实际镜像/Compose 重建 → 验证原新库/登录/页面。不能把升级后的 PG 配旧镜像降级启动，也不能只把归档模型行插回已经被新版删除的表。

本次已实际 docker save 原 16 镜像集合（约 12 GB）、验证 SHA256/tar，并实际 load 正式新包；尚未将旧归档 load/恢复原引用，也未回滚到原新环境。归档可用不等于已完成回退演练。客户 node2 同机原 tag 被覆盖时，必须恢复归档的实际旧镜像及原引用，详见主手册。

## 10. 实际证据、交付边界和后续动作

两机各有独立证据目录：
/data/dts-upgrade-evidence/root-copy-20261020T045906Z。

新机保留：

| 证据 | 内容 |
|---|---|
| new-pg-data | 演练前新库冷备，约 244 MiB；SHA256、独立 inode 已校验 |
| old-pg-data.tar.gz | 源机冷归档，约 40 MiB；SHA256 155e5c99b5faf91e24d19381e40131feaa7ebba89c01a03bc39a2231f45fb34a |
| old-copy-before-model-archive | 归档旧模型前的副本冷备，约 217 MiB |
| pg-permission-failure.log | 实际 permission denied 与重启故障 |
| private/new-stack-owners-before.nul、new-stack-acl-before.txt | 整目录 root chown 前的数值属主和权限基线 |
| private/site-secret-plan | 私有 before/after .env 与摘要，状态 APPLIED |
| archive-models-packaged-dry-run.log、archive-models-apply.log | 回滚预演与新副本实际归档回执 |
| preflight-after-archive-*.log | 产品迁移前的数据预检 |
| screens-old-before.tsv、screens-after-upgrade.tsv、screens-final-compare.diff | 3 个屏完全一致，diff 为空 |
| containers-after-upgrade.txt、image-ids-before.tsv | 容器及原镜像 ID |
| private/ | 完整配置、日志、认证响应等机密证据；不得入 Git |

实际用于迁移的工具提交：
84601d1cb2007788de75b6bfcb2254df1b4d5f8c。
工具包：
builds/offline/upgrade-tools-stage1b-84601d1cb2007788de75b6bfcb2254df1b4d5f8c.tar.gz。
包 SHA256：
122052c40c9f35f13abd39c9a2acdb3b2dbfeab1582fc3a631d91ef2ca83fb7f。
文档最终版会再次从干净提交构建工具附件，包内 SOURCE_COMMIT 和 SHA256SUMS 为准。

**首次冷复制阶段未构建/加载产品镜像或正式应用离线包（历史记录，已被后续正式发布取代）。** 复用新机既有 ARM64 镜像；平台、前端、分析服务标签均为 1.0.0，但现有 OCI revision 分别为 8242f5c7、fd1f52f9、238512d8，不是同一源码提交。20 容器 ID 一致只能证明本轮没有换镜像，不能证明同提交在线/离线交付一致性；正式发布还须完成统一交付清单核验。

首次冷复制阶段结果（历史）：源码/工具 40 个 Shell 用例、12 个密钥迁移用例通过；归档确认拒绝、dry-run 回滚及实际 apply 已由 PG 17.6 验证。工具附件：已正式打包校验。容器部署：已恢复运行。真实页面：登录通过，大屏访问因密级迁移未完成而失败。dbt/Airflow 数据加工端到端、客户全量屏/发布/权限/Chrome95、镜像回退与原新库恢复均未验收。

后续正式产品发布已完成：三项应用来自 3b8b5f30269e46f6cec556ddb38c6176ec02043e，正式包、镜像 ID、Chrome 和用户/大屏对账见 PRESERVATION-ACCEPTANCE.md。最终运行仍为 17 常驻 + 3 初始化退出 0；新 .env 和其余镜像 ID 不变。下一步是客户全量资产、Chrome95、受控加工及回退验收；不自动恢复副本调度。

最终证据目录另含 before-screen-fix/images/images.tar（旧 16 镜像实际归档）、pre-screen-fix-cold（修复前冷库）、private/screen-preservation-plan、private/screen-preservation-service-publish.log、private/preservation-after-gantt（三份空 diff）、private/user-preservation/keycloak-supplement.diff、private/browser、containers-final-audit.tsv、images-after-final-publish.tsv。证据保留在外部受限目录，不放入 Git。
