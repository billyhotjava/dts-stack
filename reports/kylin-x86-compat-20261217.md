# 172.10.2.103 麒麟 V10：已有 x86 镜像兼容性验证

验证日期：2026-12-17（Asia/Shanghai）。目标主机：`dts03 / 172.10.2.103`。

结论：本机已有 `normal` 模式的 11 个 `linux/amd64` 镜像，在该海光 x86_64 麒麟主机上全部成功导入并通过基础运行检查。验证使用 Docker 默认 seccomp，无 `privileged`、无关闭 seccomp、无安装容器依赖、无重建或重打标签。此结论覆盖镜像及基础运行时；整栈业务尚未部署验收。

## 构建身份与归档一致性

- 源码分支：`main`；源码 SHA：`af948b678b8bd69ae3d68814e4bfca45b367ed94`。
- 原始构建批次：`20261217105230`；正式入口：`builds/dts-build.sh -all`。原始构建记录退出码为 0；本次没有重新编译。
- 选择归档：本机 `builds/dist/*-20261217105230.tar`（normal），合计 6,510,633,472 字节。未导入同 tag 的 `legacy-dist` 归档。
- 已核对提交内 `imgversion.conf`、构建计划和本批 11 个 tag；版本配置 SHA256：`853e4f401822eda29dce67451794eaeef10e8a6d98cecbc53aca842f56c221d5`。
- 每个归档均在远端重新计算 SHA256，与本机构建验证清单一致；导入后镜像 ID、架构与源码 revision label 均一致；结束时再次核对全部 11 个镜像。
- 完整镜像 ID、归档 SHA256、执行命令和输出见 [results.json](kylin-x86-compat-20261217/results.json)。

| 镜像 tag | 镜像 ID 前 12 位 | 归档/身份/基础运行 |
| --- | --- | --- |
| `dts-addax:6.3.0` | `a9f4566e4497` | 通过 |
| `dts-admin-webapp:1.0.0` | `3545113153b7` | 通过 |
| `dts-admin:1.0.0` | `ef7ae9a3f21d` | 通过 |
| `dts-airflow-om:2.9.3-om` | `2c3944b76186` | 通过 |
| `dts-analytics:1.0.0` | `74b0561c4dc8` | 通过 |
| `dts-dataservice:1.0.0` | `a083edb819f0` | 通过 |
| `dts-dbt:1.10.0` | `87648ed6e492` | 通过 |
| `dts-ingestion:1.0.0` | `872fe3aaf469` | 通过 |
| `dts-mdm:1.0.0` | `5cd3fc3b13f2` | 通过 |
| `dts-platform-webapp:1.0.0` | `20fcf3b11dc1` | 通过 |
| `dts-platform:1.0.0` | `9a574d69bf71` | 通过 |

## 目标环境

| 项目 | 实测值 |
| --- | --- |
| 操作系统 | Kylin Linux Advanced Server V10 (Halberd) |
| 内核 | `4.19.90-89.11.v2401.ky10.x86_64` |
| CPU | Hygon C86-4G (OPN:7491)，`x86_64`，255 个在线逻辑 CPU |
| 内存 | 750 GiB，总体资源充足 |
| Docker | `18.09.0`，EulerVersion `18.09.0.261`，API `1.39` |
| runc / libseccomp | `1.0.0-rc3` / `2.5.0-5.p03.ky10.x86_64` |
| 存储 | `overlay2` / XFS，`d_type=true`；结束时 Docker 分区剩余约 194 GiB |
| Compose | `docker compose` 与 `docker-compose` 均不存在 |
| 初始 Docker 状态 | 0 容器，0 镜像 |

原始环境记录见 [host-preflight.log](kylin-x86-compat-20261217/host-preflight.log)。

## 实际执行的检查

所有容器均为一次性诊断容器，`--network none`，未映射宿主端口、未挂载宿主目录，限制为 2 CPU / 1 GiB 内存 / 1024 PIDs；使用原始镜像 ID，未修改业务代码、JAR、静态资源或依赖。

