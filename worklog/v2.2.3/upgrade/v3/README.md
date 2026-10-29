# 06patch → v2.2.3 升级工具（v3）

只保留两种升级方式实际用到的脚本，目录自包含；不依赖 v1/v2 的编号步骤、设置文件或完成标记。

原地升级推荐使用新增总入口 **`upgrade-all.sh`**，一条命令串联预检、实际镜像 ID 备份、冷备、安装、迁移与技术验收；支持状态、续跑和回滚。完整目录与命令见 [一条命令升级](ONE-COMMAND.md)。新入口不需要 source 下面的变量文件，以下手工入口继续保留。

## 全局变量（现场只改 `dts-upgrade.vars`）

本次升级的文件全部放在 `/data/dtsbackup/<日期>` 下，部署目录不变。变量统一写在本目录的 `dts-upgrade.vars`：现场只改其中的 `DAY`（与日期目录同名），部署目录不是 `/data/dts-stack` 时再改 `T`；下文命令原样执行。

```bash
# 1. root 登录，建日期目录并放入交付物：两个 tar.gz 及其 .sha256、images/（镜像 tar 与 SHA256SUMS）
mkdir -p /data/dtsbackup/20261021 && cd /data/dtsbackup/20261021
sha256sum -c *.sha256
tar -xzf dts-upgrade-v3-*.tar.gz                   # 得到 dts-upgrade-v3/
(cd dts-upgrade-v3 && sha256sum -c SHA256SUMS)     # 改文件前校验；dts-upgrade.vars 不在其中
# 2. 只改这一个文件
vi dts-upgrade-v3/dts-upgrade.vars
# 3. 载入；每个新终端（新 ssh、su -、screen/tmux 新窗口）都要重新执行
source /data/dtsbackup/20261021/dts-upgrade-v3/dts-upgrade.vars
```

载入时打印全部变量和 `$B` 所在磁盘的可用空间，并检查：当前是 root；`$T` 是现有部署目录；本文件确实位于 `$V3`。最后一项不满足（`DAY` 与日期目录不同名，或工具包没解压在日期目录下）时提示 WARN 且不建目录；满足时自动创建 `$B`、`$IMG`、`$PGX`、`$E`（权限 700）。出现 WARN 先处理再继续。用 `bash dts-upgrade.vars` 执行不会保留变量，文件会拒绝。

`dts-upgrade.vars` 中的变量：

```bash
DAY=20261021                    # 本次升级日期，与 /data/dtsbackup 下的日期目录同名
T=/data/dts-stack               # 部署目录（不变）
B=/data/dtsbackup/$DAY          # 本次升级根目录，下面各目录都在其下
V3=$B/dts-upgrade-v3            # 本工具解压目录（tar 包自带 dts-upgrade-v3/）
PKG=$B/pkg                      # v2.2.3 no-images 部署包解压根目录
IMG=$B/images                   # v2.2.3 镜像 tar 及 SHA256SUMS
PGX=$B/pg-export                # 方式一：PG 数据导出目录，老、新节点用同一路径
E=$B/evidence                   # 各脚本的备份、计划与证据输出
```

| 变量 | 前置条件 | 用于 |
| --- | --- | --- |
| `DAY` | 与 `/data/dtsbackup` 下的日期目录同名；同一次升级始终不变，跨过零点也不改 | 全部 |
| `B` | 日期目录已建好；所在磁盘能放下镜像备份（按 `docker images` 合计预留）、v2.2.3 镜像 tar、部署目录副本和 PG 导出 | 全部 |
| `V3` | v3 工具包解压在 `$B` 下（本文件即 `$V3/dts-upgrade.vars`）并通过 `SHA256SUMS` 校验 | 全部 |
| `PKG` | 与本工具同一提交的 no-images 部署包已解压，`$PKG/dts-stack`、`$PKG/extra` 存在 | 方式二 plan；在工具包目录跑测试 |
| `IMG` | v2.2.3 全部镜像的 tar 与 `SHA256SUMS`，包括新 compose 引用、本机没有的第三方镜像 | 方式二 apply |
| `PGX` | 方式一老、新节点用同一个 `DAY`，路径相同 | 方式一 |
| `E` | 其下 `backup`、`plan`、`secret-plan`、`new-node-pg-data`、`images-06patch` 等输出目录须尚不存在，脚本拒绝覆盖；`fix-platform-ingestion.sh` 每次在 `$E` 下自动新建目录，重跑无需处理 | 全部 |
| `T` | 现有部署目录，含 `.env` 与 `docker-compose.legacy.yml` | 全部 |

不在 `$B` 下的固定位置：回滚时升级后的目录改名为 `$T.rollback-时间`；`fix-platform-ingestion.sh` 的项目锁在 `/data/dts-upgrade-evidence/fix-platform-ingestion-locks/`，`site-secrets.sh` 的锁为 `/data/.dts-upgrade-secret-lock`，运行结束即释放。

## 两种方式

| 方式 | 用途 |
| --- | --- |
| 一、新节点拷贝老节点 PG 数据 | 现场测试，不动生产节点 |
| 二、生产节点原地升级 | 正式升级：同一目录换产品文件与镜像 |

## 目录

