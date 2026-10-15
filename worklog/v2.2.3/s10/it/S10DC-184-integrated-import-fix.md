# S10DC-184：PJM 一体化 ZIP 导入修复

## 目标与输入

验收使用 `pjm-dbt-model-20261015-integrated.zip`，按移除旧导入后首次导入新包的旅程验证。
本次不改变 ZIP 内容、业务 SQL、字段类型或现场数据，不删除部署环境的模型。

- ZIP：`worklog/v2.2.3/s10/it/pjm/models/pjm-dbt-model-20261015-integrated.zip`
- SHA-256：`5ae55d02b55d558bd6c916c815d2f4742e60bdb4770eb742ee30696b9fb92bf2`
- 包内 90 个 dbt 模型，67 个可导入对象，其中新增 13 个 SOURCE/ODS；无外部 `source()`。

## 问题与修复

1. 解析器追溯依赖时只收集外部来源，导致 14 个 DWS、17 个 ADS 虽能沿依赖图到达包内 ODS，仍被判定为 `MISSING_SOURCE`。现在同时收集依赖图中显式声明为 SOURCE 的非技术模型，按 `DBT_MODEL` 记录，并保留原有外部来源检查。不会根据表名猜测来源，不把当前 ODS 自身作为来源，也不会放行只有未分类技术节点的无来源模型。
2. ODS 预览使用 `ODS`，保存时按既有分层管理逻辑转换为 `ODS_RAW`，引起模型校验和变化。现在在生成预览模型和校验和前使用 `ODS_RAW`，与保存行为一致。

生产修改限于 `DbtModelPackageConverter.reachableSourceRefs` 和 `ModelPackageCanonicalProjector.project`。
修复过程中恢复一个旧 PJM 测试样例的有效性：更新迁移到 `archi` 后的路径，并为五个旧样例模型补充现有格式要求的 `dimensionDefinition: null`；样例校验和不变，未放宽验证器。

## 源码验证

环境：远程鲲鹏 `116.204.84.99`，`/opt/prod/s10/v2.2.3`，分支 `v2.2.3`。
使用仓库 Maven reactor/POM 和既有 ARM64 Maven 3.9.9 / JDK 21 工具镜像，离线运行，不连接部署数据库。

- RED 检查点：`3b2c84904`。真实一体化 ZIP 的三个测试执行成功，两个测试按预期失败，确认 31 个来源误判和 13 个 ODS 的分层/校验和变化；无效来源反例通过。
- GREEN：相同三个测试全部通过。
- 相关回归：393 项，失败 0、错误 0、跳过 0，包含 ZIP 检查、包校验、来源分类、预览、应用、重导入、模型创建、来源预检及数仓分层。
- `git diff --check` 通过；提交前执行 GitNexus 影响分析及变更范围检查。

回归命令（仓库 `source/` 目录）：

```sh
mvn -o -B -pl dts-platform -am \
  '-Dtest=S10IntegratedArchiveImportTest,*ModelPackage*Test,*DbtModel*Test,ModelConversionClassifierTest,*ModelSpecImport*Test,ModelSpecContractTest,ModelSpecApplicationServiceTest,WarehouseLayerApplicationServiceTest,S10OdsArchiveFixtureTest,OdsStructurePackageImportTest' \
  -Dsurefire.failIfNoSpecifiedTests=false -Dspotless.skip=true test
```

远程日志：`/tmp/s10dc184-integrated-red.log`、`/tmp/s10dc184-integrated-green.log`、`/tmp/s10dc184-import-regression-green.log`。

## 交付与验收边界

源码验证完成后，从干净的已提交源码使用 `builds/dts-build.sh` 正式构建、打包。
构建记录、提交 SHA、镜像 ID、版本清单和包校验和写入 `builds/offline/release-records/`。

本报告不宣称容器部署、正式页面导入或全部模型构建成功。部署须按 AGENTS.md 经用户确认；部署后刷新页面，重新上传同一 ZIP、生成新预览，再验证 67 个模型的草稿导入与重导入，不沿用升级前的预览。
