# PJM r4 导入失败与 1107 兼容处理（r5）

## 现场证据

84.99 当前运行全层质量放行镜像，ID 为 1ed0027864f2b421ec6a16902c495e2423573f81142846ca857ade733111ff30。失败位于导入应用阶段，尚未进入构建或质量检查。

关联号 1d924cd5-ae0c-44e9-8ec5-14faaa8ba2a9 的日志为 Applied ModelSpec does not match the frozen preview pins。该次结果为 47 跳过、1 失败、5 依赖阻断。

- dim_node_type_v2：当前 PUBLISHED r1，预览 targetRevision=1，预览模型校验值与当前相同；应用会创建 DRAFT r2，随后不满足预览固定值而回滚。
- biz_dwd_project_node_v2：当前 PUBLISHED r2，预览 targetRevision=2，同样只有实现变化；即使前者通过，也存在新草稿 r3 与预览不一致的风险。
- 下游 5 项的失败原因为上游导入失败；47 项跳过不是本次根因。未删除模型、清理 ODS 或执行应急 apply。

## 兼容方案

只更新 pm_schema_v2.yml 中两个模型的顶层 description，说明六类节点的业务范围；不改 dimensionDefinition、字段、ID、分类标志、SQL 或任何物理表结构。两个项目（正式模型源和 services/dts-dbt/dbt_model）保持相同说明。

当前现场两个模型的历史导入记录均有 acceptedBusiness 对象，三方合并可以接收本次业务说明变化，模型校验值随之变化，预览按下一修订固定，与应用创建新草稿一致。旧记录没有业务基线时会保留平台业务说明；本包不是对任意历史状态的通用修复，不能据此删除保护或强行改库。

platform 的通用“只改 SQL 的已发布模型”版本计算缺陷仍存在，本次不改生产 Java 代码或镜像。该缺陷与质量核验阶段长期试算是两个执行阶段。

## 验证

- 153 项后端单元测试通过：ModelSpecApplicationServiceTest 93、ModelSpecImportCandidateTransactionWorkerTest 6、ModelSpecImportPreviewServiceTest 54。
- 新增串联回归使用真实预览服务、命令解码、模型快照编解码及应用版本校验：复现原 SQL-only 错误；业务基线存在且说明变化时通过；旧记录缺少业务基线时仍明确复现风险，不伪造为已修复。
- 上述四个生产类与 1107 源码 643b9e5b4 对照无差异，验证覆盖当前运行版本的相关逻辑。
- 模型文件回归通过：相对 r4 仅两个顶层说明不同，所有模型 SQL、字段与其余模型元数据不变。
- 新包必须在本次修正提交的干净工作区由正式构建入口生成 manifest/catalog；实际构建结果另记在交付包证据中。
- 浏览器连接不可用，真实页面及新包实际导入尚未验证，不以单元测试替代现场验收。

## 操作

使用新的 r5 包重新上传并生成预览，核对无阻断后再导入，不复用 r4 的旧预览或直接重试旧失败记录。保留现有模型与数据，不需要运行 reset/drop/clear 脚本。

导入成功后再按依赖构建需要更新的模型。应急脚本仍可独立补数和重算五个下游，使用方式不变；运行旧模型或旧调度仍可能覆盖手工补数，需同步更新相关部署。
