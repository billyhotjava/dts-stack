# 现场：06patch 原地升级到 v2.2.3

适用于在现有服务器上升级，部署目录默认为 `/data/dts-stack`。
**现场只使用 `upgrade-all.sh`，不需要修改或 source `dts-upgrade.vars`。**
升级入口为纯 Shell，宿主机不需要 Python3、jq、psql，也不需要 Git。

## 1. 放齐交付物

完整的正式 v2.2.3 部署包和对应镜像放在同一个交付目录：

```text
交付目录/
├── dts-upgrade-v3/       本工具包，包含 SOURCE_COMMIT、SHA256SUMS
├── pkg/
│   ├── dts-stack/        正式部署包内容
│   └── extra/           版本和文件校验清单
└── images/              镜像 *.tar 和 SHA256SUMS
```

## 2. 检查，然后升级

root 登录服务器，进入解压后的 `dts-upgrade-v3` 目录，先执行只读检查：

```bash
bash upgrade-all.sh check
```

检查通过后，核对现场主机名、端口和挂载，在维护窗口冻结用户操作及外部写入，再执行：

```bash
bash upgrade-all.sh apply --accept-compose --yes
```

脚本自动识别上一级交付目录，依次完成镜像回退点、停服务冷备、安装、数据库迁移和技术检查。
`--yes` 确认停机及外部停写；`--accept-compose` 确认使用正式产品 Compose。
看到 `TECHNICAL COMPLETE` 后，验收原账号登录、大屏、查询和用户权限，再恢复原先运行的 Airflow。

## 3. 中断时，只续跑

```bash
bash upgrade-all.sh status
bash upgrade-all.sh resume --accept-compose --yes
```

自动读取最近一次运行记录并保留首次备份；不要重新执行 `apply`。

仅需要回滚时，先用 `status` 核对记录，再执行：

```bash
bash upgrade-all.sh rollback --yes
```

回滚会恢复升级前的整套冷备，包含 PostgreSQL 数据，冷备后的新写入不会保留。
先确认停写及数据取舍；恢复后服务保持停止，核对结果再按旧版本方式启动。

## 其他说明

- [现场操作说明](ONE-COMMAND.md)：目录、参数、记录位置和完成标准。
- [高级参考](MANUAL.md)：手工分步、异机迁移、故障诊断和历史说明；不要与总入口并行操作同一部署。
- `prepare-node.sh`：交付物尚未到齐时，经 SSH 收集正式交付物；不是升级入口。
- `package.sh`、`tools/`：开发侧打包和维护；现场直接使用已生成的工具包及 SQL。
