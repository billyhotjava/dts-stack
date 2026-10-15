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

第一轮修复修改了 `DbtModelPackageConverter.reachableSourceRefs` 和 `ModelPackageCanonicalProjector.project`；下述真实页面复测发现了尚未解除的数据域限制。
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


## 未绑定数据域回归修复（2026-10-16）

### 结论与复现

根因是程序仍存在强制绑定逻辑及数据库 CHECK 约束，ZIP 不是损坏包。上述原始 ZIP 的 CRC 和 SHA-256 验证通过，未修改包内容或 integer 等字段类型。
包内仍有旧版 `domainCode` 提示（包括 `FINANCE`、`Domain_Prj`、`MATERIAL_SUPPLY`、`QUALITY`、`PRODUCT_TECH`），这些提示允许保留，但不能作为草稿导入的强制前置条件。
真实 Chrome 在上一版 `37dc896a1` 部署后上传原包，检查成功且识别 67 个可导入模型；未选数据域时“生成预览”被前端强制映射校验禁用。仅选择数据集市仍被禁用，未发起应用，也未写入这些模型。
原始 ZIP 与测试时在内存中移除 manifest/YAML 数据域属性的变体均复现后端限制，因此不能靠修改 ZIP 解决程序残留的强制绑定。

### 修复范围

- 数据域映射变为可选；未命中已确认、可用数据域的旧提示不阻断。显式选择的不存在、歧义或未确认数据域继续拒绝。
- SOURCE、FACT、SUMMARY、APPLICATION、DIMENSION 可在授权数仓规划中创建未绑定草稿；读取、引用及编辑仍受规划权限和租户边界控制。
- 未绑定的 DBT_MANAGED 维度草稿暂缓引用可复用维度定义，包内定义蓝图保留在冻结载荷；重新导入并选择数据域后可补齐可见的当前定义，已有定义引用禁止被重新导入替换。
- 规范投影保留 WARNING 严重级别，非阻断提示不会清空预览校验和。可导入模型的 SQL、ODS 和自定义物化说明不再误标成导入错误，真正的技术转换失败继续阻断。
- 确认页补齐 SOURCE/ODS 选项。由仓库 Biome 格式化触及的前端文件，未新增 CSS 或 Chrome 95 不支持的 API。
- 增量 Liquibase `20261016_01_model_spec_unbound_draft.xml` 只调整模型头表两个 CHECK，保留存量内容及维度定义台账。分两阶段添加 `NOT VALID` 和验证，设置 3 秒锁等待、30 秒语句超时。

本轮按导入和草稿允许不绑定处理；发布完整性校验维持现有规则。尚未增加不绑定数据域直接发布的能力。

### 验证与交付

RED 检查点为 `9e434edb4`、`0ccf137c7`、`b5bd996d1`、`df2ad0942`，分别记录真实 ZIP / 前端强制映射、未绑定维度应用、实际 PostgreSQL CHECK 以及报告 / 交互草稿 / 补定义接口问题。
针对补定义的新接口 RED 是预期的缺失接口编译错误；其余行为 RED 与测试工具环境失败分开保存。

- 后端回归 435 项，失败 0、错误 0、跳过 0；包含两种 ZIP 67 个模型的真实预览、规范投影、应用服务创建与校验和一致性。
- 前端逆向建模及相关服务 45 项用例通过；TypeScript 类型检查通过。
- PostgreSQL 17.4 隔离容器执行实际增量 Liquibase 的 3 项测试通过：五类未绑定草稿、非法发布/引用拒绝及安全回滚。没有连接或变更部署数据库。
- 旧报告测试引用的 PJM ZIP 已变成带 manifest 的 43 模型包，修正了过时的源码包断言，另加真正的技术错误阻断反例。
- 正式构建前核对 `v2.2.3` 已提交并推送的 SHA，暂存保全并逐文件核验其他用户改动，仅通过 `builds/dts-build.sh` 构建平台后端、前端和 ARM64 交付包。

本轮证据目录：`builds/offline/release-records/s10dc184-unbound-20261016012942/`，包含 RED/GREEN 日志、GitNexus 范围检查、覆盖率、ZIP 校验、正式构建与镜像 / 包校验记录。
正式包结果以该目录 `build-result.json`、`verification.json` 为准；本报告不提前宣称正式构建成功。

### 部署、验收与回退

本轮新版本尚未部署，真实页面尚未验收新代码。按 AGENTS.md 经用户确认后，备份部署数据库，只更新 `/data/dts-stack` 正式 Compose 管理的平台后端和前端；不重跑 init，不替换数据，不删除旧模型或镜像。
新版本启动时执行上述两项 CHECK 的增量迁移。随后通过 Chrome 使用原始 ZIP，刷新并重新上传，保留数据域/数据集市为空，生成新预览并验证 67 个草稿；再验证重导入、未绑定模型读取及已绑定模型兼容。

迁移向后扩展约束，但旧版程序仍不能正常处理未绑定草稿。存在未绑定草稿时 Liquibase 回滚明确报 `ROLLBACK_BLOCKED_UNBOUND_MODEL_DRAFTS`，保留数据；须先补齐归属和定义，或进行另行批准的数据恢复方案，不能盲目回退约束或删除草稿。
只有不存在不兼容草稿时才恢复旧约束并按已记录镜像回退程序。测试已演练拒绝回滚后数据完整，以及兼容数据下成功恢复原约束。
