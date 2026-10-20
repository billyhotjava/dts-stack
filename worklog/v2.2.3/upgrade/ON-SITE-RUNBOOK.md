# 现场操作手册：06patch → v2.2.3（node2 停机切换）

2026-10-20 新增 [跨机 PG 复制与权限修复实操](PG-COPY-REHEARSAL-20261020.md)：旧机 116.204.25.38 → 新机 116.204.84.99:/data/dts-stack。本次 PG/密钥/旧模型迁移、三项应用正式发布、原账号大屏 3 的真实 Chrome 验收已完成；用户与大屏指纹一致。1 个旧库未绑定数据源模板保留待配置，完整结果见 [保留范围与验收](PRESERVATION-ACCEPTANCE.md)。下面 10-19 的“未执行”及数量是当日记录；本页 /data/newdts 同机方案不能直接套到跨机演练。

先看 [旧机实查记录](OLD-ENVIRONMENT-20261019.md)，再按本手册逐步执行。本版现场入口为纯 Bash，不需要宿主机 Python/jq；数据库命令使用 PG 容器内 psql。工具原理和参数见 [README.md](README.md)，执行结果填入 [ACCEPTANCE.md](ACCEPTANCE.md)。

本手册沿用已讨论的方案：旧目录保留，新版运行在 /data/newdts，先停旧栈，再复制独立数据，最后通过 node2 原域名验收。原默认部署目录的变更须列入正式发布方案；维护前准备好新目录的正式运行文件和经审核的站点配置。这里的命令不是“一键升级脚本”，不要整篇粘贴执行。

2026-10-19 对 116.204.25.38 只做了盘点、SQL 只读预检、域名入口探测和运行比对；没有停服、创建新卷、复制数据库、加载/重打标签镜像、运行 init/apply 或清理旧模型。当前已发现旧建模记录及目录引用会阻塞新版迁移，尚不具备直接 apply 的条件。

## 1. 先分清模拟机和客户 node2

| 项目 | 本次模拟旧机（已核实） | 客户现场 |
|---|---|---|
| 登录 | ssh root@116.204.25.38 | 通过 BMC 进入 node2 |
| 旧部署目录 | /opt/s10-stack/06patch | 原约定 /data/dts-stack；执行前以容器标签为准 |
| 旧 Compose 项目 | 06patch | 从容器标签读取，不按目录名猜 |
| 旧 PG 容器 | 06patch_dts-pg_1 | 用 docker ps 确认 |
| Compose 文件 | docker-compose.legacy.yml | 带齐实际 override/env-file |
| 业务域名 | bi.old.yuzhicloud.com | 保持客户原域名与防火墙入口 |
| 新目录/项目 | /data/newdts / newdts（本次未创建） | 由正式发布方案确认 |
| 环境 | 麒麟 V10，ARM64，Docker 18.09/API 1.39，Compose 1.29.2 | 重新核对实际值 |

密码由运维人员交互输入，不写进手册、命令历史或 Git。本次 SSH 已可直接登录，文档不保存用户提供的密码。

打开独立 Bash 会话执行；要求 Bash 4.4+、GNU coreutils/findutils、Docker 及可离线运行的 Compose。没有可执行 Compose 时先补齐正式 ARM64 离线工具，不能现场 pip/联网安装。脚本不会安装依赖。命令失败时停止当前步骤，不接着尝试启动服务：

~~~bash
bash
set -euo pipefail
umask 077

# 模拟机使用此容器名；客户 node2 必须先替换为实际 PG 容器名。
DTS_ANCHOR='06patch_dts-pg_1'
DTS_OLD="$(docker inspect "$DTS_ANCHOR" --format '{{ index .Config.Labels "com.docker.compose.project.working_dir" }}')"
DTS_OLD_PROJECT="$(docker inspect "$DTS_ANCHOR" --format '{{ index .Config.Labels "com.docker.compose.project" }}')"
DTS_PG_IMAGE="$(docker inspect "$DTS_ANCHOR" --format '{{.Config.Image}}')"