| 文件 | 作用 |
| --- | --- |
| `dts-upgrade.vars` | 全局变量；现场只改 `DAY`（必要时 `T`），每个终端先 `source`；不在包内 `SHA256SUMS` 中 |
| `upgrade-all.sh` | 原地升级总入口：check / apply / resume / status / rollback；操作说明见 ONE-COMMAND.md |
| `inplace-upgrade.sh` | 方式二：`backup` / `plan` / `apply` / `rollback` |
| `images.sh` | 单独备份、恢复会被 v2.2.3 覆盖的 8 个镜像标签：`backup` / `restore` |
| `pg-data.sh` | 方式一：老节点 `export`、新节点 `import` PG 数据目录 |
| `site-secrets.sh` | 方式一：把老节点 `.env` 里与库绑定的 6 个密钥迁入新节点 |
| `om.html` | 现场操作手册，浏览器打开 `file://$V3/om.html`：从恢复的 PG 数据到 PASS 的每一步命令、两个服务为什么抢锁、各种 STOP 怎么处理 |
| `diagnose.sh` | 只读排查：容器状态、platform/ingestion 镜像里装的是不是对应程序（标签与容器是否一致）、第一次和最后一次启动失败的原因（失败的 changeset、拦截信息/锁持有者/SQL 错误、最内层 Caused by）及类型（锁未释放 / checksum 不符 / 退役拦截 / SQL 报错）、各退役 changeset 卡住的行数、外键、视图与明细、Liquibase 锁被哪个容器（含本项目以外的，如 k8s）持有以及它是在迁移、被阻塞还是已残留、连接 dts_platform 的全部客户端（标出不属于本项目的）、数据库连接与等待、证据中的失败行，全部输出到屏幕 |
| `fix-platform-ingestion.sh` | 两种方式共用：退役迁移 `check` / `apply`；分类失败后用 `bindings preview/apply/rollback` 修复明确的大屏数据库占位符，`recover-classification` 只复查收尾（均无宿主机 Python 依赖） |
| `lib/` | 共用锁状态判定、需要关注的行（着色与结尾汇总）、旧建模归档、保留清单采集与比对；必须完整保留 |
| `sql/` | 保留清单、迁移探测、带条件的残留锁释放和中断索引修复；必须完整保留 |
| `tests/` | 离线测试，`bash tests/run-tests.sh` 全部执行 |
| `package.sh` | 在开发目录从干净提交打本目录附件 |

脚本只需 root、Bash 4.4+、GNU 常用命令（含 `timeout`）、Docker 与离线 Compose；数据库操作在 PG 容器内执行，宿主机不需要 Python、psql。全程不联网：脚本不拉取、不构建镜像，所需镜像须事先在本机或 `$IMG` 中，缺少时 apply 在启动前停止。

## 准备

1. 开发目录打包（干净、已提交的 v2.2.3）：
   - 部署包：`builds/dts-build.sh --pack --no-images --output .../dts-stack-v2.2.3-<sha>-arm64-no-images.tar.gz`
   - 本工具：`bash worklog/v2.2.3/upgrade/v3/package.sh /abs/dts-upgrade-v3-<sha>.tar.gz`
   - v2.2.3 镜像：各镜像 `docker save` 为 `*.tar`，同目录生成 `SHA256SUMS`
2. 现场按上一节放好交付物并载入变量后，解压部署包、校验镜像（日期目录里每种包只放一个版本）：

```bash
mkdir $PKG && tar -xzf $B/dts-stack-v2.2.3-*-arm64-no-images.tar.gz -C $PKG
(cd $IMG && sha256sum -c SHA256SUMS)              # apply 时还会再校验
```

## 方式一：新节点拷贝老节点 PG 数据（现场测试）

1. 新节点用正式部署包全新安装 v2.2.3（`init.sh`），确认正常。
2. 新节点停栈：`cd $T && ./stop.sh legacy`。
3. 老节点：同样按“全局变量”一节放入 v3 包（老节点只需这一个包）、改 `DAY` 并载入；确认 Airflow 无运行中任务，停栈后导出，导出完成即可恢复老节点：

```bash
cd $T && ./stop.sh legacy -t 300   # PG 要时间做关机检查点，默认 10 秒会强杀大库
bash $V3/pg-data.sh export --target $T --output $PGX/pg-data.tar
./start.sh legacy
```

4. 把 `$PGX` 下的 `pg-data.tar`、`pg-data.tar.sha256`、`pg-data.tar.manifest` 拷到新节点的同一路径；老节点 `.env` 拷为新节点的 `$E/old-site.env`（权限 600，不要放进部署目录）。
5. 新节点导入（新节点原有 PG 目录移到 `--move-existing-to` 保留，回退用）：

```bash
bash $V3/pg-data.sh import --target $T --input $PGX/pg-data.tar --move-existing-to $E/new-node-pg-data
```

6. 第一次启动前迁入旧站点密钥。不迁入时 platform 报 `Tag mismatch`，自建数据源的密码将无法读回：

```bash
bash $V3/site-secrets.sh plan $E/old-site.env $T/.env $E/secret-plan   # keys.tsv 通常 4 项 CHANGED
bash $V3/site-secrets.sh apply $E/secret-plan dts-stack --yes           # 项目须已停止
```

7. 按下文"退役迁移与验收"执行：先启动其余服务，dts-platform、dts-ingestion 由 apply 启动；不要用 `start.sh`。

回退：新节点停栈，移走导入的 PG 目录，把 `$E/new-node-pg-data` 移回原位后启动。老节点始终未改动。

## 方式二：生产节点原地升级

维护窗口内冻结用户入口和外部写入；`$E` 所在磁盘需容纳全部镜像备份和部署目录副本。backup 在停服务之前按“部署目录 + 镜像 + 命名卷”估算，空间不够就停下；停栈时给 PG 120 秒完成关机（`down -t 120`）。`pg-data.sh` 的 export/import 同样先检查空间。

```bash
bash $V3/inplace-upgrade.sh backup --target $T --backup $E/backup --yes
bash $V3/inplace-upgrade.sh plan   --target $T --backup $E/backup --package $PKG --plan $E/plan
bash $V3/inplace-upgrade.sh apply  --plan $E/plan --images $IMG --yes
```

然后按下文"退役迁移与验收"执行：先启动其余服务，dts-platform、dts-ingestion 由 apply 启动；不要用 `start.sh`。

