# F2 二次修复构建与部署记录（2026-10-24）

用户已明确授权在远程开发目录正式构建，并发布到部署目录。以下是本轮实际结果，不能与 2026-10-23 的首批验证混用。

## 源码与正式交付包

- 环境：116.204.84.99，linux/arm64；开发 `/opt/prod/s10/v2.2.3`，分支 `v2.2.3`。
- 修复提交：`cdd804cd6046aab63d3ba3b392017f899396ef71`，已 push；构建开始时工作区干净。GitNexus 不可用及替代影响证据见 [二次审查记录](20261024-f2-review-fixes.md)。
- 正式入口：`DTS_BUILD_EXPECTED_SHA=<修复提交> bash builds/dts-build.sh --image dts-analytics --legacy --opmanager-output <发布包>`。
- 所选镜像严格来自已提交根目录 `imgversion.conf`：`dts-analytics:1.0.0`。不添加任务或时间后缀，不重打标签。
- 正式构建执行合同检查与干净 Maven package；先前 Java 142 通过、1 跳过，脚本 207 通过、隔离 PG SQL 4 通过。正式构建默认跳过单测，不能另算单测执行。
- 新镜像：`sha256:a854b6797b3e121e7a2a690291234194f23290d62b644741489d11c2d35e03a2`；架构 arm64，源码标签与修复提交一致。
- 构建清单：`builds/legacy-dist/build-manifest-20261024012013.conf`。
- 发布目录：`/data/dts-releases/s107-f2-20261024-011905`；包含 `dts-opmanager-upgrade.tar.gz`、同提交的 `dts-upgrade-v3.tar.gz`、`SHA256SUMS`、解包后的发布清单及全部证据。两包内外校验通过。

## 部署与数据保留

- 目标 `/data/dts-stack`，项目 `dts-stack`，使用原 `docker-compose.legacy.yml`。
- 正式包只提供一个替换镜像；宿主机 analytics 运行文件本轮无变更，因此按正式离线发布手册的镜像更新方式，加载正式包后仅重建 `dts-analytics`。没有复制或覆盖部署目录文件，没有运行 init，没有重新执行旧建模数据清理。
- 部署命令：`docker-compose -p dts-stack -f docker-compose.legacy.yml up -d --no-deps --no-build --force-recreate dts-analytics`。
- 新容器：`296ed76dc2332e228b51a4809a74814261f08a7ca8e6c996906d73a9a044521f`，实际 Image ID 与发布清单一致，健康状态 healthy，`/api/health` 返回成功。
- `.env`、Compose、部署版本文件 SHA256 保持相同；其他所有运行及停止容器的 ID、镜像引用相同。
- 大屏内容/版本/授权、admin 用户及角色、Keycloak、analytics 依赖清单前后相同。其他服务未冻结，清单明确为在线诊断证据，不冒充全库停写快照。
- 备份：旧 analytics 镜像归档、现场配置归档、`dts_analytics` 一致性逻辑备份；没有改动 PGDATA。
- 已实测从旧归档恢复同一标签及旧 Image ID，再重新加载正式新包；整个应用回退未演练，仍为 GAP。具体回退命令见发布目录 `RELEASE-RESULT.md`。

## 验收结果

| 阶段 | 结果 | 实际证据 |
|---|---|---|
| 源码与测试 | PASS_WITH_GAP | Java 142 通过、1 条依赖独立 PG 配置跳过；脚本 207 通过；隔离 PG SQL 4 通过 |
| 正式构建/交付包 | PASS | 同提交清单、镜像 ID/架构/源码标签、内外 SHA256 |
| 容器与 API | PASS | analytics healthy；8 个大屏全部通过平台密级守卫；新 v3 快照检查及 diagnose 成功 |
| 真实页面 | PARTIAL | Chrome 154 的 xiezm 登录成功，大屏列表 HTTP 200、返回 0 条，无 JS 异常；预览尚未验收 |

8 个大屏继续沿用 06patch 原密级；2368 个平台对象无可信旧密级而保留 BLOCKED 提示，两者都是预期 WARN。没有本轮新增密级阻断。

Chrome 使用用户已提供的 xiezm 账号，当前角色含 `ROLE_INST_DATA_OWNER`、业务权限 `portal.view`，大屏列表返回空数组。原大屏创建者为 gaoxin（既有复现事实），该账号的查看授权仍需核对；本轮未授予角色、未改大屏授权或密级以制造通过。需用有权限的原创建者账号继续做预览、数据查询与组件显示验收，不将此项写为通过。截图和 HTTP 结果见发布目录 `evidence/chrome-screen-list.png`、`browser-result.json`。

发布过程和检查明细：发布目录 `RELEASE-RESULT.md`、`build.log`、`evidence/`。本记录只追加交付证据，未再改变应用源码，不需要把文档提交 SHA 冒充镜像源码 SHA。

**后续 gaoxin 验收已执行**：不再是缺少创建者凭据；实际结果为 6 屏可见，其中 2 屏数据请求全成功、4 屏存在数据/参数问题；2 屏受人员密级限制，完整数据验收仍未通过。以 [逐屏记录](20261024-f2-gaoxin-browser-verification.md) 为准。