DTS_NEW='/data/newdts'
DTS_NEW_PROJECT='newdts'
DTS_OPS='/data/dts-upgrade-tools/本次已提交版本/upgrade'
DTS_PACKAGE='/data/releases/本次正式升级包.tar.gz'
DTS_RELEASE='/data/releases/本次独立解压目录'
DTS_BACKUP="/data/dts-backups/pre-v223-$(date +%Y%m%d-%H%M%S)"

test -n "$DTS_OLD_PROJECT"
test -f "$DTS_OLD/.env"
test -f "$DTS_OLD/docker-compose.legacy.yml"
test "$DTS_NEW" != "$DTS_OLD"
test "$DTS_NEW_PROJECT" != "$DTS_OLD_PROJECT"
test -x "$DTS_OPS/run-ops.sh"
printf '旧目录=%s\n旧项目=%s\n新目录=%s\n新项目=%s\n' \
  "$DTS_OLD" "$DTS_OLD_PROJECT" "$DTS_NEW" "$DTS_NEW_PROJECT"
~~~

预期：模拟机打印旧目录 /opt/s10-stack/06patch、旧项目 06patch。客户打印自己的实际值。值不符就停止，不能把模拟机路径套到现场。

## 2. 先校验新包和工具，暂不导入镜像

新包来自干净提交的正式构建，交付清单包含源码 SHA、ARM64 镜像 ID/digest、包 SHA256。工具也须为已提交版本，作为受控附件提供；通用包当前不自动包含 worklog/upgrade，缺附件时先补齐交付，不能临时从开发目录给运行容器打补丁。

~~~bash
test -f "$DTS_PACKAGE"
(
  cd "$(dirname "$DTS_PACKAGE")"
  sha256sum -c "$(basename "$DTS_PACKAGE").sha256"
)
test ! -e "$DTS_RELEASE"
install -d -m 700 "$DTS_RELEASE"
tar -xzf "$DTS_PACKAGE" -C "$DTS_RELEASE"

DTS_EXTRA="$DTS_RELEASE/extra"
if test -d "$DTS_RELEASE/misc"; then DTS_EXTRA="$DTS_RELEASE/misc"; fi
test -d "$DTS_EXTRA"
test -d "$DTS_RELEASE/images"
test -f "$DTS_RELEASE/dts-stack/bin/dts-upgrade-lite"
test -f "$DTS_EXTRA/release-manifest.json"
test -s "$DTS_EXTRA/files-checksums.txt"
test -s "$DTS_EXTRA/checksums.txt"
"$DTS_OPS/run-ops.sh" --help
~~~

只解压，不执行包内新装 Quick Start，不运行 init.sh，也不按 DEPLOY.md 的新装示例提前 docker load。已有密码、数据源加密密钥、Fernet key 和 SSO 配置需要与旧库一起保留。

`dts-platform` 与 `dts-platform-webapp` 已恢复固定 `1.0.0`；所有正式镜像仍以对应已提交的 `imgversion.conf` 为准。同名标签必须按实际 Image ID 区分，不能凭标签相同判定无需升级。旧机 dbt-core 实测 1.11.2、dbt-postgres 1.10.0；本次检查的新分支声明 IMAGE_DBT=dts-dbt:1.10.0。最终以本次正式包的配置、镜像和实际内置版本核对，不能擅自沿用旧 dbt 镜像。

## 3. 在线盘点、封存旧镜像和现场文件

inventory 会创建 DTS_BACKUP，要求该目录原先不存在，不要提前 mkdir 它：

~~~bash
"$DTS_OPS/run-ops.sh" inventory \
  --target "$DTS_OLD" --anchor "$DTS_ANCHOR" \
  --output "$DTS_BACKUP" --compose-file docker-compose.legacy.yml

declare -p DTS_ANCHOR DTS_OLD DTS_OLD_PROJECT DTS_PG_IMAGE \
  DTS_NEW DTS_NEW_PROJECT DTS_OPS DTS_PACKAGE DTS_RELEASE DTS_EXTRA DTS_BACKUP \
  > "$DTS_BACKUP/operator-vars.sh"

"$DTS_OPS/run-ops.sh" backup-images --snapshot "$DTS_BACKUP" --yes
"$DTS_OPS/run-ops.sh" verify-images --backup "$DTS_BACKUP/images"
~~~

