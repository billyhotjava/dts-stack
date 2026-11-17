# F2 修复正式ARM64交付核验

代码提交：`f59b361b38b4512edaf3b63a546c6863561e274e`。84.99 `/opt/prod/s10/v2.2.4` 在干净 `v2.2.4` 工作区fetch并快进到同一SHA后构建，架构为linux/arm64。后续报告归档提交不改变这份生产源码。

正式入口：

```bash
DTS_BUILD_EXPECTED_SHA=f59b361b38b4512edaf3b63a546c6863561e274e DTS_BUILD_TIMESTAMP=20261117185635 \
bash builds/dts-build.sh --legacy --image dts-platform dts-ingestion dts-platform-webapp --opmanager-package
```

31项仓库契约检查通过。没有覆盖版本配置、增加临时标签、跳过契约、清理镜像或修改部署目录。镜像的tag、完整ID、架构、源码标签以及包内归档均已核对。

| 正式标签 | image ID |
| --- | --- |
| dts-platform:1.0.0 | `sha256:450e8cd6d185e935e5fccfdd385b47e9b114bc655b3ded2416a4f29a4b0241b3` |
| dts-ingestion:1.0.0 | `sha256:145647776a7fc252b80d7adb6544a597b8c8872dfdbe2fdaa420d9377a449314` |
| dts-platform-webapp:1.0.0 | `sha256:fc685f595e75003b96b7464d1af921bd649d92922da8007d10d05647a9b148ef` |

三个镜像的源码标签均为上述完整SHA。正式JAR字节码同时验证：公开facts路由、history-sync客户端、新结构指纹的显式text转换、自动重试API类型筛选、公式缓存类型读取已存在于产物中。不是仅检查源码。

## 升级包

84.99上的文件：

`/opt/prod/s10/v2.2.4/builds/opmanager-legacy-dist/dts-opmanager-upgrade-20261117-185635.tar.gz`

- 大小：1043247435字节（约995MiB）。
- SHA256：`835f9a31ce436538c8df05f48068a274e4ce279b99cda08898860b3ecc64a3e8`。
- 三个包内镜像tar与构建目录正式导出的文件逐一比较SHA256，全部相同。
- 包内 `dts-stack/imgversion.conf` 与本次已提交源码版本文件逐字节核对；选中三个标签与部署 `.env`、部署版本文件及实际Compose完整解析结果一致。

原始身份、清单、归档摘要、包内目录和字节码检查：[verification.json](evidence/s109-f2-arm64-verification.json)。构建前快照：[start.json](evidence/s109-f2-arm64-start.json)。

## 待确认的部署范围

本轮尚未升级。构建前后三个应用容器的image ID、源码标签和启动时间完全相同，仍为旧版本：platform为86537f6b6，ingestion为bd0ade128，webapp为225832c19。新镜像已改变对应正式tag的指向，因此必须按本报告ID区别新旧构建，保留旧image ID作为回退依据，不能把同名tag当作旧镜像。

建议经确认后，从本次正式包使用部署目录现有 `docker-compose.legacy.yml`、原项目名 `dts-stack` 更新 `dts-platform`、`dts-ingestion`、`dts-platform-webapp` 三个应用；重建前再次核对实际镜像ID与进行中的任务。此轮没有部署目录运行脚本或接入迁移变化，无需复制源码、修改JAR、重跑init或清理数据。已有Sprint111提交在平台JAR内新增一个dataservice入站令牌配置项，默认空值；它来自已提交基线，记录于核验JSON，不是本轮新增的授权或部署配置覆盖。

更新后用新的隔离任务复验原QA-01～04/06：编辑策略的实际保存与固定配置、真实Airflow/Addax同水位迟提交和重复执行、Excel首批/覆盖/追加/原行追溯、事实读取与503失败语义、公式缓存。受影响的旧增量任务需重新编辑并确认策略，不能认为部署代码会自动补回丢失的配置。历史任务61的重复数据仍保留，不擅自修复旧数据/检查点。API真实分页仍需符合现有URL治理的合成源。

[AGENTS.md](../../../../../../AGENTS.md)要求“部署、升级或重跑 init 前须经用户确认”。因此正式构建/交付核验PASS与容器部署/真实页面验收NOT_RUN分别记录；首轮52条用例的整体失败结论尚未被新部署复验替代。