- backup：先按容器实际镜像 ID 保存原版本和原始标签映射，再停项目（`compose down`，保留卷），冷备整个部署目录并逐文件比对，备份 Kafka/ES 命名卷。服务保持停止。
- plan（只读）须审核：
  - `env-plan.tsv`：补齐 v2.2.3 新增的 `.env` 键；按 `init.sh` 规则轮换服务令牌（06patch 用的是 10 位安装密码，v2.2.3 要求不少于 32 位），出站令牌与对端入站令牌一致；`COMPOSE_PROJECT_NAME` 取现有项目名；`IMAGE_*` 取新版本。只列键名与来源，不含值。
  - `files.tsv`：新增或替换的产品文件；`config/`（MDM 等）、`services/certs/`、`services/*/data` 保持现场版本，不同时新包版本放 `site-diff/` 对照。
  - `archive.tsv`：06patch 生成的旧 dbt DAG，apply 时移入计划目录。
  - `compose.diff`：现场若改过 compose（端口、主机名、挂载），须在替换后的新 compose 上重新应用。
- apply：校验并加载镜像，确认 compose 引用的镜像都在本地且为 arm64；归档旧 DAG；安装产品文件（替换的文件保留现场权限，新文件按 644/755）；写入 `.env`（600）；规整运行时权限并准备 `/dev/shm/dts-dbt-runtime`。不启动服务。
- 原地升级保留原 `.env`，站点密钥天然一致，不需要 `site-secrets.sh`。

回滚（约 3 分钟）：

```bash
bash $V3/inplace-upgrade.sh rollback --backup $E/backup --yes
cd $T && ./start.sh legacy
```

回滚恢复部署目录、容器原始镜像 ID 对应的标签和命名卷；升级后的目录改名保留为 `$T.rollback-时间`。验收前不要 `docker image prune`。部署目录是独立挂载点时脚本拒绝改名，需人工恢复。

## 单独备份、恢复 8 个镜像（可选）

v2.2.3 沿用 06patch 的 8 个标签，加载新镜像后这些标签即指向新版本：dts-admin、dts-admin-webapp、dts-platform、dts-platform-webapp、dts-analytics、dts-ingestion（均为 1.0.0）、dts-airflow-om:2.9.3-om、dts-addax:6.0.8。`inplace-upgrade.sh backup` 已按实际容器 ID 和原始引用映射保存部署引用的全部镜像（含这 8 个）；需要另留一份时：

```bash
bash $V3/images.sh --help
bash $V3/images.sh backup  $E/images-06patch   # 不停服务；目录须不存在或为空
bash $V3/images.sh restore $E/images-06patch   # 先校验 SHA256SUMS，加载后逐个核对标签指回原镜像 ID
```

- backup 输出 `images.tar`、`images.tsv`（标签与镜像 ID）、`SHA256SUMS`；任一镜像不存在即拒绝。`docker save` 不压缩，须预留足够磁盘。
- restore 不启动、不重建容器，运行中的容器仍用原镜像；需 `cd $T && ./start.sh legacy` 重建后才使用恢复的镜像。
- 只恢复镜像不是完整回滚：部署目录、`.env` 与数据库须一并回到旧版本，完整回滚用 `inplace-upgrade.sh rollback`。

## 退役迁移与验收（两种方式共用）

dts-platform 和 dts-ingestion 在 v2.2.3 上第一次启动时要执行大量 Liquibase 迁移；旧数据会让 ingestion 停在 `20260801_03`（旧 dbt 选择器）、platform 停在 `20260801_05/07`（旧建模数据），需要 apply 先处理。两者连同一个库 `dts_platform`，共用一把 Liquibase 锁：同时启动会互相等待，迁移中途被停、删除或重启会把锁留在库里，之后每次启动都先等 5 分钟再失败。所以这两个服务和依赖它们的 dts-platform-webapp 只由 apply 启动，其余服务先起来：

```bash
cd $T && docker-compose -f docker-compose.legacy.yml config --services \
  | grep -vxE 'dts-platform|dts-ingestion|dts-platform-webapp' \
  | xargs docker-compose -f docker-compose.legacy.yml up -d                              # 0. 其余服务，等它们起来
bash $V3/diagnose.sh --target $T                                                          # 1. 只读：现状与原因
bash $V3/fix-platform-ingestion.sh check --target $T --output $E --drop-old-models        # 2. 只读预览（可选）
bash $V3/fix-platform-ingestion.sh apply --target $T --output $E --drop-old-models --yes  # 3. 处理并启动
```

升级通过前，不要用 `start.sh`、不带服务名的 `up -d`、`--force-recreate`、`restart`、`rm -f` 或 `down` 处理这两个服务，也不要在服务运行时替换 PG 数据目录。不要手工改库。

屏幕上以 `  > ` 开头的行是要记录的内容：镜像与容器状态、正在运行的服务、Liquibase 进度与锁、连接 dts_platform 的客户端、备份、各服务启动用时、三个退役 changeset 的结果。这些行同时保存在证据目录的 `summary.txt` 中；屏幕上的全部输出（含 STOP、FAILED）保存在 `console.log` 中。

需要关注的行：终端里红色为必须先处理（STOP、FAILED、启动失败），黄色为要看（WARN、失败原因、未归属的客户端），绿色为通过或已证实可处理；`DTS_COLOR=never` 关闭颜色，`console.log` 中没有颜色代码。每次运行（成功或中途停下）最后都有 `== 需要关注` 一段，把这些行连同 `console.log` 行号再列一遍，并存为 `attention.txt`；没有则显示"无"。`diagnose.sh` 的输出末尾也有同样的一段（不落盘）。出问题时发回 `console.log`、`summary.txt` 和 `attention.txt`。

apply 依次执行：