预期：旧机实际盘点为 21 个服务、18 个镜像引用、0 条警告。现场数量可能不同；旧 metrics、dbt、Addax、一次性服务不能漏。警告必须核实，归档另外保留一份，并在获准的隔离 Docker 节点实际 load 验证。

上面的 backup-images 直接按实际 Image ID 执行 docker save，不创建额外标签、不改变原正式标签、不启动服务。SHA256 和 tar 校验只证明归档可读，须在授权隔离 Docker 节点执行 restore-images --allow-other-daemon 做真实加载及原引用恢复验证。本次实查没有执行该命令，不能把已完成的盘点当作旧镜像已备份。

本版快照为 `shell-tsv-v1`：meta.tsv、images.tsv、containers.tsv、mounts.tsv、services.tsv、pg.tsv 和 SHA256SUMS。历史 Python JSON 快照只保留为证据，不能混用；换工具后重新盘点到新的外部目录。private-config 中已有 .env/Compose 副本。还应按实际挂载备份证书、驱动、上传资源、dbt profiles/模型、DAG、Airflow 配置和站点配置；不要只备份 PG。原目录继续作为完整旧恢复点，模型允许重建也不能删掉原表数据和大屏依赖的查询。

保留 operator-vars.sh 的位置。BMC 会话断开后，进入 Bash 并 source 这个受限文件恢复路径变量；不要重新生成另一个 DTS_BACKUP 覆盖执行记录。

## 4. 跑旧库预检，先识别不能直升的数据

~~~bash
for DTS_DB in dts_platform dts_analytics; do
  if docker exec -i "$DTS_ANCHOR" sh -c \
    'exec psql -X -q -A -t -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1' \
    readonly "$DTS_DB" < "$DTS_OPS/preflight.sql" \
    > "$DTS_BACKUP/preflight-old-$DTS_DB.log" 2>&1; then
    printf '%s: 只读预检通过\n' "$DTS_DB"
  else
    printf '%s: 需要处理，先阅读 %s\n' "$DTS_DB" "$DTS_BACKUP/preflight-old-$DTS_DB.log"
  fi
done
~~~

本次旧机的确定阻塞如下：

| 对象 | 记录数 |
|---|---:|
| modeling_plan | 1 |
| modeling_sql_model | 14 |
| modeling_plan_version | 1 |
| asset_grant 中旧模型资产引用 | 14 |
| asset_ownership 中旧模型资产引用 | 14 |

dts_platform 的预检返回 3，dts_analytics 返回 0。这不是启动顺序问题，也不是数据质量告警；新版移除旧建模结构前要求相应数据和引用已迁移或归档。

正确做法是保留旧库原状，在隔离副本上验证本次归档/迁移方案。正式切换时仅在新 PG 副本执行已经审核、演练的方案，再运行预检。不要为了让预检变绿修改原库，不要只删模型表而遗漏授权、归属引用，也不要清空大屏表、修改 Liquibase 账本或跳过 changeSet。

10-20 已在独立跨机副本完成本样本归档与实际升级，见 PG-COPY-REHEARSAL-20261020.md；客户同机方案仍须在自己的副本验证适用性，不能直接把样本归档脚本套到任意客户库。

## 5. 维护前确认新目录与站点配置已由正式交付准备好

本流程不临时编制新的部署器。/data/newdts 必须来自完整正式交付及已审核的站点配置，不能复制开发工作区，也不能只把新 JAR、脚本或 Compose 单独塞进运行目录。只有通用包、没有站点配置时，先完成交付准备，不能进维护窗口才重新 init 生成密码。

| 必查项 | 新目录要求 |
|---|---|
| STACK_ROOT | /data/newdts |
| DTS_DBT_HOST_PROJECT_DIR | /data/newdts/services/dts-dbt |
| BASE_DOMAIN、SSO、证书 | 保持现场原入口；模拟机为 old.yuzhicloud.com |
| PG 库名/账号/密码、加密密钥、Fernet key | 与复制的旧库匹配 |
| IMAGE_* | 与本次正式包 imgversion.conf、发布清单逐项一致 |
| Compose | 新版正式配置加已审核现场参数；旧 metrics/旧 Hetu 路由差异已处理 |
| 驱动、上传、profiles、DAG/模型 | 按发布迁移清单准备；旧 DAG 固化路径不能照搬后直接开调度 |
| PG 目录 | 不存在或为空；未启动过新库 |
| Kafka / ES | 新项目的独立卷，不能写旧卷 |

