# F3 ARM64正式构建与部署前状态

日期：2026-11-17。本 session 的F3产品编码提交`4848f4578d54840665df86502a3a91b1ec66a12a`和打包夹具修正`b2c70a9667dd3c1f07953daeee7c44ab607185d1`均已推送。84.99 `/opt/prod/s10/v2.2.4` 干净 `v2.2.4` 工作区按后一SHA正式构建。本机受测产品代码与正式构建的source/services/builds/bin及版本配置对象一致，见[源码等价证据](source-equivalence.json)。

本机测试及140项平台基线失败见[统一验证](../implementation-closeout-20261117/README.md)。代码清单补齐不表示全量PASS或Feature验收完成。当前57项Task均IN_PROGRESS，0 DRAFT、0 DONE。

## 同SHA正式镜像

| 正式标签 | 镜像ID前缀 | 架构 |
| --- | --- | --- |
| `dts-admin:1.0.0` | `0f88423e059b` | arm64 |
| `dts-ingestion:1.0.0` | `1b67f685ab91` | arm64 |
| `dts-platform:1.0.0` | `dd77882c9155` | arm64 |
| `dts-platform-webapp:1.0.0` | `f33206e5955e` | arm64 |
| `dts-dbt:1.10.0` | `852912c73bf0` | arm64 |
| `dts-airflow-om:2.9.3-om` | `fefa47ac2f60` | arm64 |

6项标签均逐字匹配已提交imgversion.conf，镜像revision均为`b2c70a9667dd3c1f07953daeee7c44ab607185d1`。完整ID、源码SHA、配置摘要和正式清单见[images.json](images.json)。platform JAR内平台宏与canonical源码逐字节一致；平台/业务宏仍按原所有权分离。

构建入口先完成F3四项，再将测试栈待发布的admin、ingestion依赖统一到同SHA；没有修改F2业务源码，其模块及common/pom与原F2构建相同，见[依赖源码等价证据](dependency-source-equivalence.json)。F2功能验收由其session另行记录，本记录不代替F2验收。

```sh
DTS_BUILD_EXPECTED_SHA=b2c70a9667dd3c1f07953daeee7c44ab607185d1 bash builds/dts-build.sh --legacy --image dts-platform dts-platform-webapp dts-dbt dts-airflow-om
DTS_BUILD_EXPECTED_SHA=b2c70a9667dd3c1f07953daeee7c44ab607185d1 bash builds/dts-build.sh --legacy --image dts-admin dts-ingestion --no-save
DTS_BUILD_EXPECTED_SHA=b2c70a9667dd3c1f07953daeee7c44ab607185d1 PREBUILD_JARS=0 ENABLE_MAVEN_BUILD=false bash builds/dts-build.sh --legacy --image dts-admin dts-ingestion dts-platform dts-platform-webapp dts-dbt dts-airflow-om --no-save
```

最后一条沿用正式入口提供的prebuilt校验路径。三个JAR已由本次正式Maven入口构建，复制前后SHA256一致并被正式入口校验来源、模块和测试编译身份；未使用旧SHA JAR或未提交代码。31项本机交付契约通过，见[contracts.log](contracts.log)，远程正式入口亦强制运行该集合。

## 交付包和只读升级预览

当前可用运行文件包：84.99上的`/tmp/f3-runtime-b2c70a966.tar.gz`，101583376字节，SHA256 `38d345b60b6f55a2766f0d2dd1fa8de0b1c80d302cfc73bcbb584aa58365f904`。不含镜像归档，6项同SHA镜像已预加载；它用于本次84.99功能测试准备，不是全产品离线首装包。包及release-manifest见[runtime-package.json](runtime-package.json)。

```sh
DTS_BUILD_EXPECTED_SHA=b2c70a9667dd3c1f07953daeee7c44ab607185d1 DTS_BUILD_TIMESTAMP=20261117060609 bash builds/dts-build.sh --pack --legacy --no-images --output /tmp/f3-runtime-b2c70a966.tar.gz
```

包内运行脚本、平台宏、Airflow工厂、版本配置与源码逐字节一致，vendored dbt依赖全量通过固定lock校验。只读升级预览为`/tmp/f3-runtime-upgrade-plan-b2c70a966/report.html`，运行文件校验通过、PG主版本兼容17→17，风险清单0行；预加载镜像逐项另外核对，不把“未含镜像归档”说成包内镜像校验通过。完整摘要、原/现8个容器ID和未部署状态见[upgrade-preview.json](upgrade-preview.json)。

八个相关运行容器仍为原镜像；dataservice、admin-webapp、analytics的标签亦与现有运行镜像一致，见[未更新服务检查](unselected-runtime-images.json)。预览不代表实际迁移、数据备份、回退演练或业务验收已通过。升级会停止并重启测试栈，包括持久化服务；只有所列6项DTS服务镜像发生更新，其他角色/域名/业务配置按正式升级策略保留。

本轮先成功导出并校验F3四镜像包（[历史镜像记录](images-f3.json)、[历史包记录](package-f3.json)、[历史升级预览](upgrade-preview-f3.json)），随后统一六项导出被正式磁盘预算阻止。仅清理本轮将被统一包替代的临时tar、解压副本与已复制的生成目录，见[清理范围](owned-artifact-cleanup.json)；没有删除Docker镜像或现场数据。历史四项包及其解压路径已清理，不能作为当前可用交付路径。

当前采用正式支持的预加载镜像加`--no-images`运行文件包。完整六项镜像归档与全产品离线首装包为NOT_RUN，不将运行文件包说成完整离线交付。

## 未完成的验证与部署边界

- 容器升级、重启、init：NOT_RUN；真实API/数据库/dbt/Airflow整链和登录后的完整页面验收：NOT_RUN。
- 平台全量140项基线失败仍未消除。真实规模、并发、完整现场迁移与回退演练仍无PASS证据。
- 测试栈全栈重建会同时更新已待发布的admin、ingestion及F3四项服务，因此已将6项统一到同SHA；它不是仅替换一个前端。部署须按正式流程先备份配置/数据库，保留业务数据及原镜像引用，再进入F3功能测试。

仓库[AGENTS.md](../../../../../../AGENTS.md)要求：“部署、升级或重跑 init 前须经用户确认”。本轮只准备正式产物和只读预览，未执行apply。只有用户确认后才允许更新84.99 `/data/dts-stack`；不在25.38现场基线操作，不把旧运行实例视为新代码验收通过。

备份空间只读观察：PG数据目录约5.6GiB，当前可用空间约51.5GiB，见[空间观察](backup-space.json)。尚未复制数据库文件或演练恢复；不能把空间充足当成备份已完成。
