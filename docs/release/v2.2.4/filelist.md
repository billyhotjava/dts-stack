# DTS 平台升级命令

在现场服务器进入 `dts-upgrade-lite.sh` 所在目录，先查看升级计划。

```bash
bash ./dts-upgrade-lite.sh plan --target /data/dts-stack
```

确认计划无误、镜像已备齐后，在停机窗口执行升级。

```bash
bash ./dts-upgrade-lite.sh apply --target /data/dts-stack --yes
```

如需回滚，将下方路径替换为本次升级输出的完整备份目录。

```bash
bash ./dts-upgrade-lite.sh rollback --target /data/dts-stack --backup-dir /data/dtsbackup/stack/YYYYMMDD/YYYYMMDD-HHMMSS
```
