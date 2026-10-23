# F2 本轮修复发布计划（2026-10-24）

用户已授权在远程开发目录正式构建，并部署到 `/data/dts-stack`。本轮以二次审查修复提交为构建基线，要求提交后工作区干净，构建使用 `DTS_BUILD_EXPECTED_SHA` 固定源码。

## 范围与兼容性

- 只构建、更新 `dts-analytics`；完整 tag 严格取根目录 `imgversion.conf` 的 `IMAGE_DTS_ANALYTICS`（当前 `dts-analytics:1.0.0`），目标为 linux/arm64。
- 使用 `builds/dts-build.sh --image dts-analytics --legacy --opmanager-output <正式包>`，镜像、部署文件、发布清单来自同一提交。
- 同提交的 `upgrade/v3/package.sh` 生成 v3 独立工具附件，在部署目录外解包使用，不覆盖部署目录文件。
- 本轮不增加或修改 Liquibase changeset，不更改数据库结构、跨服务 API、人员权限规则或其他应用镜像。
- 不从源码复制单个部署文件，不对容器打补丁。analytics 无本轮需要更新的宿主机运行文件，按正式离线手册的镜像发布方式从校验后的交付包加载镜像，再使用 `/data/dts-stack` 原 Compose 项目单独重建该服务。

## 发布顺序

1. 留存当前 analytics 镜像 ID、源码标签、容器配置、挂载、Compose 项目名；归档原镜像，备份 `.env`、版本文件和现场配置，记录 SHA256。证据及正式包置于 `/data/dts-releases/` 的本次独立目录，权限 700。
2. 提交并 push 源码，确认干净工作区；正式构建并核对镜像 tag、架构、镜像 ID、源码 SHA、构建清单、发布清单及包校验和。
3. 使用正式包和工具附件，核对部署 `.env`、imgversion.conf、Compose 的 analytics 镜像均一致。保留其他现场配置及服务。
4. 停止 analytics，备份 `dts_analytics`（在线 PG 的一致性逻辑备份）；采集大屏定义、版本、授权和用户清单。其他业务服务未冻结时，清单明确标为诊断用途。
5. 只从交付包加载 analytics 镜像，核对加载后 ID；在部署目录用原 `docker-compose -p dts-stack -f docker-compose.legacy.yml up -d --no-deps --no-build --force-recreate dts-analytics` 发布，等待健康。
6. 检查新容器镜像 ID、版本标签、启动日志、密级迁移及大屏守卫，比较原大屏内容和用户清单。没有执行真实浏览器操作则页面验收标 NOT_RUN，不以健康状态代替。

## 回滚

发布前 analytics 镜像：`sha256:3e3249453756be38d101663f5dcc64c413070f7f4a6a6b45e51a4dae7fafa379`，源码标签 `df00792f83830063b7d7e12baef9f5229c4cead0`；以发布时重新核对记录为准。

回滚使用本次证据目录保存的 `analytics-before.tar`：先停止 analytics，`docker load -i <归档>`，确认 `dts-analytics:1.0.0` 指回原 ID，再用原 Compose 命令只重建 analytics。当前数据库结构兼容，默认不恢复数据库，以免覆盖发布后的正常数据；大屏内容异常时先保留证据，再使用一致性逻辑备份选择性恢复。本轮不清理镜像或卷。

回滚尚未实际演练，发布前标 **GAP**；只有在本次发布记录中有实测结果才可标 PASS。源码/测试、正式交付包、容器部署、真实页面验收四阶段分别记录，执行证据保留在本次发布目录。
