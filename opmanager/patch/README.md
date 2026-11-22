# DTS 补丁包

补丁不走 opmanager，也不停整个系统：每个子目录对应一种动作，现场用 `upgrade.sh` 执行。
补丁自带全部脚本，不依赖现场已有的 dts-upgrade-lite 或其它升级工具。

## 包结构

```
dts-patch-<名称>/
├── upgrade.sh      唯一入口：plan | apply | check | rollback
├── README.txt      本包内容与现场步骤
├── patch.conf      补丁名、起点版本、目标版本
├── SHA256SUMS      包内所有文件的校验值
├── base.sha256     起点版本中被覆盖或删除文件的校验值（plan 用来发现现场手工改过的文件）
├── images/         *.tar：加载；同步 .env / imgversion.conf 中同名镜像的版本；重建用到它们的服务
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

## 出包

```bash
opmanager/patch/make-patch.sh --from <现场版本> --name 20261123 \
  --image-tar <镜像.tar> [--image-tar ...] [--include <路径>] [--env-add env.add] [--step 10-xxx.sh] \
  [--tool xxx.sh] [--remove <路径>]
```

输出在 `builds/patch-dist/`。现场版本取部署目录 `.dts-patch-history` 最后一条 apply 的 `to=`；
没有记录时用上次交付包 `release-manifest.json` 的 `sourceCommit`。

## 现场

```bash
bash upgrade.sh plan       # 只看，不改动现场
bash upgrade.sh apply      # 备份到 /data/dtsbackup/stack/<日期>/patch-<名称>-<时间>/ 后执行
bash upgrade.sh check      # 最后一行给出通过或不通过
bash upgrade.sh rollback   # 恢复到最近一次 apply 之前（--from <备份目录> 指定某一次）
```

旧镜像只打 `<镜像>:rollback-<时间>` 标签留在本机，回滚前不要执行 `docker image prune`。

测试：`tests/test_dts_patch_upgrade.sh`。