1. 预检，不做任何改动：
   - platform、ingestion 镜像中装的是对应程序；
   - 这三个服务依赖的其他服务都在运行，否则停下并打印第 0 步的启动命令；它们若还在启动，等到就绪（最多 `--timeout` 秒），不健康就停下；
   - 与它们无关的服务若已不健康，只给 `WARN services`，不阻断；
   - 磁盘空间：备份写在 `$E`，按各库实际大小估算（压缩后通常更小）；与 PG 数据同一分区时再加上 dts_platform 的大小作为迁移余量，另留 1 GB。不够就停下，并列出 `$E` 下最大的目录；
   - 列出连接 dts_platform 的全部客户端，标出不属于本项目的；
   - 若有迁移正在执行（DDL），就停下并列出会话，不中断它；
   - 锁被占着而 platform/ingestion 在运行（常见于重启循环）时，先证实它们没有持锁才继续：持有者的主机名不是正在运行的 platform/ingestion 容器（容器重建后主机名会变），或带这个主机名的容器（同一容器重启后主机名不变）只在轮询锁表。Liquibase 等锁时每 10 秒查一次锁表并 ROLLBACK，持锁的进程不会这样做；脚本观察它的会话最多 `DTS_WAITER_SECONDS`（默认 35）秒。看到它执行别的 SQL 或记录了新 changeset，就按"迁移可能在执行"停下；证实不了也停下，并打印怎样看日志、证实只在等锁后用哪条命令停掉它。
2. 停止项目中除 PG 外的服务，包括重启循环中的 ingestion 和 platform。停完后若仍有客户端连着 dts_platform（dts-pg 在宿主机开放了端口，可能是 k8s、其他主机或 SQL 工具），就把原本在运行的其他服务（含 Airflow）重新起来后停下，platform、ingestion 保持停止。先核实连接来源；只有运行 DTS 且使用同库的客户端才可能竞争这把锁。
3. 备份全部数据库和角色，每 30 秒显示已写出的大小。
4. 在零客户端下，按原锁 ID、持有者、加锁时间条件释放残留锁；直接以第 3 步的全量备份为回退点，不再单独导出 dts_platform；归档事务持有锁表写入锁，归档并清理旧建模数据、旧资产引用和旧 dbt 选择器；恢复 platform `20260815_01` 被中断时留下的索引中间状态（否则它每次重跑都失败）。
5. 比对清理前后的 5 项保留清单。随后重新启动第 2 步停掉的其他服务：只等 platform/ingestion 依赖的服务就绪，其余服务没起来只给 `WARN services`；一次性任务正常结束（exit 0）视为完成。
6. 先启动 ingestion，健康后再启动 platform。这个顺序由脚本保证，不依赖 Compose 中的 `depends_on`。
   - 每次启动前重新检查锁；有锁时要求零客户端并在同一事务核对锁版本，重连、锁版本变化或 SQL 超时就停止，不强制清锁。
   - 等待期间每 30 秒显示执行到的 changeset 和正在执行的 SQL。记录了新 changeset，或有不在等锁、也不是锁表轮询的会话在执行（含长时间的数据 UPDATE、事务中两条语句之间），都算进展；`--timeout` 从最后一次进展算起，总上限为其 12 倍。进度探测偶尔失败（数据库忙、超时）只计数，不中断 apply。
   - 启动失败或进入重启循环时，停掉该容器，显示失败的 changeset 和最内层原因。另一个服务仍连着库时不释放锁（`> liquibase: lock left in place after the failure`），下次 apply 先停服务再释放。
7. 核对三个退役 changeset 已执行。
8. 启动依赖它们的服务，如 platform-webapp。
9. 服务都起来后再比对一次 5 项保留清单；这时用户和后台任务可能已在修改数据，有差异只给 `WARN preservation`，验收时核对 `comparison-startup.log`。Airflow 默认保持停止，先完成大屏和用户验收；PASS 后打印启动它的命令。加 `--resume-airflow` 则在 apply 结束时恢复本次执行前在运行的 Airflow。

每次运行都在 `$E` 下新建 `fix-platform-ingestion-<check|apply>-<时间>-<进程号>` 目录，重跑无需删除。

`--drop-old-models`：现场旧模型全部不要时使用（06patch 导入的 eqp、v4 等 dbt 模型）。在同一事务中，先把全部 `modeling_*`、`semantic_*` 表（模型、版本、实现、运行、导入记录、数仓规划、维度定义）归档到 `dts_v223_retire_<时间>` schema，再清空，并清除授权、归属、外部映射、标签、血缘中指向模型的记录。Liquibase 预置的模板与策略保留；审计和密级事件只清除 v2.2.3 拒绝启动的旧 `MODELING_SQL_MODEL/PLAN` 记录。check 会先列出各表要清的行数。平台启动后，在新平台重新导入新版本 dbt 模型。

若现场注释掉了 dts-platform 对 dts-ingestion 的依赖，apply 仍按顺序启动。升级通过后撤销这处手工改动（去掉 `dts-ingestion:` 与 `condition: service_healthy` 两行前的 `#`），使 `docker-compose.legacy.yml` 与交付包一致；之后两者已无待执行的迁移，同时启动只会短暂等锁。

启动失败、启动很慢或 apply 失败时，用 `bash $V3/diagnose.sh --target $T --evidence <apply 的证据目录>` 在屏幕上看原因：