~~~bash
test -f "$DTS_NEW/.env"
test -f "$DTS_NEW/docker-compose.legacy.yml"
(
  cd "$DTS_NEW"
  docker-compose -p "$DTS_NEW_PROJECT" -f docker-compose.legacy.yml config -q
)
~~~

检查渲染后的挂载和环境值，敏感结果仅受限保存。config -q 只证明配置能解析，不能证明密码、路径和数据迁移正确。

旧机的 Kafka、ES 均是默认 local 驱动、Options=null、Compose 没有自定义 name/external。默认卷名带项目名前缀；其实际卷 Labels=null，所以用项目标签过滤 volume ls 会漏掉它们，须从容器 Mounts 反查：

~~~bash
DTS_OLD_KAFKA_VOLUME="$(docker inspect dts-kafka --format '{{range .Mounts}}{{if eq .Destination "/var/lib/kafka/data"}}{{.Name}}{{end}}{{end}}')"
DTS_OLD_ES_VOLUME="$(docker inspect dts-elasticsearch --format '{{range .Mounts}}{{if eq .Destination "/usr/share/elasticsearch/data"}}{{.Name}}{{end}}{{end}}')"
test -n "$DTS_OLD_KAFKA_VOLUME"
test -n "$DTS_OLD_ES_VOLUME"
declare -p DTS_OLD_KAFKA_VOLUME DTS_OLD_ES_VOLUME >> "$DTS_BACKUP/operator-vars.sh"
docker volume inspect "$DTS_OLD_KAFKA_VOLUME" "$DTS_OLD_ES_VOLUME" \
  > "$DTS_BACKUP/old-volumes.json"
~~~

预期：模拟机为 06patch_dts-kafka-data、06patch_elasticsearch-data。若新项目是 newdts，默认新卷名为 newdts_dts-kafka-data、newdts_elasticsearch-data。保留旧项目名会自动复用旧卷，但会失去本方案要求的数据隔离，因此本流程采用新项目和独立副本。

Kafka 的 /etc/kafka/secrets、/mnt/shared/config 还有两个匿名卷，本次检查均为空。客户现场必须重新核对；非空时先把其内容和稳定挂载纳入正式迁移/回退配置，不能套用空卷处理。

## 6. 经批准进入维护窗口：冻结、停旧栈、复制独立状态

先停止编辑/发布，暂停接入、MDM 和加工，排空在途及排队任务。记录并暂停 Airflow DAG；暂停 DAG 不会取消已经运行或排队的任务：

~~~bash
# 从 Airflow 元数据库读取原先启用的 DAG，无需解析 JSON。
docker exec -i "$DTS_ANCHOR" sh -c \
  'exec psql -X -q -A -t -U "$POSTGRES_USER" -d airflow -v ON_ERROR_STOP=1' \
  <<'SQL' > "$DTS_BACKUP/airflow-to-resume.txt"
BEGIN READ ONLY;
SET LOCAL lock_timeout='3s';
SET LOCAL statement_timeout='60s';
SELECT dag_id FROM dag WHERE is_paused IS FALSE ORDER BY dag_id;
ROLLBACK;
SQL
awk 'length && $0 !~ /^[A-Za-z0-9_][A-Za-z0-9_.-]*$/ {exit 1}' \
  "$DTS_BACKUP/airflow-to-resume.txt"
while IFS= read -r DTS_DAG; do
  docker exec dts-airflow-scheduler airflow dags pause "$DTS_DAG"
done < "$DTS_BACKUP/airflow-to-resume.txt"

docker exec -i "$DTS_ANCHOR" sh -c \
  'exec psql -X -q -A -t -U "$POSTGRES_USER" -d airflow -v ON_ERROR_STOP=1' <<'SQL'
