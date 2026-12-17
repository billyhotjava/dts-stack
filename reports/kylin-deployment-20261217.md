# 麒麟 x86 首次部署交接：172.10.2.103

用户已确认使用 `dts.local` 和指定初始化密码执行首次部署，并单独授权校准整机时间、重发证书和重启当前 DTS 服务。用户随后要求停止后续测试，改为手工操作；本报告只归档已有记录，没有继续执行测试或最终运行态探测。

## 访问和账号

- 管理端：<https://biadmin.dts.local>
- 业务端：<https://bi.dts.local>
- Keycloak：<https://sso.dts.local>，管理账号 `admin`；密码为用户指定的初始化密码。
- 三员账号：`sysadmin`、`authadmin`、`auditadmin`，仓库产品初始口令为 `sa`。用户指定的初始化密码已用于数据库及 Keycloak 基础设施初始化，未改变产品的三员初始口令策略。
- 管理端 `sysadmin / sa` 已在校时前完成真实浏览器登录，登录、whoami、菜单、申请列表等 API 均返回 200；校时后未继续登录复测。

如本机 DNS 尚未配置，可在访问电脑的 hosts 文件加入：

```text
172.10.2.103 biadmin.dts.local bi.dts.local api.dts.local sso.dts.local meta.dts.local flow.dts.local analytics.dts.local
```

站点使用本次初始化生成的本地 CA，需要在访问端信任 [CA 证书](kylin-deployment-20261217/ca.crt)。该文件只有公开证书，没有私钥。CA 的 SHA256 指纹为：

`c6a51875d506d0a8084212529372c66a68785c4c5d2ec6632129a415b6bb1aca`

## 源码、交付与部署

- 应用源码 SHA：`af948b678b8bd69ae3d68814e4bfca45b367ed94`；镜像构建批次：`20261217105230`，normal `linux/amd64`。
- 沿用上一轮验证的 11 个 DTS 镜像；8 个基础镜像由同提交的 `imgversion.conf` 选取。部署前、校时维护前均核对了全部 19 个镜像 ID。
- 正式配置包：`dts-stack-af948b678-config.tar.gz`，SHA256 `4ce640a568f5ee2e200bfac35ef7490ae07bacf0da78fa143d31e47b61ad4871`。
- 部署目录：`/data/dts-stack`；Compose 项目：`dts-stack`；网络：`dts-core`。
- Compose：独立 `docker-compose 1.29.2`，使用仓库原始 `docker-compose.legacy.yml`。默认 app 配置的新版字段不被此 Compose 支持，因此采用仓库正式兼容入口。
- 正式初始化入口：`./init.sh legacy app <用户指定初始化密码> dts.local`。原始脚本退出 0，核心健康门禁通过。
- 生成的 `.env` 与 Compose 解析出的 18 个服务镜像标签已逐项核对，全部符合正式 `imgversion.conf`；另保留按需任务使用的 Addax 镜像。
- 业务源码、镜像及交付脚本未修改；本次没有重新编译 DTS 镜像。现场只通过正式交付包、初始化脚本及部署目录的 Compose 管理。

相关记录：[初始化日志](kylin-deployment-20261217/initialize.log)、[实际镜像配置](kylin-deployment-20261217/actual-compose-images.json)。

## 已完成的页面与服务检查

真实 Chromium 浏览器在本机使用临时 NSS 依赖、中文字体和域名解析规则访问服务器；登录页诊断使用 `ignoreHTTPSErrors`，因此浏览器渲染成功本身不代表证书验证通过。没有在服务器联网补装业务依赖。

- 管理端、业务端登录页均 HTTP 200，无 JavaScript 页面异常；完整截图见 [管理端](kylin-deployment-20261217/browser-biadmin-initial.png)、[业务端](kylin-deployment-20261217/browser-bi-initial.png)。
- 管理端 `sysadmin` 登录成功，进入真实“我的申请”页面，保留原角色菜单；[登录后截图](kylin-deployment-20261217/browser-sysadmin-login.png)及 [API 状态记录](kylin-deployment-20261217/browser-sysadmin-login.json)。
- 6 个后端的真实健康端点均返回 `UP`；[健康响应](kylin-deployment-20261217/backend-health.json)。
- 本轮未额外创建用于测试的业务用户、数据源或模型，未执行完整权限、调度或数据处理闭环。未将登录页或健康探针通过等同于完整业务验收。

校时前的完整容器快照为 22 个：19 个运行，其中 12 个健康；3 个退出 0 的任务容器包括 Airflow 初始化、OpenMetadata 初始化和 dbt ingestion 工具作业。后者在正式配置中为一次性命令、`restart: no`。