- 第 1 段：容器状态，以及 dts-platform 是否仍等待 dts-ingestion。
- 第 2 段：镜像中装的程序是否正确。
- 第 3 段：启动失败的原因。日志中的 `Unable to start web server` 只是外层包装，真正原因是其下列出的 changeset、拦截信息和 Caused by。时间早于“最近启动”的是以前的记录。
- 第 4 段：标 `<== 会 HALT` 的项，即卡住启动的数据、外键或视图。
- 第 5 段：Liquibase 锁、SQL 和客户端。带持有者主机名的容器在运行时，会观察它的会话最多 35 秒（与 apply 相同的判断）。
  - ACTIVE：有迁移在执行，或带持有者主机名的容器在执行 SQL、记录新 changeset。等它结束，不要停它；被阻塞时核实阻塞会话属于谁。
  - WAITING（已证实）：该容器只在轮询锁表，锁是它上一次运行留下的，apply 会处理；容器不属于本项目时（如 k8s），先由其负责人停掉它。
  - STALE，或"持有者不是本机正在运行的容器"：残留锁，apply 停掉本项目、确认零连接后按条件释放。
  - UNKNOWN：探测失败、结果不完整，或证实不了。按该行提示看容器日志；对阻塞会话或未知客户端先核实业务归属，由现场负责人安排断开，不直接杀进程。

锁状态与现场共存说明：

- `diagnose.sh` 为只读证据采集，输出无异常不代表已完成升级验收；SQL 失败、超时、缺少完成标记或归属 UNKNOWN 均返回非零。
- 探测默认 SQL 10 秒、等待数据库锁 3 秒、Docker CLI 15 秒；超时取消本次 SQL。需要调整时，在调用前设置 `DTS_PROBE_TIMEOUT_SECONDS=30`（范围 1..60）。diagnose 第 4 段的统计单独给 120 秒。这不等于完整升级超时；全库备份耗时与库大小有关，归档 SQL 上限为 30 分钟。
- 观察等锁轮询的时长由 `DTS_WAITER_SECONDS` 控制（默认 35，范围 4..120）；Liquibase 每 10 秒轮询一次，至少要看到 3 次。
- Docker IP/主机名只提供定位线索。K8s 使用 containerd、NAT、hostNetwork 时，地址可能无法直接映射；不能把未知客户端认定为 TDH，也不能仅凭旧 IP 或连接空闲判定为残留。
- 脚本不执行 kubectl、不停止 K8s/TDH、不终止未知会话；现场先维持外部停写。重连或新锁出现时退出，保留证据；不要删除锁行、改 changelog 历史或反复 `--force-recreate` 绕过。
- 需要完整替换同一提交的 v3 工具包，不能只复制入口脚本；`lib/migration-state.sh`、`lib/console.sh` 与 `sql/release-stale-lock.sql` 为必要依赖。

check 与 apply 的两项提醒（不阻断）：

- 单张大屏的来源配置失败：`apply` 和分步 `09-dependents.sh` 遇到“数据源缺少密级身份”（例如数据库仍是 `{{DATABASE_ID}}`）时，按张记录、继续处理。`screen-classification.tsv` 保留真实状态（仍是 `MISSING`），`screen-classification-failures.tsv` 单独列出待修复大屏的编号、密级、状态、原因和名称；终端汇总“可用数量 / 总数量、待修复数量”。当其余检查通过时，升级流程可完成并写 `COMPLETE`，但这些大屏仍不可访问，不能据此认定全部大屏验收通过。修复来源绑定后可单独重跑分步 09，成功后待修复清单自动清空。
- `STOP classification`（服务启动后）：对未处理完的记录、平台暂不可达等情况，apply（分步为 09）仍等待 `--classification-wait` 秒（默认 600，0 表示只检查一次）。通用接口错误、数据库不可读、快照 `STALE` / `BLOCKED`、迁移暂停或失败、旧密级降低均继续阻断，不写 `COMPLETE`。仅明确的单张来源配置失败可以按上一项继续；不把网络/服务错误视为配置失败。`diagnose.sh` 和 `recover-classification.sh` 仍采用严格检查，所有大屏的快照 ID、版本、密级及上游有效性均须符合要求。**不要手改数据库或绕过密级访问控制**。
- `WARN classification`：旧大屏按 06patch 原密级生成了有效快照，或平台迁移留下无可信旧密级的 `BLOCKED_*` 对象。前者仍按现有用户权限访问；上游定级后后台轮转重算、只升不降。后者不阻断其他对象迁移，后续在平台处理。快照检查通过后仍须做浏览器验收，不能代替数据源连通、查询和页面显示验证。
- `WARN screen-clearance`：v2.2.3 要求创建人或授权用户的人员密级覆盖大屏密级（06patch 对创建人不检查）。这一项升级前只比较人员密级与大屏密级，`OK` 不代表大屏可见，可见与否以服务启动后的 `STOP/WARN classification` 为准。按 `screen-clearance.tsv` 处理 BLOCKED / LEVEL_MISSING：提高人员密级或降低大屏密级；人员密级改动后用户必须**重新登录**才生效。REVIEW 为角色/部门授权，需人工核对。
- `WARN secrets`：platform 有数据源密钥解密失败，说明站点密钥未迁入（方式一）。

验收：

1. 除默认保持停止的 Airflow 外，容器全部运行，带健康检查的为 healthy；`dts-openmetadata-ingestion` 等一次性任务为 Exited (0)。
2. 完成大屏、用户验收并确认旧 DAG 不会误调度后，执行 apply 在 PASS 后打印的 `cd $T && docker-compose … start <airflow 服务>` 命令，只启动 `airflow.tsv` 中标为 held 的服务。Airflow 运行库导入：`docker exec --user 50000:0 dts-airflow-scheduler python -B -c 'import dts_runtime.dbt_task_factory'`（webserver、triggerer 同样）。
3. 浏览器（Chrome 95，`Ctrl+F5`）：原账号登录、大屏列表、预览与数据查询。导入后未绑定数据源的大屏，密级迁移记为 FAILED（"未绑定有效数据库"），由有足够密级的创建人在编辑器绑定数据源，后台每 60 秒重试。

## PJM 数据重建：对账、退役旧 ODS 与重建核对（sprint107 F2/T14–T16）