BEGIN READ ONLY;
SET LOCAL lock_timeout='3s';
SET LOCAL statement_timeout='60s';
SELECT count(*) AS active_dag_runs FROM dag_run WHERE state IN ('running','queued');
SELECT count(*) AS pending_tasks FROM task_instance
 WHERE state IN ('running','queued','scheduled','restarting','up_for_retry','up_for_reschedule');
DO $check$
BEGIN
 IF EXISTS(SELECT 1 FROM dag_run WHERE state IN ('running','queued'))
 OR EXISTS(SELECT 1 FROM task_instance WHERE state IN
 ('running','queued','scheduled','restarting','up_for_retry','up_for_reschedule')) THEN
   RAISE EXCEPTION '仍有在途/排队任务，停止升级';
 END IF;
END $check$;
ROLLBACK;
SQL
~~~

预期两个计数都为 0；同时在运维页面确认平台接入/加工/同步无在途或排队任务。新配置还须确保后台出站同步和新建 DAG 不会在验收阶段自动跑。旧机本次只读检查为 3 个 DAG、1 个暂停、活跃运行/待处理任务均为 0；本次未执行暂停。

冻结后保存最终大屏及用户基线；提前预检使用其他文件名，不能替代冻结基线：

~~~bash
"$DTS_OPS/run-ops.sh" screens --container "$DTS_ANCHOR" \
  --database dts_analytics --output "$DTS_BACKUP/screens-before.tsv"
install -d -m700 "$DTS_BACKUP/private-preservation-before"
for DTS_KIND in admin keycloak; do
  docker exec -i "$DTS_ANCHOR" sh -c \
    'exec psql -X -q -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1' sh "dts_$DTS_KIND" \
    < "$DTS_OPS/$DTS_KIND-inventory-tsv.sql" \
    > "$DTS_BACKUP/private-preservation-before/$DTS_KIND.tsv"
done
(
  cd "$DTS_OLD"
  docker-compose -p "$DTS_OLD_PROJECT" -f docker-compose.legacy.yml down --timeout 120
)
"$DTS_OPS/run-ops.sh" assert-stopped --snapshot "$DTS_BACKUP"
~~~

核对残留 dbt/Addax 工作容器；不要全局停止 Docker 容器，Portainer 等其他服务不属于本次旧项目。不能带 down -v、--rmi 或执行 prune。

复制 PG，完整保留整个集群里的业务库、Keycloak、Airflow 和角色：

~~~bash
"$DTS_OPS/run-ops.sh" copy-pg \
  --snapshot "$DTS_BACKUP" \
  --destination "$DTS_NEW/services/dts-pg/data" \
  --target-image "$DTS_PG_IMAGE" \
  --receipt "$DTS_BACKUP/pg-copy.tsv" --verify-sha256 --yes
~~~

预期：生成复制回执；源未变化、目标独立、权限和全量 SHA256 比对通过。目标 PG data 目录必须不存在，父目录由正式交付准备好；即使空目录也不能直接覆盖。存在 postmaster.pid、符号链接/外部表空间、PGDATA 子挂载、在线占用、已有目标或 PG Image ID 不一致时会拒绝。PGDATA 外的日志子挂载不属于数据库文件，但其新路径仍须在正式配置中独立设置。不要删除 pid 或覆盖目标绕过。

然后为默认 Kafka/ES 数据卷创建独立副本。下面只适用于已经确认的 local 驱动、默认卷名，且新卷尚不存在；正式新 Compose 必须解析为同名新卷：

~~~bash
for DTS_VOLUME_KEY in dts-kafka-data elasticsearch-data; do
  if test "$DTS_VOLUME_KEY" = dts-kafka-data; then
    DTS_OLD_VOLUME="$DTS_OLD_KAFKA_VOLUME"
  else
    DTS_OLD_VOLUME="$DTS_OLD_ES_VOLUME"
  fi
  "$DTS_OPS/run-ops.sh" copy-volume --snapshot "$DTS_BACKUP" \
    --source-volume "$DTS_OLD_VOLUME" \
    --destination-volume "${DTS_NEW_PROJECT}_${DTS_VOLUME_KEY}" \
    --new-project "$DTS_NEW_PROJECT" --volume-key "$DTS_VOLUME_KEY" \
    --receipt "$DTS_BACKUP/volume-$DTS_VOLUME_KEY.tsv" --yes
