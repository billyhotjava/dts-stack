# 麒麟 x86：Compose 兼容性与首次部署准备

检查时间：2026-12-17 至 2026-12-18（Asia/Shanghai）。主机：`172.10.2.103 / dts03`。

结论：新安装的 **docker-compose 1.29.2** 可连接 Docker 18.09 / API 1.39，并实际创建、运行及删除一次性 Java 21 容器，指定 `platform: linux/amd64` 时同样退出 0。仓库的正式 `legacy` 配置可以解析，包含 22 个服务；默认 `app` 配置不被该 Compose 版本支持。

## 正式配置检查

- `docker compose` 子命令仍不可用；已安装的是独立 `docker-compose` 命令。
- 使用与已有镜像一致的源码 `af948b678b8bd69ae3d68814e4bfca45b367ed94`，通过正式入口 `builds/dts-build.sh --pack --no-images` 生成配置交付包。
- 配置包：`/tmp/dts-kylin-compose-20261217/dts-stack-af948b678-config.tar.gz`，约 98 MiB。
- 包 SHA256：`4ce640a568f5ee2e200bfac35ef7490ae07bacf0da78fa143d31e47b61ad4871`；远端已重新校验通过。
- 默认 `docker-compose-app.yml` 解析失败：Compose 1.29.2 不支持其中的 `depends_on.required` 和 `volumes.bind.create_host_path`。
- 仓库自带 `docker-compose.legacy.yml` 原样解析成功：22 个服务、18 个服务镜像。另保留按需任务使用的 `dts-addax:6.3.0`，现场共 19 个相关镜像。
- 解析使用单独的占位变量文件 `preflight.env`，只用于静态预检；没有生成部署 `.env`，没有将占位值用于运行业务服务。正式站点变量仍应由 `init.sh` 生成并再次核对。
- 没有为了兼容 Compose 改写、删减或覆盖正式 YAML。

配置解析和实测记录见 [证据目录](kylin-compose-preflight-20261217/compose-parse.json)。

打包源码为本机隔离的干净 detached checkout，打包前后 SHA 不变，构建清单与其一致。脚本内置 `git pull --ff-only` 因 detached HEAD 返回警告，脚本按其原有逻辑继续打包；未将刚获取的其他提交混入旧镜像对应的交付包。原开发分支及其既有提交保留。

## 基础镜像准备与运行

基础依赖名称全部取自同提交的正式 `imgversion.conf`。8 个基础镜像在本机记录完整 ID/digest 后导出，通过原始归档离线传至服务器；服务器重新计算包 SHA256、导入并逐项比对镜像 ID 和架构。

| 基础镜像 | 镜像 ID 前 12 位 | 基础命令退出码 |
| --- | --- | --- |
| `apache/kafka:4.1.2` | `69972c3ac7ce` | 0 |
| `docker.elastic.co/elasticsearch/elasticsearch:8.11.4` | `b7c0bf7f2e52` | 0 |
| `openmetadata/ingestion:1.11.5` | `ade881f91dec` | 0 |
| `openmetadata/server:1.11.5` | `dce81bcc8917` | 0 |
| `postgres:17.6` | `50903ccdcab5` | 0 |
| `provectuslabs/kafka-ui:v0.7.2` | `99307ab28a49` | 0 |
| `quay.io/keycloak/keycloak:26.3.4` | `697be9b21807` | 0 |
| `traefik:v3.5.2` | `72fe7ceeba11` | 0 |

运行检查分别为 Kafka/Elasticsearch/Keycloak/Traefik/PostgreSQL 的版本命令、Kafka UI/OpenMetadata Server 的 Java 版本命令，以及 OpenMetadata Ingestion 的 Python 包导入与版本检查。8/8 返回 0。所有诊断容器均为隔离网络、无宿主目录挂载、无宿主端口映射、2 CPU / 2 GiB 内存限制，使用默认 seccomp，结束后全部清理。

Kafka 与 Elasticsearch 在 `--network none` 下输出容器本机名解析告警，同时正常输出版本并返回 0；这些结果没有验证正式桥接网络和 DNS。OpenMetadata Ingestion 输出 Python 3.10 兼容性预告，包版本为 `1.11.5.1`；未修改依赖。

基础归档：

| 文件 | 字节数 | SHA256 |
| --- | --- | --- |
| `base-images-first.tar` | 8439608832 | `a84636f36d751f303a175ffd725abc07cb1bac33016bfb99c327520fc9c214df` |
| `base-images-second.tar` | 728733184 | `2d9c5956fca65a64e8c1c82635bc1ffd4b5fd9b949b527dcff08efa6247a8748` |

完整 ID、digest、命令和输出见 [base-validation.json](kylin-compose-preflight-20261217/base-validation.json)。第一次导出选择了本机 `/tmp` 内存盘，因空间不足失败；已清除本次不完整临时文件，改在 `/var/tmp/dts-kylin-compose-assets-20261217/` 的磁盘目录重新导出并校验。此处列出的均为重试成功后的归档。

## 可复核的下一步

[首次部署计划](kylin-compose-preflight-20261217/deployment-plan.md) 已列出完整 22 个服务、目标目录、端口及初始化方式。

- 目标部署目录：`/data/dts-stack`，尚不存在。建议首次测试使用 `dts.local`，基础设施初始化密码独立随机生成；三员账户策略沿用产品初始化逻辑。
- 正式入口：完整解包到部署目录后执行 `./init.sh legacy app <初始化密码> dts.local`，由部署目录 Compose 管理正式容器。
- 宿主端口 80、443、5432、8585、18090、18092、38012 和回环地址上的 19092 未发现占用；原有 httpd 在 58080。
- 所需正式配置包、11 个原始 DTS 镜像及 8 个基础镜像归档均已准备，DTS 标签和 ID 与上一轮记录一致。
- 保留已有 dbt 镜像的 `NOT_CERTIFIED` 门禁；本次不会将版本命令成功当作 `dbt run` 可执行。

用户提供的 AGENTS.md 明确要求“部署、升级或重跑 init 前须经用户确认”。此次尚未运行 init，也未创建正式数据库、realm 或站点证书；首次部署将在用户确认后执行。

## 阶段与最终状态

| 阶段 | 本次结果 |
| --- | --- |
| 源码/开发测试 | 无业务源码修改；未重跑单元、组件、前端测试 |
| 正式构建/交付包 | 镜像沿用已验证的 `20261217105230` 构建；同 SHA 正式配置包已生成并校验，未重建 DTS 镜像 |
| 容器部署 | Compose 一次性容器实测通过；基础镜像导入与基础命令通过；尚未正式部署 |
| 真实页面/业务验收 | 本轮未执行；数据库初始化、登录、权限、调度及 dbt 业务均不能宣称完成 |

结束时核对全部 19 个镜像身份一致，0 个容器残留；现场记录见 [postflight.json](kylin-compose-preflight-20261217/postflight.json)。

本次仅新增报告和证据。GitNexus 对新增报告路径返回 `UNKNOWN / Target not found`，索引不能给出其调用方或流程；文件枚举及引用搜索未发现既有目标。未编辑业务函数，提交前仍执行 `detect-changes --scope all`。