| 服务 | 校时前状态 | 校时前健康状态 | 退出码 |
| --- | --- | --- | --- |
| `dts-platform-webapp` | running | 无探针 | 0 |
| `dts-platform` | running | healthy | 0 |
| `dts-openmetadata-ingestion` | exited | 无探针 | 0 |
| `dts-kafka-ui` | running | 无探针 | 0 |
| `dts-admin` | running | healthy | 0 |
| `dts-ingestion` | running | healthy | 0 |
| `dts-mdm` | running | healthy | 0 |
| `dts-dataservice` | running | healthy | 0 |
| `dts-analytics` | running | healthy | 0 |
| `dts-kafka` | running | healthy | 0 |
| `dts-proxy` | running | healthy | 0 |
| `dts-admin-webapp` | running | 无探针 | 0 |
| `dts-openmetadata` | running | 无探针 | 0 |
| `dts-openmetadata-init` | exited | 无探针 | 0 |
| `dts-elasticsearch` | running | healthy | 0 |
| `dts-airflow-scheduler` | running | 无探针 | 0 |
| `dts-airflow-triggerer` | running | 无探针 | 0 |
| `dts-airflow-webserver` | running | healthy | 0 |
| `dts-airflow-init` | exited | 无探针 | 0 |
| `dts-dbt` | running | 无探针 | 0 |
| `dts-keycloak` | running | healthy | 0 |
| `dts-pg` | running | healthy | 0 |

PostgreSQL 首次初始化时发生过一次重启，随后正式 init 的幂等 ensure 收敛了角色与数据库，健康检查和后端数据库检查通过。未删除或重置数据。

## 时钟及证书修复

页面验收发现服务器时钟比可信 UTC 快约 28,780 秒，chrony 未同步；本地显式信任初始 CA 后仍报 `certificate is not yet valid`。原证书 notBefore 为 `2026-12-17 16:06:12 UTC`，当时真实 UTC 约 08:15。

用户授权后完成：

1. 在服务器 `/var/tmp/dts-before-clock-fix-af948b678-20261217` 备份证书、私钥、站点 `.env` 及 PostgreSQL 全库。目录权限 700，备份文件权限 600；私钥和数据库备份没有拷出服务器。
2. 通过部署目录 Compose 停止此前运行的 19 个服务；按可信 UTC 校准系统时间，并写入 UTC RTC，恢复 chronyd 服务。
3. 将本次生成的旧证书文件移到保护备份目录，保留原始证书脚本；执行正式 `services/certs/gen-certs.sh` 重发 CA、服务器证书和 truststore。
4. 服务器 `openssl verify` 对新 CA、服务器证书及 `bi.dts.local` 主机名验证成功；新证书 notBefore 为 `2026-12-17 08:25:59 UTC`。
5. 按依赖顺序恢复 19 个服务，维护脚本阶段健康门禁通过，退出成功。没有重跑 init 或迁移作业，也没有删除持久化数据。

最后一次时钟比较偏差约 `-0.277` 秒。完整记录见 [维护状态](kylin-deployment-20261217/clock-fix-status.json)、[时钟快照](kylin-deployment-20261217/clock-after.json)。

由于最初时钟错误，早期服务器日志、数据库创建时间和任务完成时间可能显示比实际时间晚约 8 小时；保留原始历史，没有改写审计或数据库时间字段。

## 留给手工验收的事项

- 用户要求停止自动测试后，没有再执行 HTTPS/浏览器登录复测、最终容器状态快照或新的功能探测。校时后恢复情况以已有维护脚本记录为准，由用户接手手工检查。
- dbt 镜像不可变元数据仍为 `NOT_CERTIFIED`；此前执行正式入口 `dbt run` 返回 42 / `DBT_RUNTIME_NOT_CERTIFIED`。本次没有绕过门禁。
- 最后一次快照中 NTP 服务 active，但没有有效时间源、尚未同步；系统与 RTC 已校正，长期自动同步仍需可达时间源。
- 初始证书在本机 Python 严格 X.509 校验下另有 `Missing Authority Key Identifier` 提示。新证书经服务器常规 OpenSSL 链验证成功；Python 严格校验未在校时后复核。

## 阶段归档

| 阶段 | 结果 |
| --- | --- |
| 源码/开发测试 | 没有业务源码修改，本轮未运行开发期单元、组件或类型检查 |
| 正式构建/交付包 | 复用同 SHA 已构建镜像，正式配置包已校验；未重新编译镜像 |
| 容器部署 | 正式 init 成功；校时、证书重发及 19 个运行服务恢复成功 |
| 真实页面验收 | 登录页及一次管理端登录已实测；校时后及其余完整业务改由用户手工验收 |

本次仅新增记录和公开 CA。GitNexus 对新报告目标返回 `UNKNOWN / Target not found`，无法由索引给出调用方或流程；路径与引用搜索未发现既有目标。没有修改业务函数，提交前执行图变更分析；所有归档均带上实际镜像源码 SHA。