done
~~~

预期：两个目标卷复制一致、原卷保留。额外非空匿名卷、驱动参数、自定义 external/name 均需单独方案，不按此循环猜测。空间预算需包含旧镜像归档、新旧 PG、副本的升级器冷备以及新旧卷；本机 PG 仅 202 MiB 的耗时不能套到客户大库。

## 7. 新 PG 副本处理后，再执行正式升级

只启动新 PG，应用仍不启动。原栈必须已经 down，避免 5432 等端口冲突：

~~~bash
(
  cd "$DTS_NEW"
  docker-compose -p "$DTS_NEW_PROJECT" -f docker-compose.legacy.yml up -d --no-build dts-pg
)
~~~

等待 PG 就绪后，在该副本执行已经审核并演练的归档/迁移方案，保留处理前的恢复点和记录。下面只做就绪探测和只读预检，不包含数据清理：

~~~bash
DTS_PG_READY=0
for DTS_ATTEMPT in $(seq 1 30); do
  if (
    cd "$DTS_NEW"
    docker-compose -p "$DTS_NEW_PROJECT" -f docker-compose.legacy.yml exec -T dts-pg pg_isready -q
  ); then DTS_PG_READY=1; break; fi
  sleep 2
done
test "$DTS_PG_READY" -eq 1

# 已审核的副本归档/迁移执行完成后，下面两库预检必须都返回 0。
for DTS_DB in dts_platform dts_analytics; do
  (
    cd "$DTS_NEW"
    docker-compose -p "$DTS_NEW_PROJECT" -f docker-compose.legacy.yml exec -T dts-pg sh -c \
      'exec psql -X -q -A -t -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1' readonly "$DTS_DB" \
      < "$DTS_OPS/preflight.sql" > "$DTS_BACKUP/preflight-new-$DTS_DB.log" 2>&1
  )
done
(
  cd "$DTS_NEW"
  docker-compose -p "$DTS_NEW_PROJECT" -f docker-compose.legacy.yml stop --timeout 120 dts-pg
)
~~~
此处不提供通用 DELETE/TRUNCATE：10-20 样本已完成旧模型及目录引用归档，完整行保留在副本归档 schema，业务仓库表、大屏和用户没有清理。客户数据仍需独立核对归档范围及 Liquibase 前提；副本预检和演练未通过，不进入 apply。新 PG 预检完成后先正常停库，避免依赖升级器内部默认的 10 秒停库超时。

plan 与 apply 都从新正式包执行，并显式传入项目名。升级器内部不传 -p，故必须用 COMPOSE_PROJECT_NAME 与上面的 newdts 保持一致：

~~~bash
COMPOSE_PROJECT_NAME="$DTS_NEW_PROJECT" bash "$DTS_RELEASE/dts-stack/bin/dts-upgrade-lite" plan \
  --target "$DTS_NEW" --source "$DTS_RELEASE/dts-stack" \
  --images-dir "$DTS_RELEASE/images" --extra-dir "$DTS_EXTRA" \
  --report-dir "$DTS_BACKUP/plan-new"
~~~

检查 summary.md、risk-list.txt、compose.diff、env-plan.tsv、运行文件计划；mode 必须是 legacy。报告可能含凭据，只在受控终端查看，不公开粘贴。升级器保留现有 Compose 和非镜像配置，不能靠 apply 自动合并旧 metrics/代理配置或修正 STACK_ROOT。

计划与迁移前置已确认后：

~~~bash
COMPOSE_PROJECT_NAME="$DTS_NEW_PROJECT" bash "$DTS_RELEASE/dts-stack/bin/dts-upgrade-lite" apply \
  --target "$DTS_NEW" --source "$DTS_RELEASE/dts-stack" \
  --images-dir "$DTS_RELEASE/images" --extra-dir "$DTS_EXTRA" \
  --report-dir "$DTS_BACKUP/apply-new" --force-recreate --yes
~~~

