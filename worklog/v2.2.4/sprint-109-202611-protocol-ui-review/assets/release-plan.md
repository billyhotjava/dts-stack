# T06 部门维度建模发布安全计划

状态：G3 PENDING（本机验证及 ARM64 正式镜像/交付包核验完成；部署/真实页面/现场确认未执行）。基线：v2.2.4 / 73365c42e。用户 2026-11-18 授权取消共享维度，现场退役留待功能完成后确认。

## 变更与消费方

风险：高。ModelSpec 协议/服务/导入为 CRITICAL，仓库 HIGH；历史关系和数据保留，修改新建/校验语义。

| 消费方 | 调整 | 验证 |
|---|---|---|
| 工作台及模型创建 API | 维度表不带共享定义引用，权限/并发令牌保留 | 合约/服务/前端回归 |
| 设计、构建及发布校验 | 不读共享定义 CURRENT/RETIRED，表自身规则保留 | 阶段门禁及副本实际定义发布 |
| dbt 预览与写入 | 新模型不解析定义，旧模型保留自身旧 pin；不创建/恢复定义 | 预览、apply、可移植旧包测试 |
| 元数据导入/导出 | 新模板移除共享列，旧列忽略 | Workbook/前端导入测试 |
| 目录/关系图 | 不再查全局定义目录，不提供独立定义条目 | PostgreSQL 列表/图服务测试 |
| 旧定义 API | 写入口 410；读取/修订/退役保留 | MockMvc 鉴权及 410/退役测试 |
| 历史快照、既有发布、仓库物理表 | 不重写，不清除 | 模型/定义全行 hash、约束/模拟物理表测试 |

## 数据与迁移

本次只扩展 ck_model_spec_dimension_definition_ref 的合法范围；无新增列，无数据回填，无删除旧列/表。旧引用成对性、非维度类型限制及旧外键保留。新旧程序可以读取已有历史数据；开始创建无 pin 维度后，不允许让旧程序接管维度编辑/发布，因为旧程序仍要求共享定义。

Liquibase：20261118-01-department-dimension。事务内 lock_timeout=3s、statement_timeout=30s，CHECK 先 NOT VALID 再 VALIDATE；失败整项回滚，不留下半套约束。部署先检查数据库实际版本及迁移清单，尤其避免未确认地夹带其他待执行迁移。

## 发布顺序

1. 本机仅提交本任务已验证补丁并 push；84.99 确认 v2.2.4/干净工作区，fetch + merge --ff-only，并核对目标 SHA。
2. 依照已提交 imgversion.conf，通过 builds/dts-build.sh 正式构建 dts-platform、dts-platform-webapp（--legacy）。核对标签、镜像 ID、SHA、构建清单及交付包校验和。不使用手写 tag 或热补丁。
3. 84.99 采用正式包内两个镜像，通过 /data/dts-stack 的现有 Compose、project=dts-stack 分别 up -d --no-deps --force-recreate platform/前端；后端健康及迁移成功后再前端。20 个镜像配置均 KEEP_IMAGE，挂载已对照。数据库与两个旧镜像预备份已核验，执行前再核对漂移。由用户确认后执行。整包 lite plan 中的四个旧运行脚本更新归原交付项，本轮不执行会停启整栈的 lite apply。
4. 在实际 ARM64 整栈验证：部门新建无共享定义维度、保存字段/键/SCD、检查及定义发布；旧维度继续读取/编辑；导入无定义的新包以及带旧元数据的包；列表/目录/图不显示共享条目。
5. 功能完成后再准备该环境旧定义退役清单及准确版本令牌。现场画像、备份和用户确认齐备后方可调用所属服务退役；不直接 SQL 修改状态，不删历史记录或仓库表。
6. 25.38 与客户现场单独核验，不能套用 84.99 的画像。2026-11-18 连接 25.38 超时，现场退役执行尚未授权/执行。

## 回滚边界及演练

DepartmentDimensionPostgresTest 已执行真实 Liquibase update + rollback：只有旧合法模型时恢复原约束；存在新部门维度时抛 ROLLBACK_BLOCKED_DEPARTMENT_DIMENSIONS，新模型保留。本次还在实际元数据副本事务中退役 18 个定义、创建/保存/发布新维度，再回滚事务，模型/定义主表及修订 hash 一致。

84.99 完整平台库预备份已执行并完成 pg_restore 全量解码检查（不是全库恢复演练），路径/校验和见 T06 构建记录；实际升级前再核对漂移并备份。新模型写入后优先前向修复；如必须退回旧程序，须停写、评估新数据及下游影响，并经确认使用已验证备份恢复。禁止为了恢复旧约束删除新模型，禁止仅换旧前端/JAR 后宣称回滚完成。镜像/交付包回滚演练、ARM64 整栈及客户环境数据恢复均为 NOT_RUN。正式包已由 c9ac1dc28 构建并验证，两个 arm64 镜像均使用 imgversion.conf 声明 tag；包内归档、Config/image ID、源码 SHA 及版本配置逐一对齐。在线容器和 18 个 CURRENT 旧定义保留。正式包的 misc/release-manifest.json 逐项匹配；正式 lite plan 已通过（镜像/运行文件校验及 PG 17 → 17），预检、旧镜像归档路径和精确发布范围见 T06 构建记录。

## 本机复现

- 后端定向类：DepartmentDimensionRetirementCopyIT、ModelMetadataWorkbookTest、ModelSpecApplicationServiceTest、DepartmentDimensionContractTest、DepartmentDimensionPostgresTest、ModelSpecContractTest、ModelSpecStageGateServiceTest、ModelPackageCanonicalProjectorTest、ModelPackageValidatorTest、ModelSpecImportPreviewServiceTest、ModelSpecImportApplyCommandCodecTest、ModelSpecImportCandidateTransactionWorkerTest、DimensionDefinitionResourceTest、DimensionDefinitionReservedIdempotencyBoundaryTest、DimensionModelResourceTest、WarehousePlanRelationshipGraphServiceTest、WarehousePlanRelationshipGraphPaginationTest、ModelWorkbenchCatalogQueryServiceTest、ModelWorkbenchCatalogRepositoryPostgresIT；296 PASS。
- 显式排除已在未改动基线复现的 7 项：ModelSpecApplicationServiceTest#allowsDraftDomainCorrectionAcrossWritableBusinessCategories、#allowsDraftDomainCorrectionWithoutRewritingActiveReferences、#allowsDraftDomainCorrectionWithoutRewritingLifecycleEvidence、#correctsAnEditableDraftCategoryToAValidDataDomain、#savedDefinitionAdvancesWithMetadataWhileLiveSourceChecksRemainSeparate；ModelSpecImportPreviewServiceTest#blocksUnchangedArchivedModelsInsteadOfReportingSuccessfulSkip、#conflictsWhenChangedExistingModelIsNeitherDraftNorPublished。完整类试跑的失败记录保留，不宣称全库通过。
- 前端 9 文件 246 PASS，pnpm build 含类型检查与 Chrome95 legacy 产物。本机未安装真实 Chrome95，实际浏览器专项用本机 Chromium + mock API；不等于真实后台/现场验收。
- 末次元数据列/构造器整理后增量 95 PASS，/tmp/t06-metadata-final.log；1366/390 浏览器专项 2 PASS，/tmp/t06-browser-verified.log，已查看截图。
- 原始日志 /tmp/t06-backend-final.log、/tmp/t06-ui-complete.log、/tmp/t06-ui-complete-build.log；定向浏览器 playwright.department-dimension.config.ts。实际副本及数据包仅保存在本机 /tmp，禁止提交真实元数据或凭据。