导入 v2.2.3 的 PJM 模型包后，构建会因 06patch 留下的旧 ODS 表结构不同而报 `MODEL_SCHEMA_STRUCTURE_MISMATCH`。在处理旧 ODS 之前，先确认新包能按原样算出现场现有的 PJM 数据（只读，服务运行中也可执行）：

```bash
bash $V3/lib/pjm-legacy.sh check dts-stack_dts-pg_1 $E/pjm-check-$(date +%Y%m%d-%H%M%S)   # 数仓库默认 biadmin
```

- 对现场已有的每个 PJM 模型，用新包 SQL 从现有 ODS 链式重算（上游模型作为 CTE，只读 ODS 表），`current_date` 固定为该链路上每张 dwd 表 `etl_time` 的日期，再与现场表逐行比较（只排除 `etl_time`）：`SAME`、`DIFF`（列出不同的列）、`ERROR`（无法重算，原文在 `private/models/<模型>.stderr`）、`MISSING`（现场没有）。结果在 `pjm-model-reconcile.tsv`。
- `pjm-inventory.tsv` 冻结现场 PJM 对象的行数、列与行指纹；`pjm-missing-models.txt` 列出新包有、现场没有的模型，汇总行给出它的 `missing_sha256`，退役旧 ODS 时须以此确认。
- `pjm-id-references.tsv`：在 dts_analytics、dts_platform 的内容表和数仓中 PJM 以外的表里查找 `project_node:<数字>` 等明细行 ID；重建会给这些 ID 重新编号，发现即 STOP。
- 汇总行 `pjm-model-check: PASS|STOP …`；退出码 0 PASS、1 STOP、2 无法运行。STOP 时不要动旧 ODS，发回证据目录。

check 通过后，在同一个证据目录里预览并退役旧 ODS（改库，须经用户确认）：

```bash
P=$E/pjm-check-<check 时的时间>                                    # check 写的证据目录
bash $V3/lib/pjm-legacy.sh preview dts-stack_dts-pg_1 $P              # 只读：10 张 ODS 逐张 RETIRE / KEEP / ABSENT / STOP
cd $T && docker-compose -f docker-compose.legacy.yml stop dts-airflow-scheduler dts-airflow-triggerer   # 写入冻结
bash $V3/lib/pjm-legacy.sh retire dts-stack_dts-pg_1 $P --confirm-missing=<check 打印的 missing_sha256> --yes
bash $V3/lib/pjm-legacy.sh status dts-stack_dts-pg_1 $P               # 只读：每张表的状态与下一步
```

- retire 前置条件：Airflow scheduler/triggerer 已停；`dts_platform` 中没有未结束的接入执行、没有进行中的模型构建派发；check 之后 PJM 对象没有任何变化。任一不满足即 STOP，不改库。
- retire 用一个会话对全部 PJM 表持 `EXCLUSIVE` 锁（5 秒拿不到即放弃），在锁内复核清单、留行指纹、`pg_dump` 备份（`private/pjm-legacy.dump`），把备份恢复到临时库重算指纹、与锁内指纹一致后，才删除 RETIRE 的 ODS 及其上的 06patch stg 视图并提交；dwd/dws/ads、EQP、财务不动。日志 `pjm-legacy-journal.tsv`，回执 `pjm-legacy-retired.json`。
- 提交后回执没写上（连接中断）：`status` 显示 `RETIRED_NO_RECEIPT`，再执行同一条 retire 只补写回执。
- 回退分级：`restore --marts [--tables=…] --yes` 把备份的大屏表放回（任何时候，如误用空 ODS 构建后）；`restore --ods [--tables=…] --yes` 只放回名称仍空着的旧 ODS 及其视图，已由新包重建的表不回退；`restore --to-scratch --yes` 把备份恢复到独立库 `pjm_legacy_restore` 供查看，`--drop-scratch --yes` 删除。恢复后按退役时的指纹核对。

退役之后在平台上**只构建 10 个 ODS 模型**（不带下游），每份原始 Excel **只导入一次**，然后（均只读）：

```bash
bash $V3/lib/pjm-legacy.sh verify-import dts-stack_dts-pg_1 $P   # PASS 后再在平台上构建 dwd/dws/ads
bash $V3/lib/pjm-legacy.sh verify-build  dts-stack_dts-pg_1 $P   # PASS 后做 8 张大屏的页面验收
```

- verify-import：每张 ODS 的业务行（多重集）与退役时一致（`SAME`；原来为空、现在有数据为 `NEW_CONTENT`），文件哈希相同，每个（sheet, 行号）对应的业务行相同；旧 → 新 id 映射写入 `pjm-id-map/`。`DUPLICATED`（导了不止一次：用接入回滚第一级清空该任务目标表后再导一次）、`NOT_IMPORTED`、`NOT_BUILT`、`FILE_CHANGED`、`DIFF` 均 STOP。
- verify-build：每个 PJM 模型从新 ODS 重算两次——`current_date` 取旧表构建日期时业务列须与旧表一致（`business_as_before`），取新表构建日期时全部列须与新表一致（`build`，同时证明 `source_row_id`、`source_imported_at` 与由行 id 派生的 ID 来自新 ODS）。原有表丢失（`LOST`）、被构建成空表（`EMPTY_AFTER_BUILD`，可 `restore --marts --tables=…`）或不一致（`DIFF_*`）均 STOP；现场原来没有的模型报 `NEW_MODEL`。

检查用的 `sql/pjm-model-reconcile.sql` 由 `tools/gen-pjm-reconcile.py <PJM 模型 ZIP>` 在开发目录生成（需要 Python 3，现场不需要），首行记录 ZIP 的 SHA256；模型包更新后须重新生成并提交，离线测试会核对两者一致。

## 常见问题

