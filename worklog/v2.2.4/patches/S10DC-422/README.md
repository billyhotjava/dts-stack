# S10DC-422 离线文件接入中文搜索

[Jira 缺陷](https://jira.yuzhicloud.com/browse/S10DC-422)

## 源码和测试

平台转发任务列表的查询参数时按 UTF-8 编码，保留字面特殊字符和重复排序。客户端、代理接口和权限筛选共 110 项本地测试通过。84.99 的源码目录以干净工作区快进到 `1cd57ea8b9251f4a13f14e6a1b6542af1669e5d5` 后构建。

## ARM64 构建和交付包

在 84.99 通过 `builds/dts-build.sh --image dts-platform --legacy --no-cache --opmanager-output` 生成单镜像交付包。已核对正式版本配置、构建清单、发布清单、包文件和镜像归档校验和。

| 项目 | 记录 |
| --- | --- |
| 84.99 交付目录 | `/opt/prod/s10/s10dc-422-1cd57ea8b.T04LwX` |
| 构建源码 | `1cd57ea8b9251f4a13f14e6a1b6542af1669e5d5` |
| 镜像标签 | `dts-platform:1.0.0` |
| 镜像架构 | `linux/arm64` |
| 新镜像 ID | `sha256:97c67a1a7cf5836837cf7ae27218703c7b2a5f088bf083827417bb29a354322f` |
| 镜像归档 | `dts-platform_1.0.0-20261126111629.tar` |
| 镜像归档 SHA-256 | `7dfb3118a087079961efbdb43e4ba4b5a9e0b79b622feaf321394d866fbe8979` |
| 交付包 | `dts-opmanager-s10dc422.tar.gz` |
| 交付包 SHA-256 | `ce584a9f066721f264524d768db427954fe8c93ca1d84adc996ab61ac160f384` |

## 容器部署验证

在 `/data/dts-stack` 从交付包装载平台镜像，通过 `dts-stack` 项目的 `docker-compose.legacy.yml` 定向重建 `dts-platform`。其他项目容器 ID 前后相同。

- 在 `2026-11-26T03:20:28Z` 核对 `dts-stack_dts-platform_1` 实际镜像 ID 与发布清单一致。
- 容器内 `/management/health` 返回 `UP`，`bi.test.yuzhicloud.com` 入口返回 HTTP 200。
- 旧镜像归档 `dts-platform-before.tar` 已保存并通过 SHA-256 校验。旧镜像 ID 为 `sha256:4daf922b074a4e3d2f54b16b615c4b5ad0c670a3aedf619f92ee361bff6da0cc`，源码为 `bed3506f4f05b4ad1a83b6747d32c946dfcb459a`，归档 SHA-256 为 `f4cf7c8929de0519d1818e63827293cac712d2dc139edeb6cc9210796e6be148`。需要回退时从同一交付目录校验并装载该归档，再通过现有 Compose 定向重建平台服务。本次部署后未执行回退。

## 页面验收

待提单人登录试用环境，在离线文件接入页搜索 `不合格`，并核对命中、无命中及清空关键词后的列表状态。[离线文件接入](https://bi.test.yuzhicloud.com/#/foundation/data-sources/files)
