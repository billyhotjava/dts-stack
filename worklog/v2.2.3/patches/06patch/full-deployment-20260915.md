# 06patch 鲲鹏完整联调环境部署记录

## 环境与版本

本记录对应 `116.204.25.38` 上的完整 DTS 联调环境。基准域名为 `test.yuzhicloud.com`；这台服务器原先没有业务数据，不是已有约 8,000 条人员历史的现场数据库。

- 基线：`a385ccda356f44c4322958f797d82b887d50c21a`，2026-06-18 22:35。
- 分支：`06patch`；MDM 核心补丁：`a604b66c0af80c8bd353c52b6e6b10a807da8ebf`。
- 七个 DTS 应用镜像的原生构建源码：`07e76104388812dc3ff56583713cbe1b5b99f0c2`。
- 完整部署期间的配置修复：`0cb2ed16896420953c152d08a188f4859c473a50`、`986bd2c9135a5f2f5d3857249127a7b35ffc4c6b`。这些提交没有修改 Java 应用代码，不将既有应用镜像宣称为重新构建。
- 远程源码及构建目录：`/opt/dts`；部署目录：`/data/dts-stack`；Compose 项目：`dts-stack`。
- 系统：麒麟 V10、aarch64、Docker 18.09.0。Compose 1.29.2 使用本分支 `tools/compose/arm` 中的离线归档安装。

远端已同步到 `986bd2c91`。后续 `imgversion.conf` 的 dbt 标签修正及本文在本地提交后，因连接中断尚未同步到远端；运行 `.env` 已使用 `dts-dbt:1.11.2`。

源码以已推送分支的 Git bundle 同步到服务器的裸仓库，再在 `/opt/dts` 执行 `git pull --ff-only` 并核对 SHA。没有复制未提交的应用源码、容器内替换 JAR 或创建临时修补镜像。

## 登录入口与配置

| 用途 | 地址 | 验证账号 |
| --- | --- | --- |
| 平台 | `https://bi.test.yuzhicloud.com` | `opadmin` |
| 管理端 | `https://biadmin.test.yuzhicloud.com` | `sysadmin` |
| 身份服务 | `https://sso.test.yuzhicloud.com` | 管理员账号 |
| API | `https://api.test.yuzhicloud.com` | 按接口授权 |
| 元数据管理 | `https://meta.test.yuzhicloud.com` | 受平台代理认证及 OpenMetadata 认证约束 |
| 调度 | `https://flow.test.yuzhicloud.com` | 受平台代理认证及 Airflow 认证约束 |

密码采用本次指定值，实际修改了数据库角色、身份服务及应用客户端凭据；本文和发行包不记录明文密码。`sysadmin`、`authadmin`、`auditadmin`、`opadmin` 保留各自职责，不为页面验收扩大角色权限。

三员登录 IP 限制按部署时确认的运维出口地址设置。运维出口发生变化时，应核对部署 `.env` 中的白名单及身份服务用户 `allowed_ip`，不要直接关闭 IP 校验。

证书使用既有测试 CA 为 `*.test.yuzhicloud.com` 和根域生成，浏览器首次访问会提示证书不受信任。自动验收仅在隔离的浏览器上下文接受该证书，没有更改工作站全局信任设置。

Elasticsearch 所需 `vm.max_map_count=262144` 已写入服务器 `/etc/sysctl.d/99-dts-elasticsearch.conf`。Kafka UI、OpenMetadata 和 Airflow 的辅助宿主机端口绑定到回环地址，公网访问走代理。

## 本轮确认并解决的配置问题

1. **metrics 数据库认证失败**：旧 Compose 1.29.2 解析嵌套默认值 `${PG_PWD_METRICS:-${PG_PWD_DTPS:-dts_metrics}}` 时，在实际密码末尾多加 `}`。真实环境对照验证显示密码长度从 10 变为 11。将 PostgreSQL 和 metrics 的两处配置统一改为单层 `${PG_PWD_METRICS:-dts_metrics}` 后，实际渲染密码相等，metrics 恢复健康。没有修改业务表。
2. **Kafka 启动误报配置目录不可写**：同一 ARM64 镜像中，默认 seccomp 下 Bash 权限检查失败，而实际创建文件成功；增加 `seccomp=unconfined` 后检查通过。只在 legacy Compose 的 Kafka 服务使用已有的旧 Docker 兼容方式，保持 UID 1000 和原数据卷，服务恢复健康。升级 Docker 后应重新验证是否可撤除该兼容设置。
3. **dbt 构建依赖漂移**：`dbt-postgres==1.10.0` 的开放依赖选择了 `dbt-core 2.0.0rc4`。该构建已取消，Dockerfile 明确固定 `dbt-core==1.11.2`。完整 ARM64 包的镜像版本配置同步为 `dts-dbt:1.11.2`，避免首次初始化选择未包含的 `1.10.0` 标签；实际 legacy 初始化函数的版本选择检查通过。非 legacy 安装不在本次验证范围。
4. **OpenMetadata 采集令牌**：使用管理员 API 更新密码并生成采集机器人令牌。该版本生成接口的返回配置不能直接作为 Bearer 凭据使用；通过 `GET /api/v1/users/token/{id}` 获取解密后的令牌后，受保护的数据库服务列表接口验证通过。只将验证通过的令牌写入运行 `.env`，不写入 Git 或交付包。

