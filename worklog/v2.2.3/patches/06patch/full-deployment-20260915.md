# 06patch 鲲鹏完整联调环境部署记录

## 环境与版本

本记录对应 `116.204.25.38` 上的完整 DTS 联调环境。基准域名为 `test.yuzhicloud.com`；这台服务器原先没有业务数据，不是已有约 8,000 条人员历史的现场数据库。

- 基线：`a385ccda356f44c4322958f797d82b887d50c21a`，2026-06-18 22:35。
- 分支：`06patch`；MDM 核心补丁：`a604b66c0af80c8bd353c52b6e6b10a807da8ebf`。
- 七个 DTS 应用镜像的原生构建源码：`07e76104388812dc3ff56583713cbe1b5b99f0c2`。
- 完整部署期间的配置修复：`0cb2ed16896420953c152d08a188f4859c473a50`、`986bd2c9135a5f2f5d3857249127a7b35ffc4c6b`。这些提交没有修改 Java 应用代码，不将既有应用镜像宣称为重新构建。
- 远程源码及构建目录：`/opt/dts`；部署目录：`/data/dts-stack`；Compose 项目：`dts-stack`。
- 系统：麒麟 V10、aarch64、Docker 18.09.0。Compose 1.29.2 使用本分支 `tools/compose/arm` 中的离线归档安装。

远端已同步到 `8433c9cb4`，包含后续 dbt、Airflow、Addax 构建兼容修复。最终配置及文档提交 SHA 以完整包的 `misc/release-manifest.json` 为准。七个应用的源码与各自 Dockerfile 自 `07e761043` 起无差异；各镜像记录实际构建 SHA，不将它们宣称为在最终文档提交上重新编译。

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

更换域名和凭据后、服务器重新开机后，分别对同一 JSON 再次执行真实回调：

| 批次 | 历史记录 | 批次状态 | 成功 / 失败 |
| --- | --- | --- | --- |
| 1101 | 1201 | COMPLETED | 1 / 0 |
| 1102 | 1202 | COMPLETED | 1 / 0 |
| 1251 | 1301 | COMPLETED | 1 / 0 |
| 1451 | 1501 | COMPLETED | 1 / 0 |

四条历史属于 `patch06_repeat_user_01`，复用同一个 Keycloak ID `6b70e519-c044-42be-be57-be768313ea29`。重启后复测逐项核对前三条记录，内容保持不变；第四次同步新增一条合法历史。数据库挂载保持原路径。测试账号保持禁用，自动导入不启用账号登录。

原生 ARM64 的 16 项 MDM 回归结果沿用 [arm64-verification.json](arm64-verification.json)，包含每种约束状态下 8,000 条历史的完整摘要核对。配置修复不代替现场存量数据库的升级验证。

## 关机恢复

14:20 左右的连接中断由用户确认是服务器关机。15:10 左右重新登录成功。Docker 开机日志记录其清理网络数据库 `local-kv.db`，旧容器引用的网络 ID 随后报不存在；普通 `up -d` 创建新网络后，旧容器仍不能启动。

先保存容器镜像和挂载清单，再在 `/data/dts-stack` 使用原项目 `dts-stack`、原 `docker-compose.legacy.yml` 分批 `up -d --force-recreate --no-deps`，让容器接入重建后的网络。PostgreSQL、Kafka、Elasticsearch、Keycloak、代理的镜像及持久化挂载前后对照一致，MDM 原记录和登录状态通过重新登录及数据查询复核。没有删除数据卷，没有恢复空数据库，没有修改 Docker 全局配置。

今后如重启后再次出现相同网络丢失错误，先对照 `docker logs`、`journalctl -u docker` 和 `docker inspect` 确认现象；保存当前挂载和镜像清单，再按数据库/基础设施、应用、前端/代理的依赖顺序在原部署目录重建容器。每批等待健康检查后再继续。不得用 `down -v` 或重跑首次初始化处理这一问题。此次没有再次重启服务器验证开机自动恢复，不能把单次人工恢复视为问题根治。

## 原生依赖镜像

| 镜像 | 实际构建源码 | 验证 |
| --- | --- | --- |
| `dts-dbt:1.11.2` | `c26f38a05` | ARM64；`dbt --version` 为 1.11.2，Postgres 插件 1.10.0 |
| `dts-airflow-om:2.9.3-om` | `29d499e39` | ARM64；OpenSSL 导入检查；具体服务及插件 API 结果见验证文件 |
| `dts-addax:6.0.8` | `8433c9cb4` | ARM64；默认容器参数执行官方 streamreader/streamwriter 示例，10 条记录、0 失败 |

Airflow 原始开放依赖选择了新的 dbt 解析器构建后端，下载重试停滞；固定 `dbt-core==1.11.2` 后完成安装。实际初始化又发现 `pyOpenSSL 24.1.0` 与 `cryptography 50.0.1` 不兼容，报 `GEN_EMAIL` 属性错误。固定 `cryptography==42.0.8` 并在 Dockerfile 中验证 `import OpenSSL`，重新构建原标签，不在运行容器内安装或替换依赖。

Addax 官方归档为 776,842,872 字节，SHA-256：`52b0c34fd2b0bdc544bbc83e147e731b6b3cccd4befe4784d7ee16805dd54775`。从官方 GitHub Release 下载后，在上传两端核对官方摘要。默认 seccomp 下容器内 tar 解压失败；同镜像放宽 seccomp 后成功，但服务器 Docker 守护进程不支持构建安全参数。最终使用 `ADDAX_RELEASE_FILE` 和正式 `Dockerfile.offline`，让 Docker 解包已校验的本地归档。正常 Addax 任务无需放宽 seccomp，本轮示例已验证。

