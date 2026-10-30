# 现场操作：06patch → v2.2.3

同一台服务器原地升级，只使用 `upgrade-all.sh`。默认部署目录 `/data/dts-stack`，
默认交付目录为脚本所在目录的上一级。所有命令都在解压后的 `dts-upgrade-v3` 目录执行。

## 一、准备好交付目录

```text
交付目录/
├── dts-upgrade-v3/           完整工具包，含 SOURCE_COMMIT、SHA256SUMS
├── pkg/
│   ├── dts-stack/            正式 v2.2.3 no-images 部署包内容
│   └── extra/                release-manifest.json、files-checksums.txt 等
├── images/                   正式镜像 *.tar、SHA256SUMS
└── evidence/                 升级时自动创建，保存备份和运行记录
```

使用 root、Bash 4.4+、Docker、离线 Compose 和 GNU 常用命令。
宿主机不需要 Python3、jq、psql、Git；数据库工具使用 PG 容器内现成的版本。
不需要编辑日期，不需要 source 变量文件。

工具版本记录在 `dts-upgrade-v3/SOURCE_COMMIT`；应用版本取 `pkg/extra/release-manifest.json`
的 `sourceCommit`。工具包可单独更新，应用镜像与应用部署包必须来自同一提交，使用完整正式交付物。

## 二、先检查，再升级

先执行只读检查：

```bash
bash upgrade-all.sh check
```

只有检查通过，才能安排升级。脚本会核对工具和交付物校验和、镜像标签及 ID、源码版本、
架构、现有 Compose 项目、数据挂载和备份空间。交付物不齐时先补齐，不执行下一条命令。
若提示 Compose 不同，先核对现场主机名、端口和挂载配置。

在维护窗口冻结用户操作和外部写入，确认旧建模流程已停用后执行：

```bash
bash upgrade-all.sh apply --accept-compose --yes
```

`--yes` 确认停机、外部停写和旧建模流程停用；`--accept-compose` 确认正式产品 Compose 替换。
不加 `--accept-compose` 时，遇到 Compose 差异会在备份和生成计划后停止，核对计划后再续跑。

脚本自动完成：**检查 → 镜像回退点与冷备 → 安装 → 数据库迁移 → 技术检查**。
它复用现有 `inplace-upgrade.sh` 和 `steps/`，不需要现场逐个执行这些脚本。
默认不清空全部旧模型；`--drop-old-models` 只用于明确要求全部归档清空并重新导入的现场。

## 三、中断后继续

先看状态和失败阶段：

```bash
bash upgrade-all.sh status
```

处理原因后续跑，保留第一次备份，跳过已完成阶段：

```bash
bash upgrade-all.sh resume --accept-compose --yes
```

默认读取 `evidence/LATEST_RUN`，不用手抄运行目录。没有记录时会明确提示；
记录属于其他部署或交付目录时会停止，不自动选用。不要重新执行 `apply`，也不要修改原交付物。
安装产品文件中断、备份损坏或输入校验不一致时，脚本会停止，先按日志检查或回滚。

需要回滚时，先用 `status` 核对记录，再执行：

```bash
bash upgrade-all.sh rollback --yes
```

回滚会恢复升级前的整套冷备，包含 PostgreSQL 数据、部署文件和项目命名卷，冷备后的新写入不会保留。
先确认停写及数据取舍；恢复后服务保持停止，核对后按旧版本方式启动。
回滚记录标为 `ROLLED BACK`，不能再对该记录执行 `resume`。

## 四、看到完成后做什么

`TECHNICAL COMPLETE` 表示自动升级和技术检查完成，还需验收：原账号登录、大屏列表与预览、
数据查询、资源及用户权限。大屏来源配置例外会列在 `screen-classification-failures.tsv`，
这些大屏仍受访问限制，需要修复后单独复查，不能当作页面验收通过。

Airflow 默认保持停止。验收后只恢复脚本打印的、升级前正在运行的 Airflow 服务，
不要提前无差别启动整栈调度。

运行材料在 `evidence/upgrade-all-时间-进程号/`：`console.log`、`FAILED`、`backup/`、`plan/`，
以及 `migration.path` 指向的迁移记录。保留这些材料和首次备份。

## 特殊现场才需要的参数

| 情况 | 参数示例 |
| --- | --- |
| 部署目录不是默认位置 | 每条命令加 `--target /实际部署目录` |
| 交付物不在脚本上一级 | 加 `--bundle /实际交付目录` |
| 备份记录需要放到其他磁盘 | 加 `--output /实际证据目录`；后续查询和续跑使用同一参数 |
| 指定历史运行（保持原工具及交付物不变） | 加 `--run /原运行目录` |
| 只有工具包，先检查现有主机 | `bash upgrade-all.sh check --host-only`，不代表交付物已齐全 |
| 调整等待时间 | `--timeout 600 --classification-wait 600` |

旧工具没有 `LATEST_RUN` 时，使用原工具加 `--run` 指定原记录，不能换包后直接续跑。
手工迁移和排障见 [高级参考](MANUAL.md)。开发侧可运行 `bash tests/run-tests.sh` 做离线模拟回归；
模拟通过不代替真实整栈升级、数据库恢复或浏览器验收。
