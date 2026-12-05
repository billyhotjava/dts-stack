# S10DC-440 大屏授权后端部署记录

2026-12-05 23:36（北京时间），在 116.204.84.99 的部署目录 `/data/dts-stack` 使用现有 Compose 配置更新了 `dts-analytics`。构建使用已推送的 `v2.2.4` 提交 `814294b53b65d2a83cea8211843f192dc8a5c651`，包含修复提交 `a9b009007a9af7782b58b4f1bfdb7f4523fa9a40`。

| 交付项目 | 核验值 |
| --- | --- |
| 环境及镜像 | linux/arm64，`dts-analytics:1.0.0` |
| 构建批次 | `20261205233350` |
| 新镜像 ID | `sha256:741681b26a520ebd1c8148c2464e158d9833df7f07217242f5e63d70f21db9a0` |
| 镜像归档 SHA-256 | `b2f5e5c0e59892e908b8b8a085c395cc9ab59ef74e7a39bcec92a6cbf9ecc9ed` |
| 正式交付包 SHA-256 | `1e84fe4358bd797c10b16b7ec50da99002aa8c20cf2dd98c936023914ede5e58` |
| 旧镜像 ID | `sha256:37ff2bab0b83f9781505ccb34b08fea4fc60527f6872f1c719c4b5dd830f9340` |
| 旧镜像源码提交 | `edc853290859a4e633d9adf643ddf254578185bc` |
| 回滚归档 SHA-256 | `22ebf4fd58324eee3336846695401ed0404a55566a10a837ce84d48c886da800` |

构建使用 `builds/dts-build.sh --legacy --image dts-analytics`，按同一构建批次执行 `--pack --legacy`。构建前已核对干净工作区及远端分支。部署前确认发行清单只有该镜像，镜像标签与源码、部署目录的版本配置和 Compose 解析结果一致。交付包、清单及旧镜像备份位于 84.99 的 `/var/tmp/dts-release/s10dc440-backend-20261205233350/`。

部署后比对项目容器 ID，只有 `dts-analytics` 被替换。容器状态为 `healthy`，重启计数为 0。服务内 `GET /api/health` 返回 HTTP 200，服务及数据库检查均为 `UP`。已从运行容器的 `/app/app.jar` 核实 `ScreenResource.class` 包含 `SCREEN_MANAGER_GRANT_FORBIDDEN`。真实账号在大屏权限设置中的操作仍待页面验收。