重复构建命令在远程 `/opt/dts` 执行，先完成 Git 提交同步和 SHA 核对：

```bash
PIP_INDEX_URL=https://mirrors.aliyun.com/pypi/simple/ \
  bash builds/dts-build.sh --image dts-dbt dts-airflow-om --legacy

ADDAX_RELEASE_FILE=/root/dts-full-deploy-20260915/addax-6.0.8.tar.gz \
  bash builds/dts-build.sh --image dts-addax --legacy
```

Airflow 旧版基础镜像和 OpenMetadata 依赖的 `pip check` 仍报告版本冲突，涉及部分 Google provider、protobuf、dbt/SQL 血缘解析等。保留完整诊断日志；本轮服务/API 和示例检查不代表这些扩展连接器及业务采集流程已经通过验收，不将此依赖集合标记为完全一致。

## 服务、页面与交付证据

21 个 Compose 服务的镜像 ID、状态，以及 Airflow 认证 API/插件 API、OpenMetadata 机器人 API 的实际结果见 [full-verification.json](full-verification.json)。本轮验证为 18 个常驻服务运行、3 个一次性服务退出码为 0；已定义的健康检查全部通过。Airflow 数据库、scheduler、triggerer 健康，认证 DAG 列表和 OpenMetadata 插件 health/health-auth 接口均返回 200。OpenMetadata ingestion 在没有 dbt artifacts 的空环境中返回 `SKIPPED`、退出码 0；这不代表已完成元数据采集。Addax 为按需任务镜像，不额外常驻一个同名容器。

已在开机后完成真实浏览器重新登录：`sysadmin` 进入管理端，组织机构页显示 `06patch验证部门`；`opadmin` 进入平台工作台。使用真实服务器响应，无页面数据替身。浏览器证据在工作站 `/data/dts-stack/.artifacts/06patch-arm64-ui`；`*-state.json` 含会话凭据，不可分享。

截至本轮验收，`bi.test`、`biadmin.test`、`sso.test` 可解析到目标服务器；`test` 根域及 `api.test`、`meta.test`、`flow.test` 无 A 记录。需补齐相关 DNS 才能继续这些公网入口的验收。`meta`、`flow` 使用平台代理认证，而平台 Cookie 为主机范围，两者独立子域的真实登录尚未通过验收，不能以后台 API 正常代替页面验收。

MDM 以外未执行真实业务数据源、调度 DAG、dbt 模型、元数据采集和 BI 报表的完整验收。账号未绑定业务部门，工作台为空，不将空页面视为业务验收通过。全栈回滚未演练；MDM 的唯一约束回退边界继续遵守 README。

## dbt 现场凭据

本次 dbt 真实数据库连接检查通过。完整 `dbt debug` 返回 1，唯一失败项为镜像内缺少 `git`；从 Git 获取 dbt 依赖不可用，未据此宣称完整 dbt 验收通过。

六月基线的默认 `profiles.yml` 含固定密码，已改为 `__SET_FROM_SITE_ENV__` 占位值。服务器已有的现场 profile 保留，不用模板覆盖。六月生成的 dbt 调度任务直接挂载该文件，因此不改为依赖任务未传入的容器环境变量。

仅首次安装、模板尚未配置时，在部署目录执行以下命令，从现场 `.env` 生成 profile；文件设为 600。发现现有密码已配置则保留文件。不要把生成后的文件提交 Git 或加入可分享交付包。

```bash
cd /data/dts-stack
/opt/dcenv/bin/python - <<'PY_PROFILE'
from pathlib import Path
import os
import yaml

env = dict(line.split('=', 1) for line in Path('.env').read_text().splitlines()
           if '=' in line and not line.startswith('#'))
path = Path('services/dts-dbt/profiles/profiles.yml')
profile = yaml.safe_load(path.read_text())
output = profile['dts']['outputs']['dev']
if output.get('password') == '__SET_FROM_SITE_ENV__':
    output.update(host=env['PG_HOST'], port=int(env['PG_PORT']),
                  user=env['PG_USER_BIADMIN'], dbname=env['PG_DB_BIADMIN'],
                  password=env['PG_PWD_BIADMIN'])
    os.chmod(str(path), 0o600)
    path.write_text(yaml.safe_dump(profile, sort_keys=False))
    print('dbt profile configured from site environment')
else:
    print('existing dbt profile preserved')
PY_PROFILE
```

## 完整包与现场增量包

完整联调包文件名为 `2.2.3-06patch.1-full-arm64.tar.gz`，存放在服务器 `/opt/dts/builds/legacy-dist/`。使用正式 `builds/dts-build.sh --pack --no-images` 生成配置，组合正式构建/导出的 18 个 ARM64 镜像；补齐 `images/`、`dts-stack/`、`misc/` 格式的版本、镜像、回退边界和校验清单。保留 dbt 项目、宏、profiles、Airflow 插件和运行脚本；此空环境没有实际业务模型或 DAG。

完整包完成与否以 `/root/dts-full-deploy-20260915/full-package-verification.json` 为准，包含最终源码 SHA、包 SHA-256、镜像数量、包内逐文件校验结果和运行镜像一致性。校验旁文件为同名 `.tar.gz.sha256`。包内不放运行 `.env`、现场密钥、数据库备份或浏览器会话文件；它不能代替服务器运行配置备份。

现场增量包 `2.2.3-06patch.1-arm64.tar.gz` 保持原样，只含 admin 修复镜像，SHA-256 为 `60b72f0c7d810191b96d9a5d2eaf9cf0eb294ae7db550b7666a9134d77eb8f74`。已有约 8,000 条人员历史的现场应按 [现场增量升级要求](README.md#现场增量升级) 操作，不得用完整联调环境的 `.env`、数据库或证书覆盖现场。