apply 会导入镜像、停目标栈、冷备目标 PG、更新运行文件并启动服务。源代码中的顺序是先 load_images 再 stop_stack，所以旧栈必须已在第 6 节停好，不能认为 apply 会先替你停旧栈再换同名标签。不要改用 restart，也不默认加 --skip-db-backup、--force 或 --remove-orphans。

## 8. 容器、大屏对账和 PC 页面验收

先把实际新镜像 ID 与正式包清单逐项核实，再保存预期清单；不能用“实际实例与它自己的快照一致”证明版本正确：

~~~bash
"$DTS_OPS/run-ops.sh" inventory \
  --target "$DTS_NEW" --project "$DTS_NEW_PROJECT" \
  --output "$DTS_BACKUP/new-expected" --compose-file docker-compose.legacy.yml
"$DTS_OPS/run-ops.sh" verify-runtime \
  --snapshot "$DTS_BACKUP/new-expected" --target "$DTS_NEW" --project "$DTS_NEW_PROJECT" \
  --previous "$DTS_BACKUP" --pg-receipt "$DTS_BACKUP/pg-copy.tsv" \
  --one-shot dts-airflow-init --one-shot dts-openmetadata-init \
  --one-shot dts-openmetadata-ingestion --output "$DTS_BACKUP/new-runtime.tsv"
DTS_NEW_PG="$(
  cd "$DTS_NEW"
  docker-compose -p "$DTS_NEW_PROJECT" -f docker-compose.legacy.yml ps -q dts-pg
)"
test -n "$DTS_NEW_PG"
"$DTS_OPS/run-ops.sh" screens --container "$DTS_NEW_PG" \
  --database dts_analytics --output "$DTS_BACKUP/screens-after.tsv"
"$DTS_OPS/run-ops.sh" compare-screens \
  --before "$DTS_BACKUP/screens-before.tsv" --after "$DTS_BACKUP/screens-after.tsv" \
  --output "$DTS_BACKUP/screen-compare.txt"
install -d -m700 "$DTS_BACKUP/private-preservation-after"
for DTS_KIND in admin keycloak; do
  docker exec -i "$DTS_NEW_PG" sh -c \
    'exec psql -X -q -U "$POSTGRES_USER" -d "$1" -v ON_ERROR_STOP=1' sh "dts_$DTS_KIND" \
    < "$DTS_OPS/$DTS_KIND-inventory-tsv.sql" \
    > "$DTS_BACKUP/private-preservation-after/$DTS_KIND.tsv"
  diff -u "$DTS_BACKUP/private-preservation-before/$DTS_KIND.tsv" \
    "$DTS_BACKUP/private-preservation-after/$DTS_KIND.tsv"
done
~~~

预期：新容器健康、PGDATA 及各挂载正确、不写旧目录/旧卷；`--one-shot` 仅填写确实应以退出码 0 完成的服务，长期运行服务不能列入；全部大屏、历史版本/当前发布状态和授权记录相符。新增、缺失、变更都会报差异，获准的迁移变更也要逐项复核，不自动当作丢失或直接放行。

用户/凭据指纹应与冻结基线一致；原用户需以原凭据实际登录。新版启动约 60 秒后自动补齐既有大屏密级，检查 run/items 见 PRESERVATION-ACCEPTANCE.md；原可用屏的失败阻塞放行，原未绑定模板单独确认并保留，不伪造快照。

在 BMC 终端可先用原业务域名探测本机代理，以下仅作连通性诊断：

~~~bash
DTS_BI_HOST='bi.old.yuzhicloud.com'  # 客户改为原业务域名
curl --noproxy '*' -skS --connect-timeout 5 --max-time 15 \
  --resolve "$DTS_BI_HOST:443:127.0.0.1" -o /dev/null -w '%{http_code}\n' \
  "https://$DTS_BI_HOST/"
~~~

HTTP 200、容器 healthy 或清单一致都不等于大屏验收成功。PC Chrome 通过 node2 原已开放入口，先 Ctrl+Shift+R / Ctrl+F5 完整刷新，使用真实普通用户/播放账号，逐个核对已发布屏、核心指标、筛选/联动/钻取/甘特、图片字体、自动刷新、原播放/分享链接、控制台和网络；检查实际 Chrome 95 和证书信任。上面的 -k 不验证证书链。

