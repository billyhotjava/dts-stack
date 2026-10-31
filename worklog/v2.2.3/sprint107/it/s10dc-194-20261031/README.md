# S10DC-194：旧 ODS 表导致模型批量构建失败

问题单：[S10DC-194](https://jira.yuzhicloud.com/browse/S10DC-194)。
执行时间：2026-10-31；远程开发目录：116.204.84.99:/opt/prod/s10/v2.2.3，分支 v2.2.3。
复现测试提交：b146cf7d32c684435e91704d2e19d078fed74b4a。

## 根因与修复范围

截图中的首个实际错误是 ODS 构建的 MODEL_SCHEMA_STRUCTURE_MISMATCH: _dts_source_system；
后续模型的 SKIPPED_DEPENDENCY_FAILED 是上游失败的结果。

只读查询确认 biadmin 中 ods_quality_measure_v2、ods_project_subject_domain_v2 等旧表的技术字符串字段为
varchar(500)，当前模型分别声明 varchar(200)、varchar(300)、varchar(128)、varchar(64) 等。
原 dts_schema_only 宏使用类型和长度完全相等的判断，将容量更大的旧字段误判为结构不符。
平台构建后的关系校验已接受 PostgreSQL 字符类型，无须改动该校验器。

修复仅在 dts_ods_landing=true 且显式复用已有表时，对八个已知技术字符串字段允许：
实际 varchar 容量不小于声明容量，或实际类型为 text / 无长度限制的 varchar。
业务字段、非 ODS 模型、未知技术字段仍精确检查；容量不足、错误类型、可空性、
字段数量、主键、自增和已有默认值规则不放宽。不执行 ALTER、删除或数据重写。

运行宏的新旧版本分别登记 SHA256；旧 ZIP 中已审核的宏仍识别为平台依赖，由运行环境宏执行，
不允许包内宏覆盖运行环境。新包生成时复制当前仓库宏，保留严格的宏一致性检查。
本次未修改任何已交付 ZIP，也未改动模型业务字段。

## 验证结果

| 验证 | 结果与边界 |
|---|---|
| 真实 dbt/PostgreSQL 复现 | 修复前十种可兼容技术字段失败、下游跳过，见 red-result.json |
| 真实 dbt/PostgreSQL 回归 | 19 个场景全部符合预期；容量不足、业务字段不一致、非 ODS、类型及可空性错误仍拒绝；源表数据和定义逐项比对未变，见 green-result.json |
| Java 回归 | 75 项，0 失败/错误/跳过；覆盖运行宏新旧版本、篡改拒绝、独立构建工程、模型构建及运行文件核验 |
| 接入建表定义测试 | FileOdsContractTest：5 项通过，生成供包工厂测试使用的字段定义 |
| 模型包工厂回归 | test_platform_macros.py：2 项通过；其中生成入口覆盖 PJM/EQP/finance/patent 四类工程；宏篡改、同名覆盖、外部依赖仍拒绝 |

dbt 回归中 dbtExit=1 是故意安排的七类非法模型被拒绝；测试脚本逐项断言预期，
整体成功条件为 failures 为空，不能只看 dbt 进程退出码。
测试在无外网、无宿主业务库连接的临时 PostgreSQL 17.6 容器运行，完成后删除该测试容器。
使用现有正式标签 dts-dbt:1.10.0，镜像 ID 为
sha256:7cfbc3e1b190e11a8897ee7e8bfbca0bba78cf0c252ae806e917c08fa60dc546；
未构建或修改任何运行环境镜像。

复现入口（在远程开发目录执行）：

    python3 builds/dts-dbt/tests/schema-only-ods-compatibility-test.py --run-isolated --output /tmp/s10dc-194-green

Java 使用 Maven 21 环境，离线运行指定测试：
ModelOdsRuntimeCompatibilityTest、ModelingIntegratedOdsBuildTest、DbtScopedProjectServiceTest、
ModelSchemaOnlySupportTest、ModelMaterializationRunArtifactServiceTest、PlanOperationalRunArtifactServiceTest。

完整本次运行日志位于远程 /tmp/s10dc-194-red 和 /tmp/s10dc-194-green；
本目录保留实际 dbt 场景结果，日志中的对象均为测试生成数据。

## 发布与后续验收

| 阶段 | 状态 |
|---|---|
| 源码与上述回归 | 已完成 |
| 正式镜像构建、交付包 | 本次未执行 |
| 现场容器部署 | 本次未执行 |
| 真实页面批量构建验收 | 本次未执行，问题单暂不标记已解决 |

正式发布需同时更新 dts-platform（运行宏版本识别）和正式交付包中的
services/dts-dbt/macros/dts_schema_only.sql；只重建平台镜像不会替换宿主工作区的旧宏。
宏旧 SHA256：b1ec24760e4f4e6a7a8c6029fd38e215096605825a4dc089f0cdc6cf24ba0b94；
新 SHA256：95bde7484e10db54503e047eb9588ef68228c15d21f332991c85085d613d142b。

按 AGENTS.md 走正式构建和发布流程，不向部署目录单独复制宏，不在容器内打补丁。
针对本次长度误判，无须删除现有表、清空数据库或重新导入同一 ZIP。
发布后重新批量构建，检查 ODS 成功、下游恢复执行和逐模型失败原因；
真实缺失字段等其他结构问题仍应单独处理，隔离测试不代表客户全部 53 个模型已构建成功。
