# 1120 接入镜像选择、离线启动与集成设置修复

正式构建源码为 `73d73f782691fef3c97e4aa4708b67d87f5deaac`，分支为 `v2.2.4`。

## 鲲鹏交付

84.99 的干净工作区通过 fast-forward 同步后，用下列入口正式构建。

```sh
DTS_BUILD_EXPECTED_SHA=73d73f782691fef3c97e4aa4708b67d87f5deaac \
  bash builds/dts-build.sh --legacy --image dts-ingestion dts-admin dts-admin-webapp \
  --opmanager-output /var/tmp/dts-release/addax-settings-73d73f782
```

包名为 `dts-opmanager-upgrade-20261120-195950.tar.gz`，SHA-256 为 `1bb634bb960a6146fea7642bb8a5eb34aee8bd87acc9f914d860b17db33b8feb`。三份镜像的正式 tag、完整镜像 ID、归档校验和与源码版本见同目录的 [ARM64 构建清单](arm64-release-manifest.json)。

算子位于包内 `dts-stack/services/dts-airflow/extra/dts_runtime/ingestion_operator.py`，SHA-256 为 `da4e3815cf03c0f50dc76d13498b81195833c0580e107ee46476bd1ec9d799e6`。Addax 复用 1120 已验收的 `dts-addax:6.3.0`，镜像 ID 为 `sha256:68af44123cf3c2a788afa9c9a7ef8e8f9910a69dac4f32838c42672b5dda3d52`，源码 `fd3523ea62acabf4ef0e6186f6c37808270825a8`。旧基线若缺该镜像，需使用同一批次的正式 Addax 归档。

1120 构建前的回滚镜像 ID 如下。原 1120 交付包内有对应归档。

| 镜像 | 旧镜像 ID |
|---|---|
| dts-ingestion:1.0.0 | `sha256:02653148b615281b948cc525c742b7cbb9c8652f5012595b772e88701d0cf97c` |
| dts-admin:1.0.0 | `sha256:a26c219fbc8233279daf9cbb83031062e8c3a125773457d484cd22b8b6336623` |
| dts-admin-webapp:1.0.0 | `sha256:b97a7275d2ea75f10b31a3d707303bdf44f2b85b56759ac8d15864bda58d9a89` |

## 验证范围

- 接入和管理服务 49 项定向测试通过，涵盖历史配置覆盖、有效镜像回读、受限的服务身份、拒绝保存与运行回执。
- 22 项算子测试通过。在本机使用 Docker provider 3.12.2 和禁网容器，以替代的 Docker 客户端验证实际 provider 启动分支使用已绑定的 ID，镜像查询与下载方法调用均为零。
- 管理前端生产构建通过。Playwright 验证单排五个服务页签、只读镜像、配置保存与连接测试。实际 Chromium 95 以模拟接口验证生产页面，在 1366×768 和 390×844 窗口可打开 Addax 设置。
- 模拟 1107 旧配置，使用正式 lite 升级入口和真实 Compose 渲染检查 plan、apply、重复 apply 与 rollback。仅 apply 生成 `DTS_ADMIN_TO_INGESTION_TOKEN`，两个服务得到同一现场值，重复 apply 保留原值，rollback 恢复原始 Compose 和环境文件。
- 独立历史脚本 `tests/test_dts_upgrade_lite.sh` 在检查 `bin/existing-tool.sh` 保留旧内容时退出。对照 `c9488dcb9` 同样在该断言退出。
- 本批次完成 ARM64 构建与打包。25.38 和生产现场的部署、新任务入库及登录后的真实页面验收尚待部署授权。

## 发布核对

通过正式升级包携带的 lite 升级入口执行计划，指定包内 `dts-stack`、`images`、`misc`。在应用计划前确认现场标识、已有 Addax 镜像 ID、所选服务与回滚依据。升级会配置管理端到接入服务的专用凭据，并在启动后核对接入容器的 Addax 镜像版本和镜像契约。

验收时用系统管理员访问集成设置，确认 Addax 的运行镜像取自部署并以只读方式展示。保留已有接入配置，新发起文件接入，核对清单、绑定的镜像 ID、目标行数及字段值，最后验证该次任务可以正常结束和清理。