10-19 基线曾有 2 屏；10-20 冻结副本为 3 屏、0 版本、0 授权。原账号的大屏 3 已完成真实 Chrome 154 列表/编辑/预览、指标及甘特验收；屏 2 为原本未绑定模板。此样本不覆盖客户大量已发布屏、分享链接、授权及实际 Chrome 95，必须另行取得客户全量清单逐项验收。

验收通过后先受控验证一条接入→dbt→Airflow→状态回写→大屏刷新，记录外部数据写入，再逐步恢复批准的调度。不要把旧手工 DAG 全部直接打开。只有确认仍适用的原 DAG，才根据 airflow-to-resume.txt 逐项恢复；此前暂停的 DAG 保持暂停。

## 9. 失败回退：先恢复旧镜像，再启动旧环境

到回退截止时间、关键屏/权限/查询异常、迁移失败、镜像或挂载不符时，保持业务冻结，保存错误证据。独立副本方案回退使用完整旧目录和旧卷，不把新版迁移后的 PG 反向覆盖回旧库。

~~~bash
(
  cd "$DTS_NEW"
  docker-compose -p "$DTS_NEW_PROJECT" -f docker-compose.legacy.yml down --timeout 120
)
"$DTS_OPS/run-ops.sh" restore-images \
  --backup "$DTS_BACKUP/images" --stopped-project "$DTS_NEW_PROJECT" --yes
(
  cd "$DTS_OLD"
  docker-compose -p "$DTS_OLD_PROJECT" -f docker-compose.legacy.yml \
    up -d --no-build --force-recreate
)
"$DTS_OPS/run-ops.sh" verify-runtime \
  --snapshot "$DTS_BACKUP" --target "$DTS_OLD" --project "$DTS_OLD_PROJECT" \
  --one-shot dts-airflow-init --one-shot dts-openmetadata-init \
  --one-shot dts-openmetadata-ingestion --output "$DTS_BACKUP/rollback-runtime.tsv"
~~~

旧页面、查询、权限和挂载通过后，按原清单和业务确认恢复调度。保留新目录用于分析，保留旧目录/卷/镜像至约定期限；此处没有删除镜像、数据卷或清空数据库的步骤。新版已产生的外部写入或其他副作用，需要保留/补偿，不能因恢复旧 PG 就忽略。

不要直接调用会自动启动服务的 rollback 而未先恢复旧镜像。本手册的独立副本回退与“原目录 apply 后 --restore-db”的回退不同，两种方案不能混用。

`docker.sock` 是系统接口，检查中允许复用；其他共享旧可写挂载会拒绝。脚本不会停止不相关容器，发现残留工作任务时由操作者先核对。

## 10. 遇到这些现象先看什么

| 现象 | 下一步 |
|---|---|
| 提示 Python/jq 不存在 | 本版工具不会调用它们；核对是否拿到旧 run-ops.sh，勿混用旧 JSON 清单。Compose 自身必须是现场已可运行的离线客户端 |
| UPGRADE_PREFLIGHT_REVIEW_REQUIRED / Liquibase HALT | 看旧模型、历史版本和目录引用；在副本处理，不改账本、不清大屏 |
| Keycloak password authentication failed | 核对旧库与站点密码是否一致；不通过删除 .env 或重新 init 解决 |
| dbt 路径、profiles 或 DAG 报错 | 核对 STACK_ROOT、固化路径、权限、正式包运行脚本与实际 dbt 版本 |
| No such service / 旧 metrics 路由残留 | 核对新包脚本与 Compose 是否同提交，检查已审核的配置差异 |
| 标签一样但代码不对 | 比较实际容器 Image ID 与正式包/旧快照，不看 tag 字符串下结论 |
| 换目录后 Kafka/ES 看不到旧状态 | 检查项目名前缀和容器实际 Mounts，确认独立卷已复制 |
| curl 成功但大屏空白 | 用实际用户检查组件查询、数据源、权限、资源与 PC 浏览器，不只检查首页 |

现场完成时分别填写：源码/工具、正式包、旧恢复集合、应用迁移、容器、全量大屏、真实浏览器、回退演练。未执行的项保留 NOT_RUN。
