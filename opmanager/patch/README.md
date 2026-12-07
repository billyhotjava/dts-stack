# DTS 补丁包

补丁在现场通过 `upgrade.sh` 独立执行。每个子目录存放一种升级内容。
补丁自带全部脚本，不依赖现场已有的 dts-upgrade-lite 或其它升级工具。

## 包结构

```
dts-patch-<名称>/
├── upgrade.sh      唯一入口：plan | apply | check | rollback
├── README.txt      本包内容与现场步骤
├── patch.conf      补丁名（备份、check、rollback 按它对应）；FROM/TO 是 dts-stack/ 运行文件的起止版本，不代表镜像
├── base.sha256     起点版本中被覆盖或删除文件的校验值（plan 用来发现现场手工改过的文件）
├── images/         现场投放要升级的 *.tar，按归档内的镜像名和标签加载
├── dts-stack/      两个版本之间改动过的运行文件，路径对应部署目录
├── remove.list     要删除的旧文件（先备份）
├── env.add         .env 需要新增的键（只加不改）
├── steps/          本次专用处理 NN-说明.sh，参数 plan|apply|check|rollback；首行 `# services: a b` 声明要重建的服务
└── tools/          手工排障脚本，不自动执行
```

没有的目录就不执行对应动作。`dts-stack/` 默认只放运行文件（规则见 `bin/lib/dts-runtime-files.sh`）；
compose 文件要随包更新时用 `--include docker-compose.legacy.yml` 显式放入，现场会先用自己的 `.env`
校验新文件能否解析，并重建配置有变化的服务。`.env`、`imgversion.conf` 不会进入 `dts-stack/`。

`steps/` 下有可直接复用的步骤，例如 `steps/10-admin-ingestion-token.sh`：为现场生成管理端到接入服务的凭据。
`steps/20-mdm-database.sh`：首次引入 `dts-mdm` 时用新 compose 重建 `dts-pg` 并执行其 `99-ensure-users-runtime.sh` 建立 `dts_mdm` 库和用户；同包需 `--include docker-compose.legacy.yml`，`env.add` 带 `PG_DB_MDM`、`PG_USER_MDM`、`IMAGE_DTS_MDM` 和为该现场单独生成的 `PG_PWD_MDM`（compose 中为必填，`plan`/`apply` 在执行 steps 之前就校验 compose；包文件 `chmod 600`，不跨现场复用）。

## 出包

```bash
opmanager/patch/make-patch.sh --from <现场版本> --name 20261123 \
  --image-tar <镜像.tar> [--image-tar ...] [--include <路径>] [--env-add env.add] [--step 10-xxx.sh] \
  [--tool xxx.sh] [--remove <路径>]
```

输出在 `builds/patch-dist/`。现场版本取部署目录 `.dts-patch-history` 最后一条 apply 的 `to=`；
没有记录时用上次交付包 `release-manifest.json` 的 `sourceCommit`。

`images/` 里的 tar 可以随时替换，不用改 `patch.conf`。plan 按 tar 显示每个镜像的提交号和编译时间
（镜像标签 `org.opencontainers.image.revision`、`com.yuzhi.dts.build.timestamp`）；apply 把实际装入的镜像写进
`.dts-patch-history` 该行末尾的 `images=标签@提交号/编译时间,...`，备份目录的 `images.installed` 另记 tar 文件名。

从旧项目档案专用入口升级到通用主数据时，出包会自动包含 `30-mdm-legacy-rollback.sh`。它在旧库仍有相关设置时备份空项目登记和受影响的审计开关。`rollback` 只恢复该次升级移除或停用的设置。若升级后已用原编码登记新对象，回退会停止并保留数据。

## 现场

```bash
bash upgrade.sh plan       # 只看，不改动现场
bash upgrade.sh apply      # 备份到 /data/dtsbackup/stack/<日期>/patch-<名称>-<时间>/ 后执行
bash upgrade.sh check      # 最后一行给出通过或不通过
bash upgrade.sh rollback   # 恢复到最近一次 apply 之前（--from <备份目录> 指定某一次）
```

先按现场流程执行 `./stop.sh`、手工备份 PostgreSQL 数据，再执行补丁。
- 常驻服务停止或已由 `./stop.sh` 移除容器时，apply 在同步文件后执行 `compose up -d`，按依赖启动全栈并等待服务就绪。
- 常驻服务都在运行时，apply 只重建或重启受影响的服务。
- 一次性初始化容器以退出码 0 结束时，通过就绪检查。
- 等待就绪默认整栈启动 1800 秒、只处理受影响服务 600 秒（`DTS_PATCH_READY_TIMEOUT` 可改）。
  超时不算补丁失败：补丁内容已全部更新并写入 `.dts-patch-history`，脚本提示先看日志、服务起来后执行 check，
  确认是补丁导致起不来再 rollback。

把实际要升级的 Docker 镜像 tar 放入 `images/`。文件名可以自定，脚本读取 tar 内的镜像名和标签。
同一镜像仓库只放一个目标标签。
plan 和 apply 会完整读取每个镜像 tar，按镜像配置里各层的校验值核对，拷贝损坏的 tar 在任何改动之前就会被发现。

apply 在加载镜像前，将本机存在的同仓库旧镜像导出至本次备份目录
`/data/dtsbackup/stack/<当天日期>/patch-<补丁名>-<时间>/images/`。
清单包括现场配置引用的旧标签，以及本次加载会覆盖的本机标签。
被同名覆盖的旧镜像另打 `<镜像>:rollback-<时间>` 标签。
apply 前检查剩余空间：导出旧镜像（备份目录）和加载新镜像（Docker 目录）各自所需大小，
两者在同一块盘上时合计，另留 1 GB。导出中途失败时，删除本次导出到一半的文件。
回滚时本机缺少的旧镜像从这里加载。回滚要用补丁目录里的脚本，回滚窗口结束前保留补丁目录和备份目录。

测试：`tests/test_dts_patch_upgrade.sh`。
