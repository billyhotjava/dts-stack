# 生产服务器原地升级：06patch → v2.2.3

适用：在生产服务器同一部署目录、同一 Compose 项目上把 06patch 升级到 v2.2.3。另一台机器冷复制旧库的现场演练见 [phases3](../phases3/README.md)。

## 原则

- 产品文件整体替换：compose、`init.sh`/`start.sh`/`stop.sh`、`bin/`、`imgversion.conf`、`services/` 下的产品运行文件。
- 现场配置保留：`.env` 已有的每一行不动；`config/`（MDM 等）、`services/certs/`、`services/*/data`、`logs/` 不覆盖。`config/`、`services/certs/` 与新包不同的文件记为 KEEP_SITE，新包版本放在计划目录 `site-diff/` 供对照。
- `.env` 只补 v2.2.3 模板新增的键，取值规则从新包 `init.sh` 解析：随机令牌/密钥、字面默认值、引用其他键、出站令牌等于对端入站令牌；`COMPOSE_PROJECT_NAME` 取现有项目名（否则会建新项目、换新的空 Kafka/ES 卷）。规则无法识别的新键直接停止。`IMAGE_*` 按新 `imgversion.conf` 更新。
- 同名镜像标签会被新版本覆盖：备份按标签保存当前部署引用的全部镜像，回滚时 `docker load` 恢复原标签。验收前不要清理镜像。
- Kafka/ES 等命名卷在部署目录之外，单独备份和恢复。
- 06patch 生成的 Airflow DAG（旧直连 dbt 流程）归档到计划目录，不再被调度；新包不带 DAG 文件。

## 准备

- v2.2.3 无镜像部署包：用随包 `.sha256` 校验后解压到部署目录外，得到含 `dts-stack/`、`extra/` 的目录。
- v2.2.3 镜像目录：各镜像 `*.tar` 及同目录 `SHA256SUMS`。
- 同一提交生成的升级工具附件（含本目录与 phases3），解压到部署目录外。

## 步骤

```bash
export DTS_INPLACE=/data/dts-upgrade-tools/upgrade/v2/inplace
T=/data/dts-stack                 # 现场部署目录
E=/data/dts-upgrade-evidence/inplace-$(date +%Y%m%d)   # 不存在的新目录
bash "$DTS_INPLACE/01-inplace-upgrade.sh" backup --target "$T" --backup "$E/backup" --yes
bash "$DTS_INPLACE/01-inplace-upgrade.sh" plan --target "$T" --backup "$E/backup" \
  --package /data/dts-upgrade-pkg --plan "$E/plan"
# 审核 env-plan.tsv、files.tsv、site-diff/、archive.tsv、compose.diff
bash "$DTS_INPLACE/01-inplace-upgrade.sh" apply --plan "$E/plan" --images /data/dts-upgrade-images --yes
cd "$T" && ./start.sh legacy      # ingestion/platform 可能卡在退役迁移
bash /data/dts-upgrade-tools/upgrade/v2/phases3/01-fix-platform-ingestion.sh check
bash /data/dts-upgrade-tools/upgrade/v2/phases3/01-fix-platform-ingestion.sh apply --yes
```

1. backup：记录项目容器、命名卷和镜像；按标签 `docker save` 镜像；`compose down`（保留卷）并确认 PG 正常关闭；冷复制整个部署目录并逐文件比对属主、权限、内容；用 PG 镜像打包命名卷；写 `SHA256SUMS` 和 `COMPLETE`。备份后服务保持停止。
2. plan：只读。用包自带清单校验包；生成合并后的 `.env`（`private/after.env`，权限 600）和 `env-plan.tsv`（只列键名与来源，不含密钥值）；`files.tsv` 列出 ADD/REPLACE/KEEP_SITE/SAME；`archive.tsv` 列出要归档的旧 DAG；`compose.diff` 供核对现场 compose 改动。现场若曾改过 compose（端口、主机名、挂载），须在替换后的新 compose 上重新应用。
3. apply：核对计划后目标、备份、包均未变化；先校验并加载镜像，确认新 compose 引用的每个 `IMAGE_*` 都在本地且为 arm64，再归档旧 DAG、安装产品文件（只新建缺失目录，沿用包内权限）、写入 `.env`，最后调用新包的 `dts_prepare_runtime_permissions`。不启动服务。
4. 启动与退役迁移：按原方式 `./start.sh legacy`。ingestion 卡在 `20260801_03` 时 platform 不会被创建，属预期，交由 phases3。原地升级 `.env` 原样保留，站点密钥天然一致，不需要 phases3 README 里的密钥迁移；phases3 check 报告的大屏密级问题仍需处理。
5. 回滚：

```bash
bash "$DTS_INPLACE/01-inplace-upgrade.sh" rollback --backup "$E/backup" --yes
cd "$T" && ./start.sh legacy
```

回滚先停项目，把升级后的目录改名保留为 `$T.rollback-时间`，从备份恢复目录并逐文件比对，`docker load` 恢复原镜像标签并核对 Image ID，再恢复命名卷。部署目录为独立挂载点时脚本拒绝改名，须人工恢复。

## 失败处理

| 阶段 | 结果 | 处理 |
| --- | --- | --- |
| backup 失败 | 服务可能已停 | 查看备份目录 `private/`，修正后用新的备份目录重做；不要在不完整备份上 plan |
| plan 停止 | 不改动任何内容 | 按提示处理（未知 `.env` 新键、项目未停、包校验失败），用新的计划目录重做 |
| apply 镜像检查失败 | 只加载了镜像，文件未动 | 补齐镜像目录后重新 apply |
| apply 中途失败 | 目录可能部分更新 | 直接 rollback |
| 启动或 phases3 后业务不可用 | 已执行新版迁移 | rollback 后启动旧版本；不要让旧版本连接已迁移的库 |