## 数据保护与 MDM 验证

变更前备份位于服务器 `/root/dts-full-deploy-20260915/backups`，包含 admin、Keycloak 数据库及运行配置。该目录权限受限，不作为可分享交付物。

本轮保留原两条成功历史，并在更换域名和凭据后再次用同一 JSON 回调：

| 批次 | 历史记录 | 批次状态 | 成功 / 失败 |
| --- | --- | --- | --- |
| 1101 | 1201 | COMPLETED | 1 / 0 |
| 1102 | 1202 | COMPLETED | 1 / 0 |
| 1251 | 1301 | COMPLETED | 1 / 0 |

三条历史属于 `patch06_repeat_user_01`，复用同一个 Keycloak ID `6b70e519-c044-42be-be57-be768313ea29`。原两条记录内容保留；PostgreSQL 配置重建后再次确认三个挂载路径和三条历史均保留。测试账号保持禁用，自动导入不启用账号登录。

原生 ARM64 的 16 项 MDM 回归结果沿用 [arm64-verification.json](arm64-verification.json)，包含每种约束状态下 8,000 条历史的完整摘要核对。配置修复不代替现场存量数据库的升级验证。

## 验证与交付状态

截至 2026-09-15 14:23（北京时间），完整部署尚未完成。约 14:20 起远程连接中断：既有 SSH 连接无返回，新连接在 SSH banner/密钥交换前关闭；HTTPS 同时失败。直连及另一代理路径均不能取得服务器响应，而 GitHub HTTPS 正常。尚不能区分服务器状态与该目标的网络链路问题，不能据此判断密码错误或宣称容器已停止。

连接中断前的最后一次容器快照：

- 14 个服务处于运行状态：admin、platform、ingestion、analytics、metrics、两个前端、PostgreSQL、Keycloak、Traefik、Kafka、Kafka UI、Elasticsearch、OpenMetadata。具有健康检查的服务均为 healthy；其余已分别通过页面或实际 API 检查。
- OpenMetadata 初始化容器退出码为 0；管理员新密码登录、采集机器人受保护 API 调用及 DTS 两个服务的令牌配置核对通过。
- dbt 原生构建仍在下载依赖；Addax、Airflow 构建尚未取得完成证据。OpenMetadata ingestion 大镜像仍在传输。后台任务可能继续运行，恢复连接后必须先读现有日志、镜像及容器状态，避免重复构建或重复初始化。
- Airflow 四个服务、dbt 服务、OpenMetadata ingestion 服务尚未取得部署完成证据。完整离线包尚未生成、未校验、未交付。
- `bi.test`、`biadmin.test`、`sso.test` 已验证解析到目标服务器；`test` 根域及 `api.test`、`meta.test`、`flow.test` 当时仍无 A 记录。需要补齐相关 DNS 后再执行公网入口验收。

`meta`、`flow` 在六月配置中使用平台代理认证；已登录平台的 Cookie 为主机范围，不能直接推断独立子域页面具备有效会话。这两个页面尚未进行真实登录验收，恢复后应分别验证，不能以 OpenMetadata API 正常替代页面验收。

已完成真实浏览器登录：`sysadmin` 进入管理端，组织机构页显示 `06patch验证部门`；`opadmin` 进入平台工作台。使用实际服务器响应，没有页面数据替身。浏览器证据位于工作站 `/data/dts-stack/.artifacts/06patch-arm64-ui`；其中 `*-state.json` 含会话凭据，不可分享。

MDM 以外未执行真实业务数据源、调度任务、元数据采集和 BI 报表的完整业务验收。账号未绑定业务部门，工作台显示空数据，不将此视为业务验收通过。

恢复操作顺序：先确认服务器与 SSH 通路，再读取 `/root/dts-full-deploy-20260915` 中的构建退出码及日志，核对现存镜像 ID 和 Compose 状态；完成剩余构建和服务初始化，验证版本与凭据，补齐完整包、校验清单和公开入口验收。保留已存在的数据、密钥、MDM 历史及已导出的镜像文件。

现场增量包 `2.2.3-06patch.1-arm64.tar.gz` 仍然只含 admin 修复镜像，SHA-256 为 `60b72f0c7d810191b96d9a5d2eaf9cf0eb294ae7db550b7666a9134d77eb8f74`。本次完整联调环境与后续完整包不改变 [现场增量升级要求](README.md#现场增量升级)。不得把联调环境 `.env`、数据库或证书覆盖到现场。
