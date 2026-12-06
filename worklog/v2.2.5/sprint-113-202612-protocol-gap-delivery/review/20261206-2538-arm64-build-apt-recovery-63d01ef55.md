# 25.38 ARM64 镜像构建恢复记录

2026-12-06（CST），`116.204.25.38:/opt/s10-stack/v2.2.5`，分支 `v2.2.5`，源码 `63d01ef5540994fa8bf0fee027212065d1031d3e`。正式构建前执行了 `git fetch origin` 与 `git merge --ff-only origin/v2.2.5`，并核对提交与干净工作区。

## 故障复核

主机为 ARM64，Docker Engine `18.09.0`、API `1.39`、libseccomp `2.4.1`、内核 `4.19.90-17.5.ky10.aarch64`。构建盘有 201 GB 可用，inode 使用率 4%。找到与报错时间、退出码一致的失败容器 `a2f628ad6464`。

在同一个 `maven:3.9.9-eclipse-temurin-21` 基础镜像（`fb6d3f2d70fd`、Ubuntu 24.04.2）内，用带 `Signed-By` 的阿里云 Ubuntu Ports `noble/main` 源进行对照。

| 容器 seccomp | 结果 |
| --- | --- |
| Docker 默认配置（`Seccomp: 2`） | 签名验证失败，同时出现 `APT::Update::Post-Invoke` 报错，退出 100。 |
| 临时诊断容器放宽配置（`Seccomp: 0`） | 同一源通过签名验证、下载 `arm64` 索引，退出 0。 |

问题来自旧 Docker 的默认 seccomp 与该基础镜像的兼容性。原 Dockerfile 的 `apt-get update || true` 让构建继续安装软件包，随后 dpkg 的清理钩子失败并使构建退出。对照诊断容器已自动移除。

## 正式恢复

采用仓库正式 `--legacy` 入口。三个 Java 镜像由正式脚本先通过现有 ARM64 Maven 容器路径编译，再使用各自的 `Dockerfile.offline`。第一轮已经通过 35 项预检并构建 `dts-admin`，随后在 Web 镜像缺少 `alpine:3.24.4` 时访问 Docker Hub 超时。日志为 `/var/tmp/dts-apt-recovery-20261206105352-63d01ef55.log`。

通过已可达的 DaoCloud 镜像代理，按 Docker 官方记录的 Linux ARM64/v8 清单摘要 `sha256:1829893486be257df5049ab3b7fc95afbd0fc09d89803cbc580bda1ba5386b29` 拉取该第三方基础镜像。校验实际 ID 为 `sha256:abbc135a7d3909a5eb6a56aac4c769cf15be025e3c9e226b8660f2b2b378158b` 后，将其预置在 Dockerfile 所用的 `alpine:3.24.4` 引用上。 [Docker 官方镜像的 ARM64 清单](https://github.com/docker-library/repo-info/blob/master/repos/alpine/remote/3.24.4.md#alpine3244---linux-arm64-variant-v8)

```bash
./builds/dts-build.sh --image dts-admin dts-platform dts-ingestion --legacy
./builds/dts-build.sh --image dts-admin-webapp dts-platform-webapp --legacy
```

日志为 `/var/tmp/dts-apt-backends-20261206105606-63d01ef55.log` 和 `/var/tmp/dts-apt-web-20261206105643-63d01ef55.log`。

两个批次各通过 35 项预检，正式构建退出码均为 0。Web 镜像访问 Alpine CDN 时遇到 DNS 错误，Dockerfile 已有的阿里云 Alpine 软件包源回退生效。两个最终镜像均在无网络的一次性容器中确认 Nginx 为 `1.30.8`。

## 镜像与归档

归档目录为 `/opt/s10-stack/v2.2.5/builds/legacy-dist`。已核对后端清单 `build-manifest-20261206105606.conf` 与 Web 清单 `build-manifest-20261206105643.conf`。五个镜像均为 `linux/arm64`，标签与 `imgversion.conf` 一致，镜像修订标签与上述源码 SHA 一致，归档中的镜像 ID 与构建产物一致。

| 镜像标签 | 镜像 ID（SHA-256） | 归档文件 | 文件 SHA-256 |
| --- | --- | --- | --- |
| `dts-admin:1.0.0` | `f9c92ace1bff3ed6a43d4823c81582ae8e5292b6d5cb6e81c81191c3125bbd08` | `dts-admin_1.0.0-20261206105606.tar` | `526094b596d4ed507ee5169e4984d43f763c0f5abaa37747a0ebeb4b6a119ba2` |
| `dts-platform:1.0.0` | `44b87c0dbca125971aff091d102fefe08547dc9aeed99be76d9a304ca787e220` | `dts-platform_1.0.0-20261206105606.tar` | `c5f625b7b502f77d848b6ee275ba368df37fb1329076d5f612a2467e8dfe02b2` |
| `dts-ingestion:1.0.0` | `49bcdb1a08add4f5f67eb42644ee6a185a6dc6fd300572e6dddc7f5664ae7fee` | `dts-ingestion_1.0.0-20261206105606.tar` | `004d27ad8693621bcc55bb38e157b614c1379ec07afd48a7644bbdf0ea245153` |
| `dts-admin-webapp:1.0.0` | `e7bdd5b29c0ca9b78e70cad9c528ae8ebfbca2fed0c75d81b68b336c1d359146` | `dts-admin-webapp_1.0.0-20261206105643.tar` | `69fed8485d672f5a1edb918f0217b074c556ae11e239fb102bcbdef1c2961561` |
| `dts-platform-webapp:1.0.0` | `07b4bd4f85e87b76c983cc095117be790bc85cc359c61ec0f34d77471c4ecd25` | `dts-platform-webapp_1.0.0-20261206105643.tar` | `85d9bbea25da26f078d70709686b425ffead87ca31d7cb416dcc05fa4efc16a5` |

上一批 `409761173` 对应的五个镜像 ID 均仍可查。新平台 legacy 镜像已确认没有 `python3`，脚本工坊的 Python 子进程模式需要含 Python 的运行环境。本次范围为正式构建、镜像归档和镜像内版本检查，交付包组装、容器部署与真实页面验收均未执行。