| 现象 | 处理 |
| --- | --- |
| dts-admin 反复重启，`Pairwise service credentials must be at least 32 characters` | 服务令牌未轮换；原地升级用本目录的 plan/apply 重做（plan 会轮换），不要手改 `.env` |
| platform 日志 `Failed to decrypt secrets ... Tag mismatch` | 方式一未迁入站点密钥；先 `site-secrets.sh`，内置 biadmin 会自行重新加密，自建数据源需要旧密钥 |
| 大屏管理页一个大屏都看不到（创建者也看不到） | 大屏没有密级快照：看 `screen-classification.tsv` 或 `diagnose.sh` 第 7 段；原因是上游数仓表未定级时，当前版本无法补算。升级到含 F2/T09 修复的版本，不要手改数据库 |
| 大屏列表看不到、打开 403 | 先确认大屏有快照（上一行）；有快照时见 `screen-clearance.tsv`，调整密级后重新登录 |
| 预览全黑但不报错 | 该大屏本身没有组件，核对大屏编号 |
| `WARN space`，随后 `STOP: not enough free disk space; nothing was changed` | 备份与迁移的空间不够，未做任何改动。清理以前失败运行的证据目录（保留最早一份改库之前的全量备份），或 `--output` 指到另一块盘 |
| `WARN dependencies: not ready: …`，随后 `STOP: a service dts-platform/dts-ingestion need is not ready` | 依赖的服务不健康或未就绪，未做任何改动。查 `docker logs` 修好后重跑 |
| `WARN services: …` | 与 platform/ingestion 无关的服务不健康，apply 照常进行；升级后单独处理 |
| `WARN dependencies: not running: …`，随后 `STOP: start the services listed above first` | 第 0 步没做或服务还没起来，apply 未做任何改动。执行它打印的 `up -d` 命令，等服务起来后重跑 |
| `WARN clients`，或 `STOP: with the project stopped, these clients are still connected` | 本项目以外有程序连着 dts_platform。核实地址与业务归属，经现场负责人停止或隔离对应连接后重跑；脚本不改 K8s/TDH，数据库未改动，原来在运行的服务（含 Airflow）已重新起来 |
| `STOP: the Liquibase lock is held and it cannot be shown that the running platform/ingestion only wait for it` | 带持有者主机名的容器在运行，35 秒内没看到它轮询锁表，未做任何改动。`diagnose.sh` 第 5 段有执行中的会话就等；该容器日志最后是 `Waiting for changelog lock` 或 `Could not acquire change log lock`，就是在等锁：执行 STOP 下面打印的 `stop dts-platform dts-ingestion` 命令后重跑 |
| `STOP: a platform/ingestion Liquibase migration may be running` | 带持有者主机名的容器在执行 SQL 或记录了新 changeset。不要停它，等结束或失败后重跑 |
| `STOP: outside or unmapped clients reconnected` | 启动 ingestion/platform 前，有本项目以外的程序（含 PG 容器里开着的 psql）连上了 dts_platform。断开后重跑 |
| `STOP: lock changed, a client reconnected, or release timed out` | 释放锁的瞬间锁记录变了、有程序连上或超时，没有强行清锁。`diagnose.sh` 看是谁，处理后重跑 |
| `WARN preservation: with the services running …` | 服务启动后大屏、用户或身份数据与备份前不一致，多为已有人登录修改或后台任务更新；升级本身已通过，验收时核对 `comparison-startup.log` |
| `STOP: a platform/ingestion Liquibase migration is running` | apply 之前这两个服务已被启动，正在迁移。不要停止、删除或重启容器，等它结束或失败（`diagnose.sh` 第 5 段看进度）后重跑；以后按第 0 步启动 |
| platform/ingestion 启动很慢，日志 `Unable to start web server`、`Could not acquire change log lock ... Currently locked by` | 之前的迁移被中断（容器被停、重启或被杀）留下了 Liquibase 锁，每次启动等 5 分钟后失败。看 `diagnose.sh` 第 5 段：STALE、WAITING（已证实）由 apply 停服务、零连接下按条件释放；ACTIVE 等待，UNKNOWN 按提示看日志，不反复重建 |
| 第 4 步先出现 `read unix @->/var/run/docker.sock: read: connection reset by peer`，随后 `FAILED: exit=1` 和 `FAILED stage=legacy-prepare` | 旧版工具包的误报：第 4 步把 dts_platform 的备份送回 PG 容器检查目录（`pg_restore --list`），它读完目录就退出，备份较大时 Docker 18.09 的 exec 连接被重置。备份本身完整，归档尚未开始，数据库未改动。换用新包（第 4 步不再单独备份），按 om.html 第 3 步把其余服务起来后重跑 |
| `dts-openmetadata-ingestion` 退出码 2、`Permission denied` | 部署文件权限被收紧；本目录的 apply 已保持现场权限，正式包已统一为 644/755 |

## 测试与打包

```bash
bash tests/run-tests.sh                           # 开发目录内：全部离线模拟用例；另含纯 Bash 锁状态判定用例
cd $V3 && DTS_PKG=$PKG bash tests/run-tests.sh    # 现场工具包：原地升级用例取部署包的 bin/lib；不设 DTS_PKG 则该组显示 SKIP
bash package.sh /abs/dts-upgrade-v3-<sha>.tar.gz  # 只能在开发目录执行（需要 git）
```

可选真实 SQL 验证仅在开发机显式执行（不属于上面的离线模拟入口）：

```bash
bash tests/integration-migration-locks.sh --run-isolated [旧库独立备份.dump]
```

PJM 对账、退役、恢复与重建核对在真实 PG 上的验证（从一个装有 v4 PJM 表的 PG 只读导出到一次性 PG，例如 84.99 的升级副本；源库不写入，retire/restore 只在一次性 PG 上以 `--rehearsal` 执行）：