| 对象 | 执行内容 | 结果与边界 |
| --- | --- | --- |
| admin / platform / ingestion / dataservice / mdm / analytics | `java -version`；`java -Djarmode=tools -jar /app/app.jar help` | 6/6 通过，Java 21 与 Spring Boot JAR 启动工具正常；未启动依赖数据库和认证的完整服务 |
| admin-webapp | 原始入口启动 Nginx，容器内 HTTP 请求静态首页与 `runtime-config.js` | 静态资源成功响应；Nginx `1.30.9` |
| platform-webapp | 原始入口启动 Nginx，容器内 HTTP 请求静态首页与 `runtime-config.js` | 两项均 HTTP 200；无后台时处于原有等待后端的占位配置，未验证 API 代理或登录 |
| airflow-om | `airflow version`，Python 线程、Airflow / spaCy 导入、离线模型包版本 | Airflow `2.9.3`，模型 wheel `en_core_web_md 3.7.1`，全部通过；未启动调度器或运行 DAG |
| dbt | 原始入口 `--version`，Python 线程、SSL、PostgreSQL adapter 与 psycopg2 导入 | dbt-core `1.10.22` / postgres adapter `1.10.0`，通过；业务执行受下述认证限制 |
| addax | Java 17；原始 `addax.sh` 执行 `streamreader → streamwriter` 示例 | 实际打印并统计 10 行、150 字节、0 失败，退出码 0；未连接外部数据源 |

平台前端首轮 HTTP 请求已成功，但诊断脚本在回收其等待后端的入口进程时挂起，最终命令返回 255。保留该原始记录；调整诊断回收方式后，使用同一镜像的原始入口重新启动，首页和运行配置均返回 200，随后显式删除测试容器。没有修改镜像或仓库入口脚本。

Addax 首轮使用 `print=false` 时作业成功但记录统计为 0；因此又用可观测的 `print=true` 样例重新执行，逐行核对 10 条输出及最终统计，不以首次退出码 0 代替数据处理成功。

## 实际使用前仍需处理的事项

1. **Compose 缺失**：当前不能通过仓库正式 Compose 配置部署整栈；需补齐与目标 Docker/API 兼容的 Compose 运行环境。此次没有安装或升级 Docker、runc、Compose。
2. **dbt 认证限制**：镜像内不可变元数据是 `IMAGE_CERTIFICATION_STATUS=NOT_CERTIFIED`。通过原始入口执行 `run` 实测返回 42 和 `DBT_RUNTIME_NOT_CERTIFIED`；这是镜像既有业务门禁，基础运行正常并不代表 dbt 模型可执行。此次未绕过认证门禁。
3. JAR 工具输出存在 platform 的多 SLF4J provider 提示，以及 analytics 的 commons-logging 提示；命令均退出 0。未在本次兼容性检查中修改依赖。

## 验证阶段与最终现场

| 阶段 | 状态 |
| --- | --- |
| 源码/开发测试 | 核对已有源码 SHA 与构建记录；本次未修改源码、未重新执行单元/组件/前端测试 |
| 正式构建/交付包 | 核对既有正式入口构建产生的 11 个镜像归档及清单；未重新构建或生成完整部署交付包，未验证基础依赖镜像 |
| 容器部署 | 完成一次性镜像运行检查；未执行 `init`、正式部署或升级 |
| 真实页面验收 | 仅容器内静态 HTTP 检查；未执行浏览器渲染、登录、权限或完整业务验收 |

- 结束时 **0 个容器**，11 个经核对的 normal 镜像保留在 Docker 中。
- 归档保留在远端 `/var/tmp/dts-image-compat-af948b678-20261217/builds/dist/`；未创建 `/data/dts-stack` 部署目录。
- 宿主原有 SSH 与 `172.10.2.103:58080` 的 httpd 监听仍存在；未发布诊断容器端口。
- 最终镜像身份、容器列表和端口快照见 [postflight.json](kylin-x86-compat-20261217/postflight.json)。

归档检查：纯文本日志仅规范化行尾空白，JSON 中保留完整原始命令输出。本次仅新增报告与证据文件，没有业务函数修改。GitNexus 对新增报告路径返回 `UNKNOWN / Target not found`；文件枚举及引用检索确认该路径此前不存在，未发现既有引用。提交前 `detect-changes --scope all` 检查覆盖这 10 个新增文件，未与已索引符号重叠；这表示文档变更，不表示运行态业务已经验收。