```bash
DTS_RUN_PG_TEST=1 DTS_PJM_SOURCE_PG=dts-stack_dts-pg_1 bash tests/integration-pjm-legacy.sh
```

上面的锁测试入口按本机已加载的 `postgres:17.6` Image ID 创建一个无网络、无端口、无宿主挂载的 tmpfs PG，沿用 legacy PG 所需的 seccomp 选项，结束后只删除本次返回的测试容器 ID。验证条件清锁、重连拒绝、SQL 超时、中断索引修复，以及等锁轮询的判断（像 Liquibase 一样轮询的会话被证实为等锁，执行其他 SQL 的会话不会）；提供独立旧库 dump 时，还验证锁未释放不能清理、旧模型已归档且模拟物理数据不受影响。此单库测试不包含位于其他业务库的大屏和用户，仍须完整升级演练验收。不会连接正式库，不会构建/拉取镜像，也不替代容器升级和页面验收。

测试条件：root；不需要网络、真实 Docker；Python 3 只在开发目录用于核对生成的 PJM 对账 SQL（工具包内自动跳过）；用伪 Docker/Compose 在 `mktemp` 临时目录（默认 `/tmp`）运行，不碰部署目录和真实容器。测试为离线控制流程验证（真实文件、tar、sha256），不代替真实环境演练。`../simulation/fieldsim-selectors.sql` 只用于演练时制造旧 dbt 选择器数据，**生产不要执行**。用 v2 工具采集的保留清单与本目录采集的清单 SQL 路径不同，不能混用比对。

## 附：运行 Portainer（可选）

一条命令（`\` 必须是行尾最后一个字符，行间不能有空行）：

```bash
docker run -d -p 8000:8000 -p 9443:9443 --name portainer --restart=always \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v portainer_data:/data portainer/portainer-ce:lts
```

分步骤：

1. 准备镜像。能联网时 `docker pull portainer/portainer-ce:lts`；离线时在能联网的 arm64 机器上拉取后导出，拷到服务器再加载，并确认架构：

```bash
docker save -o portainer-ce-lts.tar portainer/portainer-ce:lts      # 联网机器
docker load -i portainer-ce-lts.tar                                 # 服务器
docker image inspect portainer/portainer-ce:lts --format '{{.Architecture}}'   # 应为 arm64
```

2. 确认端口空闲：`ss -ltn | grep -E ':(8000|9443)\s'` 无输出。被占用时改 `-p` 左侧的宿主机端口。
3. 创建数据卷：`docker volume create portainer_data`（不建也会在启动时自动创建）。
4. 启动容器：

```bash
docker run -d --name portainer --restart=always \
  -p 8000:8000 -p 9443:9443 \
  -v /var/run/docker.sock:/var/run/docker.sock \
  -v portainer_data:/data \
  portainer/portainer-ce:lts
```

5. 检查：`docker ps --filter name=portainer` 为 Up，`docker logs --tail 20 portainer` 无报错。
6. 浏览器打开 `https://<服务器IP>:9443`，信任自签名证书后创建管理员账号，再选择本地（local）环境。首次启动后须在 5 分钟内创建管理员，超时则 `docker restart portainer` 后重来。

说明：

- `8000` 端口只供 Edge Agent 使用，不用 Edge 可去掉 `-p 8000:8000`；安全组和防火墙只对运维网段开放 `9443`。
- 挂载 `docker.sock` 等同于给 Portainer 主机 root 权限，管理员密码要妥善保管。
- Portainer 不属于 `dts-stack` 项目，`stop.sh`、`inplace-upgrade.sh` 停栈和备份都不包含它。只用它查看状态和日志；dts-stack 容器仍用 `start.sh` / `stop.sh` 管理，不要在 Portainer 里重建容器、改配置或进容器改文件。
- 停用：`docker rm -f portainer`；确认不再需要其数据后再 `docker volume rm portainer_data`。
- 未在 Docker 18.09 上验证过。

### 密级迁移队列、SQL 来源校验或导入数据库占位符导致失败

已完成数据库升级、仅密级检查失败时，使用正式修复包和
[密级检查失败后的修复与收尾](classification-recovery.md) 中的流程：
`fix-platform-ingestion.sh bindings preview/apply/rollback` 提供明确数据库映射的受控修复；
`recover-classification.sh` 只复查和收尾，不重跑数据准备、旧模型清理或 init。
所有生产修改和发布仍须按现场确认执行，保留原失败证据；不要手写 `COMPLETE`。

### 大屏数据库绑定与分类失败后的恢复（不重跑退役清理）

沿用已载入的 `$V3`、`$T`、`$E`。完整步骤见 [classification-recovery.md](classification-recovery.md)。
下列为修复前现场的预览和应用；数据库 ID 必须由业务确认，不能自动猜测。

```bash
bash "$V3/fix-platform-ingestion.sh" bindings preview --target "$T" \
  --screen 32 --screen 40 --screen 47 --database-id 1 --output "$E/binding-preview"
bash "$V3/fix-platform-ingestion.sh" bindings apply --target "$T" \
  --from-evidence "$E/binding-preview" --output "$E/binding-apply" --yes
bash "$V3/fix-platform-ingestion.sh" recover-classification --target "$T" \
  --from-evidence "$E/<原失败apply完整目录>" --output "$E/recovery-check" --classification-wait 600
```

`--output` 必须为新目录。预览确认后冻结大屏编辑，再执行 apply；仅替换数据库键值的精确占位符。
需要重新发布的历史版本走平台发布流程。PG JSON 处理不依赖宿主机 Python/jq/psql，也不启动临时应用或联网补装。
`SOURCE_COMMIT` 标记工具提交；`CLASSIFICATION_IMAGE_COMMIT` 标记配套正式 platform/analytics 镜像的提交。
更新工具不重建其他容器、不改镜像标签；复查仍逐项核对实际镜像 ID、架构和修复提交。
